# Contributing

Issues and pull requests are welcome.

## Behaviour first

[SPEC.md](SPEC.md) is the contract every language follows. A change in behaviour changes SPEC.md and, where it
applies, the shared cases in [`testdata/`](testdata) in the same pull request, together with every implementation
the change affects. The tests of each language read those cases, so the implementations cannot drift apart unnoticed.

## Build and test

| | |
|---|---|
| Java | `cd java && mvn verify` (JDK 17+): unit tests, then integration tests with the real OpenTelemetry agent |
| Python | `cd python && uv run pytest` (or `pip install -e . pytest && pytest`) |

CI runs the job of each language whose files a pull request changes.

## Style

- Code, comments and documentation in English.
- Each source file starts with the license header:
  `Copyright The bromo-dev Authors` / `SPDX-License-Identifier: Apache-2.0`.
- Keep the extensions free of dependencies of their own: they run inside other people's applications.

## Releases

Each language is versioned on its own and released from a tag: `java/vX.Y.Z` or `python/vX.Y.Z`. The tag is the
only place the version is written: no commit changes it.

```shell
git tag java/v0.2.0 && git push origin java/v0.2.0
```

[`release.yml`](.github/workflows/release.yml) then builds and tests that version and publishes a GitHub release
with the files attached.

- **Java**: the pom's version is `${revision}`. A release builds with `-Drevision=X.Y.Z` from the tag, and the
  flatten plugin writes that version into the pom inside the jar and the one published. Local builds use the
  `revision` property in [`java/pom.xml`](java/pom.xml), a `-SNAPSHOT`: raise it after a release, or override it,
  `mvn verify -Drevision=0.2.0`.
- **Python**: setuptools-scm takes the version from the latest `python/v*` tag; between tags a build gets a dev
  version of the next one (`0.2.1.dev3+g1234abc`).

By contributing you agree that your contribution is licensed under the [Apache License 2.0](LICENSE).
