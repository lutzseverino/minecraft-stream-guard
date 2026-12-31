"""Prepare and publish StreamGuard from the tagged checkout."""

import json
import os
from pathlib import Path
import re
import subprocess
import sys
from urllib.error import HTTPError
import urllib.request
import xml.etree.ElementTree as ET


def release_notes(tag, version, changelog):
    number = r"(?:0|[1-9][0-9]*)"
    if not re.fullmatch(rf"v{number}\.{number}\.{number}", tag):
        raise ValueError("Expected a numeric release tag such as v1.2.3")
    if tag != f"v{version}":
        raise ValueError(f"{tag} does not match plugin/pom.xml version {version}")

    sections = re.split(r"^##[ \t]+", changelog, flags=re.MULTILINE)[1:]
    bodies = [body for heading, _, body in (s.partition("\n") for s in sections)
              if heading == version]
    if len(bodies) != 1 or not bodies[0].strip():
        raise ValueError(f"Expected one non-empty '## {version}' section in CHANGELOG.md")
    return bodies[0].strip("\n")


def prepare():
    version = ET.parse("plugin/pom.xml").findtext("{*}version")
    notes = release_notes(os.environ["GITHUB_REF_NAME"], version, Path("CHANGELOG.md").read_text())
    print(f"version={version}")
    # One output line even if the Markdown includes workflow delimiters.
    print("notes=" + json.dumps(notes))


def missing(platform, slug, version):
    endpoint, field = {
        "modrinth": (f"https://api.modrinth.com/v2/project/{slug}/version", "version_number"),
        "hangar": (f"https://hangar.papermc.io/api/v1/projects/{slug}/versions", "name"),
    }[platform]
    request = urllib.request.Request(f"{endpoint}/{version}", headers={
        "User-Agent": "lutzseverino/minecraft-stream-guard release workflow",
    })
    try:
        with urllib.request.urlopen(request, timeout=30) as response:
            if json.load(response)[field] != version:
                raise ValueError(f"{platform} returned a different version")
    except HTTPError as error:
        error.close()
        if error.code == 404:
            return True
        raise
    return False


def publish_github(tag, notes):
    version = tag[1:]
    title = f"StreamGuard {version}"
    jar = f"StreamGuard-{version}.jar"
    # Creating a release with assets can leave a draft invisible to a tag lookup.
    pages = json.loads(subprocess.check_output([
        "gh", "api", "--paginate", "--slurp", "repos/{owner}/{repo}/releases?per_page=100",
    ]))
    existing = next((item for page in pages for item in page if item["tag_name"] == tag), None)
    if existing is None:
        subprocess.run(
            ["gh", "release", "create", tag, "--verify-tag", "--prerelease=false",
             "--title", title, "--notes-file", "-", jar],
            input=notes, text=True, check=True,
        )
    elif existing["draft"]:
        if existing["name"] != title or existing["body"] != notes or existing["prerelease"]:
            raise ValueError(f"Existing draft for {tag} does not match this release")
        asset = next((a for a in existing["assets"] if a["name"] == jar), None)
        if asset is not None and asset["state"] == "starter":
            # An interrupted upload reserves the filename. Remove only that placeholder.
            path = "repos/{owner}/{repo}/releases/assets/" + str(asset["id"])
            subprocess.run(["gh", "api", "--method", "DELETE", path], check=True)
            asset = None
        if asset is None:
            subprocess.run(["gh", "release", "upload", tag, jar], check=True)
        elif asset["state"] != "uploaded":
            raise ValueError(f"Unexpected upload state for {jar}: {asset['state']}")
        subprocess.run(["gh", "release", "edit", tag, "--draft=false"], check=True)


if __name__ == "__main__":
    command = sys.argv[1]
    if command == "prepare":
        prepare()
    elif command == "github":
        publish_github(os.environ["GITHUB_REF_NAME"], os.environ["NOTES"])
    else:
        upload = missing(command, os.environ["SLUG"], os.environ["VERSION"])
        print("missing=" + str(upload).lower())
