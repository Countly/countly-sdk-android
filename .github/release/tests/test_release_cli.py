import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

from plan import PlanError, plan_for_tag
from release import DISCORD_NOTES_LIMIT, SLACK_NOTES_LIMIT
from sources import clip_notes
from tests.support import android_config

RELEASE = Path(__file__).resolve().parents[1] / "release.py"


def run_cli(*args, output=""):
    """Runs release.py like the workflow does; GitHub's step output file is written only when `output` names one."""
    env = dict(os.environ, GITHUB_OUTPUT=output, GITHUB_STEP_SUMMARY="")
    return subprocess.run([sys.executable, str(RELEASE), *args], capture_output=True, text=True, env=env)


def read_outputs(text):
    """Parses a GitHub step output file, where a multiline value sits between `key<<DELIMITER` and `DELIMITER` lines."""
    values = {}
    lines = iter(text.splitlines())
    for line in lines:
        key, separator, value = line.partition("<<")
        if not separator:
            key, _, values[key] = line.partition("=")
            continue
        body = []
        for body_line in lines:
            if body_line == value:
                break
            body.append(body_line)
        values[key] = "\n".join(body)
    return values


def latest_released_heading(changelog):
    """The newest changelog heading that is a release tag, past the `## XX.XX.XX` section of changes not released yet."""
    for line in changelog.splitlines():
        if not line.startswith("## "):
            continue
        heading = line[3:].strip()
        try:
            plan_for_tag(android_config(), heading)
        except PlanError:
            continue
        return heading
    raise AssertionError("the changelog has no section for a released version")


class ReleaseCliTest(unittest.TestCase):
    def setUp(self):
        self.folder = Path(tempfile.mkdtemp())

    def test_plan_writes_plan_json(self):
        out = self.folder / "plan.json"
        result = run_cli("plan", "--tag", "native-26.3.0", "--target", "test", "--out", str(out))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(json.loads(out.read_text(encoding="utf-8"))["artifacts"], ["sdk-native"])

    def test_plan_refuses_an_unknown_tag(self):
        result = run_cli("plan", "--tag", "v1", "--target", "test", "--out", str(self.folder / "plan.json"))
        self.assertEqual(result.returncode, 1)
        self.assertIn("::error::", result.stdout)

    def test_checkout_tags_are_a_json_list_the_matrix_can_read(self):
        output = self.folder / "output"
        output.write_bytes(b"")
        result = run_cli("checkout-tags", "--branch", "staging", output=str(output))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        line = output.read_text(encoding="utf-8").strip()
        self.assertTrue(line.startswith("tags="), line)
        tags = json.loads(line[len("tags="):])
        self.assertEqual([plan_for_tag(android_config(), tag).artifacts[0].key for tag in tags], ["sdk", "sdk-native", "sdk-plugin", "sdk-hub"])

    def test_a_branch_without_releases_gets_the_empty_list_the_workflow_skips_on(self):
        output = self.folder / "output"
        output.write_bytes(b"")
        result = run_cli("checkout-tags", "--branch", "master", output=str(output))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertEqual(output.read_text(encoding="utf-8").strip(), "tags=[]")

    def test_prerelease_flag_must_match(self):
        cases = [("26.2.0", "true", 1), ("26.2.0-rc1", "false", 1), ("26.2.0", "unknown", 1), ("26.2.0-rc1", "true", 0), ("26.2.0", "false", 0)]
        for tag, prerelease, code in cases:
            with self.subTest(tag=tag, prerelease=prerelease):
                result = run_cli("plan", "--tag", tag, "--target", "production", "--prerelease", prerelease, "--out", str(self.folder / "plan.json"))
                self.assertEqual(result.returncode, code, result.stdout)

    def test_notes_are_the_latest_changelog_section_clipped_for_each_channel(self):
        changelog = (RELEASE.parents[2] / "CHANGELOG.md").read_text(encoding="utf-8")
        tag = latest_released_heading(changelog)
        plan = self.folder / "plan.json"
        self.assertEqual(run_cli("plan", "--tag", tag, "--target", "test", "--out", str(plan)).returncode, 0)
        output = self.folder / "output"
        output.write_bytes(b"")
        result = run_cli("notes", "--plan", str(plan), output=str(output))
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        values = read_outputs(output.read_text(encoding="utf-8"))
        self.assertEqual(sorted(values), ["discord_notes", "slack_notes"])
        section = changelog.split(f"## {tag}\n", 1)[1].split("\n## ", 1)[0].strip()
        url = f"https://github.com/Countly/countly-sdk-android/releases/tag/{tag}"
        self.assertEqual(values, {"discord_notes": clip_notes(section, DISCORD_NOTES_LIMIT, "..."), "slack_notes": clip_notes(section, SLACK_NOTES_LIMIT, f"...\nRelease URL: {url}")})
        self.assertLessEqual(len(values["discord_notes"]), DISCORD_NOTES_LIMIT)
        self.assertLessEqual(len(values["slack_notes"]), SLACK_NOTES_LIMIT)

    def test_the_section_of_changes_not_released_yet_is_not_the_latest_release(self):
        changelog = "## XX.XX.XX\n* Fixed a crash.\n\n## 26.8.1\n* Added a feature.\n\n## 26.8.0\n* Fixed a leak.\n"
        self.assertEqual(latest_released_heading(changelog), "26.8.1")

    def test_production_refuses_a_dry_run_version(self):
        cases = [("0.0.3", "production", 1), ("native-0.0.1", "production", 1), ("plugin-0.1.0", "production", 1), ("0.0.3", "test", 0), ("26.2.0", "production", 0)]
        for tag, target, code in cases:
            with self.subTest(tag=tag, target=target):
                result = run_cli("plan", "--tag", tag, "--target", target, "--prerelease", "false", "--out", str(self.folder / "plan.json"))
                self.assertEqual(result.returncode, code, result.stdout)
                if code:
                    self.assertIn("dry run version", result.stdout)


if __name__ == "__main__":
    unittest.main()
