import os
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


ROOT = Path(__file__).resolve().parents[2]
REPOSITORY = "https://maven.pkg.github.com/jeremybcook/client-http"
GROUP = "io.github.jeremybcook"
ARTIFACT = "client-http"
NAMESPACE = {"m": "http://maven.apache.org/POM/4.0.0"}


class ReleaseError(Exception):
    pass


def project_version(pom):
    root = ET.parse(pom).getroot()
    group = root.findtext("m:groupId", namespaces=NAMESPACE)
    artifact = root.findtext("m:artifactId", namespaces=NAMESPACE)
    repository = root.findtext(
        "m:distributionManagement/m:repository/m:url", namespaces=NAMESPACE
    )
    repository_id = root.findtext(
        "m:distributionManagement/m:repository/m:id", namespaces=NAMESPACE
    )
    version = root.findtext("m:version", namespaces=NAMESPACE)
    if (group, artifact, repository, repository_id) != (
        GROUP, ARTIFACT, REPOSITORY, "github-client-http"
    ):
        raise ReleaseError("Unexpected Maven coordinates or publishing repository.")
    if not version or not re.fullmatch(r"[0-9]+\.[0-9]+\.[0-9]+", version):
        raise ReleaseError("The POM version must be a three-part numeric release.")
    return version


def tag_exists(tag):
    result = subprocess.run(
        ["git", "ls-remote", "--exit-code", "--refs", "origin", f"refs/tags/{tag}"],
        cwd=ROOT, capture_output=True, text=True
    )
    if result.returncode == 0:
        return True
    if result.returncode == 2:
        return False
    raise ReleaseError(f"Unable to check remote tags: {result.stderr.strip()}")


def artifact_exists(version, extension, actor, token):
    credentials = f"{actor}:{token}"
    if "\n" in credentials or "\r" in credentials:
        raise ReleaseError("Invalid GitHub Packages credentials.")
    credentials = credentials.replace("\\", "\\\\").replace('"', '\\"')
    url = (
        f"{REPOSITORY}/{GROUP.replace('.', '/')}/{ARTIFACT}/{version}/"
        f"{ARTIFACT}-{version}.{extension}"
    )
    result = subprocess.run(
        ["curl", "--config", "-", "--silent", "--show-error", "--location",
         "--output", os.devnull, "--write-out", "%{http_code}", url],
        input=f'user = "{credentials}"\n',
        capture_output=True, text=True
    )
    if result.returncode != 0:
        raise ReleaseError(f"Unable to check the published {extension}: {result.stderr.strip()}")
    if result.stdout == "200":
        return True
    if result.stdout == "404":
        return False
    raise ReleaseError(f"Checking the published {extension} returned HTTP {result.stdout}.")


def publish(version, sha, actor, token):
    tag = f"client-http-v{version}"
    tagged = tag_exists(tag)
    pom_exists = artifact_exists(version, "pom", actor, token)
    jar_exists = artifact_exists(version, "jar", actor, token)

    if tagged and pom_exists and jar_exists:
        print(f"{tag} and its package already exist; nothing to publish.")
        return
    if tagged or pom_exists or jar_exists:
        raise ReleaseError(
            f"{tag} and its package are inconsistent or incomplete. "
            "Inspect the release before retrying; no files were overwritten."
        )

    print(f"Publishing client-http {version}.", flush=True)
    subprocess.run(
        ["mvn", "--batch-mode", "--no-transfer-progress",
         "--settings", ".github/maven-settings.xml", "deploy"],
        cwd=ROOT, check=True
    )
    print(f"Creating {tag}.", flush=True)
    subprocess.run(
        ["git", "push", "origin", f"{sha}:refs/tags/{tag}"],
        cwd=ROOT, check=True
    )


def main():
    if os.environ.get("GITHUB_EVENT_NAME") != "push" or os.environ.get("GITHUB_REF") != "refs/heads/main":
        raise ReleaseError("Publishing is allowed only on pushes to main.")
    try:
        sha = os.environ["GITHUB_SHA"]
        actor = os.environ["GITHUB_ACTOR"]
        token = os.environ["GITHUB_TOKEN"]
    except KeyError as error:
        raise ReleaseError(f"Missing required GitHub environment variable: {error.args[0]}") from error
    if not sha or not actor or not token:
        raise ReleaseError("GitHub release credentials and commit must not be empty.")
    version = project_version(ROOT / "pom.xml")
    publish(version, sha, actor, token)


if __name__ == "__main__":
    try:
        main()
    except (ReleaseError, ET.ParseError, OSError, subprocess.CalledProcessError) as error:
        print(f"Release failed: {error}", file=sys.stderr)
        sys.exit(1)
