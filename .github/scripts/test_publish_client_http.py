import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import publish_client_http as release


POM = """\
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <groupId>io.github.jeremybcook</groupId>
  <artifactId>client-http</artifactId>
  <version>1.2.3</version>
  <distributionManagement>
    <repository>
      <id>github-client-http</id>
      <url>https://maven.pkg.github.com/jeremybcook/client-http</url>
    </repository>
  </distributionManagement>
</project>
"""


class ProjectVersionTest(unittest.TestCase):
    def test_checks_version_coordinates_and_destination(self):
        cases = [
            (POM, "1.2.3"),
            (POM.replace("1.2.3", "1.2.3-SNAPSHOT"), None),
            (POM.replace("<artifactId>client-http</artifactId>",
                         "<artifactId>other</artifactId>"), None),
            (POM.replace(release.REPOSITORY, "https://example.com"), None),
            (POM.replace("<id>github-client-http</id>", "<id>other</id>"), None),
        ]
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "pom.xml"
            for content, expected in cases:
                with self.subTest(expected=expected, content=content):
                    path.write_text(content, encoding="utf-8")
                    if expected is None:
                        with self.assertRaises(release.ReleaseError):
                            release.project_version(path)
                    else:
                        self.assertEqual(release.project_version(path), expected)


class PublicationTest(unittest.TestCase):
    def test_only_main_push_can_publish(self):
        for event, ref in [("pull_request", "refs/heads/main"),
                           ("push", "refs/heads/other")]:
            with self.subTest(event=event, ref=ref), \
                 patch.dict(os.environ, {"GITHUB_EVENT_NAME": event,
                                         "GITHUB_REF": ref}, clear=True), \
                 patch.object(release, "publish") as publish:
                with self.assertRaises(release.ReleaseError):
                    release.main()
                publish.assert_not_called()

    def test_new_release_deploys_with_settings_then_tags_commit(self):
        with patch.object(release, "tag_exists", return_value=False), \
             patch.object(release, "artifact_exists", return_value=False), \
             patch.object(release.subprocess, "run") as run:
            release.publish("0.1.0", "commit-sha", "actor", "token")
        self.assertEqual(run.call_count, 2)
        self.assertEqual(run.call_args_list[0].args[0],
                         ["mvn", "--batch-mode", "--no-transfer-progress",
                          "--settings", ".github/maven-settings.xml", "deploy"])
        self.assertEqual(run.call_args_list[1].args[0],
                         ["git", "push", "origin",
                          "commit-sha:refs/tags/client-http-v0.1.0"])

    def test_existing_release_is_not_republished(self):
        with patch.object(release, "tag_exists", return_value=True), \
             patch.object(release, "artifact_exists", return_value=True), \
             patch.object(release.subprocess, "run") as run:
            release.publish("0.1.0", "commit-sha", "actor", "token")
        run.assert_not_called()

    def test_incomplete_release_fails_without_writing(self):
        for tagged, pom, jar in [(True, False, False), (False, True, True),
                                 (False, True, False), (True, True, False),
                                 (False, False, True), (True, False, True)]:
            with self.subTest(tagged=tagged, pom=pom, jar=jar), \
                 patch.object(release, "tag_exists", return_value=tagged), \
                 patch.object(release, "artifact_exists", side_effect=[pom, jar]), \
                 patch.object(release.subprocess, "run") as run:
                with self.assertRaises(release.ReleaseError):
                    release.publish("0.1.0", "commit-sha", "actor", "token")
                run.assert_not_called()

    def test_failed_deploy_does_not_create_tag(self):
        with patch.object(release, "tag_exists", return_value=False), \
             patch.object(release, "artifact_exists", return_value=False), \
             patch.object(release.subprocess, "run",
                          side_effect=subprocess.CalledProcessError(1, "mvn")) as run:
            with self.assertRaises(subprocess.CalledProcessError):
                release.publish("0.1.0", "commit-sha", "actor", "token")
        self.assertEqual(run.call_count, 1)

    def test_remote_tag_error_does_not_mean_missing(self):
        for code, expected in [(0, True), (2, False)]:
            result = subprocess.CompletedProcess("git", code, stdout="", stderr="")
            with self.subTest(code=code), \
                 patch.object(release.subprocess, "run", return_value=result):
                self.assertEqual(release.tag_exists("client-http-v1.2.3"), expected)
        result = subprocess.CompletedProcess("git", 128, stdout="", stderr="network error")
        with patch.object(release.subprocess, "run", return_value=result):
            with self.assertRaises(release.ReleaseError):
                release.tag_exists("client-http-v1.2.3")

    def test_registry_failures_are_not_treated_as_missing(self):
        for code, status in [(0, "401"), (0, "403"), (0, "429"),
                             (0, "500"), (7, "")]:
            result = subprocess.CompletedProcess("curl", code, stdout=status, stderr="")
            with self.subTest(code=code, status=status), \
                 patch.object(release.subprocess, "run", return_value=result):
                with self.assertRaises(release.ReleaseError):
                    release.artifact_exists("0.1.0", "pom", "actor", "token")

    def test_package_exists_only_on_http_200(self):
        for status, expected in (("200", True), ("404", False)):
            result = subprocess.CompletedProcess("curl", 0, stdout=status, stderr="")
            with self.subTest(status=status), \
                 patch.object(release.subprocess, "run", return_value=result) as run:
                self.assertEqual(
                    release.artifact_exists("0.1.0", "jar", "actor", "token"), expected
                )
                self.assertNotIn("token", " ".join(run.call_args.args[0]))


if __name__ == "__main__":
    unittest.main()
