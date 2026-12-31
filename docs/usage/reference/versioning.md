# Versioning

StreamGuard releases only the plugin. The site deploys independently.

The project version in [plugin/pom.xml](../../../plugin/pom.xml) uses
`MAJOR.MINOR.PATCH` for breaking changes, features and fixes. Before 1.0,
breaking changes also raise the minor number. Versions have no suffixes.
All releases, including 0.x, are ordinary GitHub releases.

Only the release pull request sets the version and adds notes to
[CHANGELOG.md](../../../CHANGELOG.md). Put the newest section first under
an undated heading such as `## 1.2.3`. After the maintainer approves publication,
merge the pull request. Pushing the annotated tag `v1.2.3` on the merge commit
starts [publication](../../../.github/workflows/release.yml).

## Check a release

Check that `StreamGuard 1.2.3` on [GitHub Releases](https://github.com/lutzseverino/minecraft-stream-guard/releases)
and version `1.2.3` on Modrinth and Hangar (both `stream-guard`) offer the same
`StreamGuard-1.2.3.jar` and exactly the notes under `## 1.2.3`. The workflow
rejects empty notes and checks for `version: 1.2.3` in the jar's `plugin.yml`.

**Re-run failed jobs** resumes a matching GitHub draft and skips versions
already published. If recovery fails, release a new version. Never move,
reuse or delete a published tag or version.
