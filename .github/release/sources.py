"""Checks that every version source of the tag's artifacts carries the tag's version."""

import re
from pathlib import Path


def check_version_sources(repo_root, plan, config):
    """Returns problems; empty when every version source and, for final releases, every changelog heading matches."""
    problems = []
    root = Path(repo_root)
    for artifact in plan.artifacts:
        spec = config["artifacts"][artifact.key]
        for source in spec["versionSources"]:
            path = root / source["file"]
            if not path.is_file():
                problems.append(f"{source['file']} does not exist")
                continue
            match = re.search(source["regex"], path.read_text(encoding="utf-8"), re.MULTILINE)
            if match is None:
                problems.append(f"{source['file']}: no version found")
            elif match.group(1).strip() != plan.version:
                problems.append(f"{source['file']}: version is {match.group(1).strip()}, the tag says {plan.version}")
        changelog = spec.get("changelog")
        if changelog and not plan.prerelease:
            heading = changelog_heading(changelog, plan)
            text = (root / changelog["file"]).read_text(encoding="utf-8")
            if re.search(rf"^## {re.escape(heading)}\s*$", text, re.MULTILINE) is None:
                problems.append(f"{changelog['file']}: no '## {heading}' heading")
    return problems


def changelog_heading(changelog, plan):
    """The version the tag's changelog heading names: the whole tag or only its version, as config.json says."""
    return plan.tag if changelog["heading"] == "tag" else plan.version


def tag_changelog(plan, config):
    """The changelog entry of config.json that the tag's artifacts use; None when they have none."""
    for artifact in plan.artifacts:
        changelog = config["artifacts"][artifact.key].get("changelog")
        if changelog:
            return changelog
    return None


def changelog_section(repo_root, plan, config):
    """The entries under the tag's changelog heading, up to the next heading and without the blank lines around them; None when there are none."""
    changelog = tag_changelog(plan, config)
    if not changelog:
        return None
    text = (Path(repo_root) / changelog["file"]).read_text(encoding="utf-8").replace("\r\n", "\n")
    heading = re.escape(changelog_heading(changelog, plan))
    match = re.search(rf"^## {heading}[ \t]*$(.*?)(?=^## |\Z)", text, re.MULTILINE | re.DOTALL)
    section = match.group(1).strip() if match else ""
    return section or None


def clip_notes(notes, limit, tail):
    """The notes cut to fit in limit characters together with tail, which then ends them; notes that fit are returned
    unchanged. They are cut after a whole line, or after a word when that would leave more than half of the room empty.
    A code block that the cut would leave open is left out, unless that would leave more than half of the room empty."""
    if len(notes) <= limit:
        return notes
    room = limit - len(tail) - 1
    cut = notes.rfind("\n", 0, room + 1)
    if cut < room // 2:
        cut = notes.rfind(" ", room // 2, room + 1)
    if cut < 0:
        cut = room
    if notes.count("```", 0, cut) % 2:
        before_block = notes.rfind("\n", room // 2, notes.rfind("```", 0, cut))
        if before_block > 0:
            cut = before_block
    return f"{notes[:cut].rstrip()}\n{tail}"
