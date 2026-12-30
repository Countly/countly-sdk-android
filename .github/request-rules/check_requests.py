"""Checks the requests that the tests of this SDK recorded against the rules of the SDK Development Guide."""

# python3 check_requests.py [--report FILE] FOLDER ...
#
# A FOLDER has one record per test scenario, such as views.json: a list of {"path", "params"} in the order in which the
# SDK queued the requests. An SDK that records its platforms apart names the folder of each. The result of a rule:
#
#   ok     the requests follow the rule
#   known  they do not, and known_differences.json says why
#   open   they do not, but the guide gives no clear answer, see "open" in the rule
#   FAIL   they do not, there is no record, or a known difference is gone and its entry has to be removed
#
# The exit code is 1 when a rule fails. This file and rules.json are the same in every Countly SDK. Only
# known_differences.json belongs to this one.

import argparse
import collections
import json
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
GUIDE = "https://support.countly.com/hc/en-us/articles/360037753291-SDK-Development-Guide"
# the checks a rule can have, each with the keys that refine it
KINDS = {"request": {"count", "without"}, "event": {"count", "in"}, "never_request": set(), "never_event": {"in"},
         "each_request": set(), "before": set(), "only": set()}
# the value of a key that an object does not have, as a JSON null is None
MISSING = object()
# what the server calls the changes of a user property, which are not matchers
MODIFIERS = {"$inc", "$mul", "$max", "$min", "$setOnce", "$push", "$addToSet", "$pull"}
Result = collections.namedtuple("Result", "state detail")


def load(path):
    """The content of a JSON file."""
    with open(path, encoding="utf-8") as source:
        return json.load(source)


def _matchers(pattern):
    """The matchers that a pattern uses, at any depth."""
    if isinstance(pattern, dict):
        return {key for key in pattern if key.startswith("$")}.union(*map(_matchers, pattern.values()))
    return set().union(*map(_matchers, pattern)) if isinstance(pattern, list) else set()


def validate(rules, known=()):
    """Raises ValueError for a rule without a guide section or a check, and for a known difference without a reason."""
    for scenario, own_rules in [("every", rules["every"]), ("all", rules.get("all", [])), *rules["scenarios"].items()]:
        names = set()
        for rule in own_rules:
            where = f"{scenario}/{rule.get('id')}"
            kinds = [kind for kind in KINDS if kind in rule]
            if len(kinds) != 1:
                raise ValueError(f"{where}: needs exactly one of {', '.join(KINDS)}")
            if not all(rule.get(key) for key in ("id", "guide", "says")):
                raise ValueError(f"{where}: needs id, guide and says")
            extra = set(rule) - {"id", "guide", "says", "open", kinds[0]} - KINDS[kinds[0]]
            extra |= _matchers(rule) - set(MATCHERS) - MODIFIERS
            if extra:
                raise ValueError(f"{where}: unknown {', '.join(sorted(extra))}")
            if rule["id"] in names:
                raise ValueError(f"{where}: used twice")
            names.add(rule["id"])
    for entry in known:
        where = f"known difference {entry.get('scenario')}/{entry.get('rule')}"
        if not all(entry.get(key) for key in ("scenario", "rule", "reason")):
            raise ValueError(f"{where}: needs scenario, rule and reason")
        own_rules = [rule for scenario, rule in every_rule(rules)
                     if entry["scenario"] in (scenario, "*") and entry["rule"] in (rule["id"], "*")]
        if not own_rules:
            raise ValueError(f"{where}: there is no such rule")
        if bool(entry.get("names")) != any("only" in rule for rule in own_rules):
            raise ValueError(f"{where}: names belong to a rule with only, which needs them")


def difference(expected, actual, name=""):
    """The first place where actual is not what expected asks for, as a sentence, or None when it fits."""
    if isinstance(expected, dict):
        if any(key in MATCHERS for key in expected):
            if all(MATCHERS[key](asked, actual) for key, asked in expected.items()):
                return None
            return f"{name} is there" if "$absent" in expected or expected.get("$sent") is False else _is(name, actual)
        if not isinstance(actual, dict):
            return _is(name, actual)
        for key, value in expected.items():
            found = difference(value, actual.get(key, MISSING), f"{name}.{key}" if name else key)
            if found:
                return found
        return None
    if isinstance(expected, list) and isinstance(actual, list) and len(expected) == len(actual):
        return None if all(same(one, other) for one, other in zip(expected, actual)) else _is(name, actual)
    if isinstance(expected, bool) or isinstance(actual, bool):
        return None if expected is actual else _is(name, actual)
    return None if expected == actual else _is(name, actual)


def _is(name, actual):
    """What a value is instead of the expected one."""
    found = "missing" if actual is MISSING else json.dumps(actual, ensure_ascii=False)[:80]
    return f"{name or 'it'} is {found}"


def same(expected, actual):
    """Whether actual is what expected asks for."""
    return difference(expected, actual) is None


# what a rule can ask for in place of a value
MATCHERS = {
    "$any": lambda asked, actual: actual is not MISSING and actual is not None,
    "$absent": lambda asked, actual: actual is MISSING or actual is None,
    "$sent": lambda asked, actual: (actual is not MISSING) == asked,
    "$one_of": lambda asked, actual: any(same(one, actual) for one in asked),
    "$has": lambda asked, actual: isinstance(actual, str) and asked in actual,
    "$lacks": lambda asked, actual: isinstance(actual, str) and asked not in actual,
    "$empty": lambda asked, actual: actual in ({}, [], ""),
    "$size": lambda asked, actual: isinstance(actual, (dict, list)) and len(actual) == asked,
}


def _events(requests, inside):
    """The events as (index of the request, event), of the requests that have what inside asks for."""
    return [(index, event) for index, params in enumerate(requests) if same(inside, params)
            for event in (params.get("events") or []) if isinstance(event, dict)]


def _find(rule, requests):
    """The candidates of a request or event rule as (index of the request, object), and what they have to look like."""
    if "event" in rule:
        return _events(requests, rule.get("in", {})), rule["event"]
    return list(enumerate(requests)), rule["request"]


def _nearest(candidates, expected):
    """Of the candidates that have the first key of expected, what is wrong with the one that agrees longest."""
    keys = list(expected)
    best = (-1, None)
    for _, candidate in candidates:
        if candidate.get(keys[0]) is None:
            continue
        fits = 0
        while same({keys[fits]: expected[keys[fits]]}, candidate):
            fits += 1
        if fits > best[0] and (fits > 0 or isinstance(expected[keys[0]], dict)):
            best = (fits, difference({keys[fits]: expected[keys[fits]]}, candidate))
    return best[1]


def _unknown_names(allowed, params):
    """The names in the parameters of a request that are not allowed, such as crash._typo."""
    found = set()
    for parameter, names in allowed.items():
        value = params.get(parameter)
        for one in value if isinstance(value, list) else [value]:
            if isinstance(one, dict):
                found |= {f"{parameter}.{name}" for name in one if name not in names}
    return sorted(found)


def check_rule(rule, records, known_names=()):
    """What is wrong, as a sentence, or None when the requests follow the rule. Each known name has to be there."""
    requests = [record["params"] for record in records if record.get("path", "/i") == "/i"]
    if "each_request" in rule or "only" in rule:
        if "only" in rule:
            found = collections.Counter(name for params in requests for name in _unknown_names(rule["only"], params))
            gone = [name for name in known_names if not found.pop(name, 0)]
            if gone:
                return f"the known difference is gone, remove {', '.join(gone)}"
        else:
            found = collections.Counter(difference({key: value}, params)
                                        for key, value in rule["each_request"].items() for params in requests)
            found.pop(None, None)
        return ", ".join(f"{one} ({times} of {len(requests)} requests)" for one, times in found.items()) or None
    if "never_request" in rule or "never_event" in rule:
        candidates, expected = _find({kind.replace("never_", ""): value for kind, value in rule.items()}, requests)
        return "it was sent" if any(same(expected, one) for _, one in candidates) else None
    if "before" in rule:
        places = []
        for part in rule["before"]:
            candidates, expected = _find(part, requests)
            places.append([index for index, one in candidates if same(expected, one)])
        if not all(places):
            return "nothing to compare, one of them was not sent"
        in_order = all(max(first) < min(then) for first, then in zip(places, places[1:]))
        return None if in_order else "sent in the wrong order"
    candidates, expected = _find(rule, requests)
    matches = [one for _, one in candidates if same(expected, one)]
    for one in matches:
        for key in rule.get("without", []):
            if one.get(key) is not None:
                return f"{key} is there too"
    if "count" in rule and len(matches) != rule["count"] or not matches:
        near = _nearest(candidates, expected) if not matches else None
        return near or f"sent {len(matches)} times"
    return None


def every_rule(rules):
    """All rules as (scenario, rule), those of every scenario under each of them, and those of all records under all."""
    return [(scenario, rule) for scenario, own_rules in rules["scenarios"].items()
            for rule in rules["every"] + own_rules] + [("all", rule) for rule in rules.get("all", [])]


def _result(rule, records, unusable, entry):
    """The Result of a rule for records, which can be unusable for a reason and have an entry for a known difference."""
    wrong = unusable or check_rule(rule, records, (entry or {}).get("names", ()))
    if entry and "names" in entry:
        return Result("FAIL", wrong) if wrong else Result("known", entry["reason"])
    if wrong and entry:
        return Result("known", entry["reason"])
    if wrong:
        return Result("open" if "open" in rule and not unusable else "FAIL", wrong)
    return Result("FAIL", "the known difference is gone, remove its entry") if entry else Result("ok", "")


def run(rules, known, folder):
    """Checks every rule for the records of a folder. Returns {(scenario, rule id): Result}."""
    records, unusable = {"all": []}, {}
    for scenario in rules["scenarios"]:
        path = os.path.join(folder, f"{scenario}.json")
        records[scenario] = load(path) if os.path.exists(path) else []
        if not records[scenario]:
            unusable[scenario] = "there is no record"
        elif not all("params" in record for record in records[scenario]):
            unusable[scenario] = "the record has no requests"
        else:
            records["all"] += records[scenario]
    if not records["all"]:
        unusable["all"] = "there is no record"
    return {(scenario, rule["id"]): _result(rule, records[scenario], unusable.get(scenario), next(
        (one for one in known if one["scenario"] in (scenario, "*") and one["rule"] in (rule["id"], "*")), None))
        for scenario, rule in every_rule(rules)}


def report(rules, results):
    """The text for the CI report: a title, a summary, then the details. Takes {folder: result of run}."""
    ruled = {f"{scenario}/{rule['id']}": rule for scenario, rule in every_rule(rules)}
    found = {name: {folder: result[tuple(name.split("/"))] for folder, result in results.items()} for name in ruled}
    # a rule that differs between the folders counts as the worst of them
    worst_first = ("FAIL", "known", "open", "ok")
    state = {name: min((result.state for result in own.values()), key=worst_first.index) for name, own in found.items()}
    broken, known, unclear, held = ([name for name in ruled if state[name] == one] for one in worst_first)

    if broken:
        summary = f"{len(broken)} of {len(ruled)} rules broken: {', '.join(broken)}"
    else:
        summary = f"{len(held)} of {len(ruled)} rules hold"
        for names, what in ((known, "known difference"), (unclear, "open question")):
            summary += f", {len(names)} {what}{'s' if len(names) > 1 else ''}" if names else ""
    lines = ["Request rules", summary, "", f"The rules come from the [SDK Development Guide]({GUIDE})."]
    if broken:
        lines += ["", "**Broken.** Correct the SDK, or add the difference with its reason to `known_differences.json`.",
                  "", *(_finding(name, ruled[name], found[name], "FAIL") for name in broken)]
    if unclear:
        lines += ["", "**Open questions.** The guide gives no clear answer.", "",
                  *(f"{_finding(name, ruled[name], found[name], 'open')}. {ruled[name]['open']}" for name in unclear)]
    if known:
        reasons = collections.defaultdict(list)
        for name in known:
            reasons[next(result.detail for result in found[name].values() if result.state == "known")].append(name)
        lines += ["", "**Known differences**", "",
                  *(f"- {reason} ({', '.join(names)})" for reason, names in reasons.items())]
    return "\n".join(lines) + "\n"


def _finding(name, rule, results, state):
    """One line for a rule: what the guide says, and what was found, with the folders when there are several."""
    details = collections.defaultdict(list)
    for folder, result in results.items():
        if result.state == state:
            details[result.detail].append(folder)
    found = [f"Found in {', '.join(folders)}: `{detail}`" if len(results) > 1 else f"Found: `{detail}`"
             for detail, folders in details.items()]
    return f"- **{name}**: {rule['says']} ({rule['guide']}). {'; '.join(found)}"


def main():
    """Prints the report for the given folders, and writes it to a file when one is named."""
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folders", nargs="+", metavar="FOLDER")
    parser.add_argument("--report", metavar="FILE")
    args = parser.parse_args()
    rules = load(os.path.join(HERE, "rules.json"))
    known = load(os.path.join(HERE, "known_differences.json"))
    validate(rules, known)
    results = {os.path.basename(os.path.normpath(folder)): run(rules, known, folder) for folder in args.folders}
    text = report(rules, results)
    print(text, end="")
    if args.report:
        with open(args.report, "w", encoding="utf-8", newline="\n") as out:
            out.write(text)
    return 1 if any(one.state == "FAIL" for result in results.values() for one in result.values()) else 0


if __name__ == "__main__":
    sys.exit(main())
