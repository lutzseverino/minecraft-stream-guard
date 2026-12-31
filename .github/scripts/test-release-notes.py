"""Test the inputs to the three StreamGuard publishers without contacting them."""

from io import BytesIO
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import call, patch
from urllib.error import HTTPError

import release


class ReleaseNotesTest(unittest.TestCase):
    def test_exact_section_preserves_markdown(self):
        notes = "### Changes\n\n- Fix a bug  \n  and a typo\nEOF\nbody<<EOF"
        changelog = (
            "# Changelog\n\n## 1.2.30\n\nNewer\n\n"
            f"## 1.2.3\n\n{notes}\n\n## 1.2.2\n\nOlder\n"
        )
        self.assertEqual(release.release_notes("v1.2.3", "1.2.3", changelog), notes)

    def test_requires_exact_numeric_tag_and_matching_manifest(self):
        for version in ("1.2", "01.2.3", "1.02.3", "1.2.03", "1.2.3-beta.1", "1.2.3+build"):
            with self.subTest(version=version), self.assertRaises(ValueError):
                release.release_notes(f"v{version}", version, f"## {version}\nNotes")
        for tag in ("site-v1.2.3", "1.2.3", "v1.2.4"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.release_notes(tag, "1.2.3", "## 1.2.3\nNotes")

    def test_rejects_missing_dated_duplicate_and_blank_sections(self):
        for changelog in ("## 1.2.30\nOther", "## 1.2.3 - 2027-01-01\nNotes",
                          "## 1.2.3\nOne\n## 1.2.3\nTwo", "## 1.2.3\n \t\n## Older\nOld"):
            with self.subTest(changelog=changelog), self.assertRaises(ValueError):
                release.release_notes("v1.2.3", "1.2.3", changelog)

    def test_prepares_zero_major_release_from_project_version_and_root_changelog(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "plugin").mkdir()
            (root / "plugin/pom.xml").write_text(
                '<project xmlns="http://maven.apache.org/POM/4.0.0">'
                '<parent><version>9.9.9</version></parent><version>0.2.0</version></project>'
            )
            notes = 'Fixed "login"\n\nEOF\nversion=wrong'
            (root / "CHANGELOG.md").write_text(f"## 0.2.0\n\n{notes}")
            result = subprocess.run(
                [sys.executable, release.__file__, "prepare"], cwd=root,
                env={**os.environ, "GITHUB_REF_NAME": "v0.2.0"},
                capture_output=True, text=True, check=True,
            )
            outputs = dict(line.split("=", 1) for line in result.stdout.splitlines())
            self.assertEqual(outputs["version"], "0.2.0")
            self.assertEqual(json.loads(outputs["notes"]), notes)


class MarketplaceTest(unittest.TestCase):
    @patch("urllib.request.urlopen")
    def test_only_missing_version_needs_upload(self, fetch):
        missing = HTTPError("", 404, "Not Found", {}, BytesIO())
        fetch.side_effect = [BytesIO(b'{"version_number":"1.2.3"}'), missing,
                             missing, BytesIO(b'{"name":"1.2.3"}')]
        self.assertFalse(release.missing("modrinth", "stream-guard", "1.2.3"))
        self.assertTrue(release.missing("hangar", "stream-guard", "1.2.3"))
        self.assertEqual(fetch.call_args_list[0].args[0].full_url,
                         "https://api.modrinth.com/v2/project/stream-guard/version/1.2.3")
        self.assertEqual(fetch.call_args_list[1].args[0].full_url,
                         "https://hangar.papermc.io/api/v1/projects/stream-guard/versions/1.2.3")
        self.assertTrue(release.missing("modrinth", "stream-guard", "1.2.3"))
        self.assertFalse(release.missing("hangar", "stream-guard", "1.2.3"))

    @patch("urllib.request.urlopen")
    def test_cannot_treat_lookup_errors_as_missing(self, fetch):
        for status in (403, 429, 500):
            fetch.side_effect = HTTPError("", status, "Unavailable", {}, BytesIO())
            with self.subTest(status=status), self.assertRaises(HTTPError):
                release.missing("modrinth", "stream-guard", "1.2.3")
        fetch.side_effect = [BytesIO(b'{"name":"1.2.30"}')]
        with self.assertRaises(ValueError):
            release.missing("hangar", "stream-guard", "1.2.3")


@patch("subprocess.run")
@patch("subprocess.check_output")
class GitHubReleaseTest(unittest.TestCase):
    tag = "v0.2.0"
    jar = "StreamGuard-0.2.0.jar"
    notes = "Fixes\n\n- Login"

    def test_creates_regular_release_with_exact_notes(self, lookup, publish):
        lookup.return_value = b'[[{"tag_name":"v0.2.01"}]]'
        release.publish_github(self.tag, self.notes)
        publish.assert_called_once_with(
            ["gh", "release", "create", self.tag, "--verify-tag", "--prerelease=false",
             "--title", "StreamGuard 0.2.0", "--notes-file", "-", self.jar],
            input=self.notes, text=True, check=True,
        )

    def test_resumes_draft_without_replacing_uploaded_jar(self, lookup, publish):
        item = {"tag_name": self.tag, "draft": True, "assets": [],
                "name": "StreamGuard 0.2.0", "body": self.notes, "prerelease": False}
        lookup.return_value = json.dumps([[], [item]])
        release.publish_github(self.tag, self.notes)
        self.assertEqual([call.args[0] for call in publish.call_args_list], [
            ["gh", "release", "upload", self.tag, self.jar],
            ["gh", "release", "edit", self.tag, "--draft=false"],
        ])
        publish.reset_mock()
        item["assets"].append({"name": self.jar, "state": "uploaded"})
        lookup.return_value = json.dumps([[item]])
        release.publish_github(self.tag, self.notes)
        publish.assert_called_once_with(["gh", "release", "edit", self.tag, "--draft=false"],
                                        check=True)
        publish.reset_mock()
        item["draft"] = False
        lookup.return_value = json.dumps([[item]])
        release.publish_github(self.tag, self.notes)
        publish.assert_not_called()

    def test_retries_only_the_interrupted_jar_on_a_matching_draft(self, lookup, publish):
        item = {"tag_name": self.tag, "draft": True, "name": "StreamGuard 0.2.0",
                "body": self.notes, "prerelease": False, "assets": [
                    {"id": 41, "name": "other.jar", "state": "starter", "size": 0},
                    {"id": 42, "name": self.jar, "state": "starter", "size": 0},
                ]}
        lookup.return_value = json.dumps([[item]])
        release.publish_github(self.tag, self.notes)
        retry = [
            call(["gh", "api", "--method", "DELETE", "repos/{owner}/{repo}/releases/assets/42"],
                 check=True),
            call(["gh", "release", "upload", self.tag, self.jar], check=True),
        ]
        self.assertEqual(publish.call_args_list, retry + [
            call(["gh", "release", "edit", self.tag, "--draft=false"], check=True),
        ])

        publish.reset_mock()
        publish.side_effect = [None, subprocess.CalledProcessError(1, "gh")]
        with self.assertRaises(subprocess.CalledProcessError):
            release.publish_github(self.tag, self.notes)
        self.assertEqual(publish.call_args_list, retry)

        publish.reset_mock()
        item["draft"] = False
        lookup.return_value = json.dumps([[item]])
        release.publish_github(self.tag, self.notes)
        publish.assert_not_called()

    def test_does_not_publish_a_conflicting_draft(self, lookup, publish):
        lookup.return_value = json.dumps([[{
            "tag_name": self.tag, "draft": True, "name": "StreamGuard 0.2.0",
            "body": "Other notes", "prerelease": False, "assets": [],
        }]])
        with self.assertRaises(ValueError):
            release.publish_github(self.tag, self.notes)
        publish.assert_not_called()

    def test_lookup_failure_stops_publication(self, lookup, publish):
        lookup.side_effect = subprocess.CalledProcessError(1, "gh")
        with self.assertRaises(subprocess.CalledProcessError):
            release.publish_github(self.tag, self.notes)
        publish.assert_not_called()


if __name__ == "__main__":
    unittest.main()
