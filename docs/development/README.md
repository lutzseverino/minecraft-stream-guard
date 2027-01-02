# Development

Build, test, and maintain both StreamGuard components.

## Setup and validation

Use Python 3, JDK 21, a POSIX shell, curl or wget, unzip, Node.js 24 or 26,
and pnpm 11.28.9. The plugin retains its Maven 3.9.16 wrapper and Java 17
bytecode target; the site retains its own pnpm lockfile and Vite toolchain.

Install site dependencies and run the canonical combined check from the
repository root:

```sh
pnpm --dir site install --frozen-lockfile
bash scripts/check.sh
```

The root check first tests the repository-owned sandbox verifier's input
selection using local Git fixtures, then invokes these component commands in order:

```sh
(cd plugin && ./mvnw --batch-mode --no-transfer-progress verify)
python3 .github/scripts/test-release-notes.py
(cd site && pnpm validate)
```

Maven enforces dependency convergence, Spotless formatting, compiler warnings
as errors, JUnit/ArchUnit tests, and jar shading. Its output is
`plugin/target/StreamGuard-<version>.jar`. The Python tests check
[release](../usage/reference/versioning.md) tags, changelog extraction and
publication retries offline. The [site development guide](../../site/docs/development/README.md)
describes its formatter, lint, TypeScript, tests, architecture, documentation,
registry integrity and static build checks. Site output is `site/dist/`.

CI runs the plugin checks with JDK 21 and site validation on both Node.js 24
and 26. Maven caches use `plugin/pom.xml`; site caches use
`site/pnpm-lock.yaml`. Component commands run in their respective directories.
No deployment is performed by these checks.

Run `node operations/repo-canon.mjs check` from the repository root to check
documentation links and indexes. It uses Git and the installed Repo Canon files
listed in `.repo-standards.json`.

The standalone sandbox uses `.scriptorium/Dockerfile` for both toolchains.
On pull requests that change the Dockerfile or its build workflow, the
`Sandbox image` job runs `docker build - < .scriptorium/Dockerfile` from the
repository root without sending the checkout as a build context.
For older revisions the verifier falls back to `.factory/Dockerfile`. It
stops before building if neither exists.

To verify the combined sandbox on a Mac with Docker and Git, run:

```sh
bash docs/development/verify-agent-sandbox.sh <full-commit-sha>
```

The script uses `TMPDIR` for scratch when set (otherwise `/var/tmp`), and fetches
that exact revision into a fresh directory. It adds Git and an unprivileged
`agent` user to the toolchain build without sending the checkout to Docker.
Inside the image, `agent` checks out the same revision, installs dependencies
and runs the plugin and site checks. It also runs the sandbox tests and Repo
Canon documentation check on revisions that include them. It prints the head, image
identity, user, tool versions, working directories and exit outcomes. It removes
its temporary checkout, container and image tag on exit. Keep the result on
the pull request.

## Documents

- [Plugin architecture](architecture.md): plugin dependency direction and composition.
- [Verified accounts](verified-accounts.md): Ledger operations, eligibility and storage.
- [Sandbox verification](verify-agent-sandbox.sh): Build the image and validate a fresh checkout as the unprivileged agent.
- [Documentation Templates](templates/README.md): documentation templates.
