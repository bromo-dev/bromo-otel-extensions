# bromo-otel-extensions

English | [中文](README.zh-CN.md)

Extensions for OpenTelemetry auto-instrumentation, in Java and Python, that add two things the upstream projects do
not have:

- **`x-request-id` propagation**: the `xrequestid` propagator carries a request id under its own header on every
  channel the instrumentation propagates context on (HTTP, gRPC, messaging, thread hand-offs), next to
  `traceparent`. A request keeps one id across services and languages, and every log line can show it.
- **Trace headers kept off partner calls**: outbound HTTP calls to listed hosts carry no `traceparent`,
  `tracestate` or `x-request-id`, while their client spans are still recorded. Upstream has no setting for this
  ([open-telemetry/opentelemetry-specification#1633](https://github.com/open-telemetry/opentelemetry-specification/issues/1633)).

Nothing in the application changes: no code, no dependency. The extensions load through the official extension
points: the Java agent's extension jar, Python's entry points.

| Language | Directory | Package | Works with |
|---|---|---|---|
| Java | [`java/`](java) | `dev.bromo:bromo-otel-java-extension` | OpenTelemetry Java agent 2.x (built and tested with 2.34.0), Java 8+ |
| Python | [`python/`](python) | `bromo-otel-python-extension` | OpenTelemetry auto-instrumentation for Python 3.14 and 3.15 |

**Status: 0.1, not yet published** to Maven Central or PyPI. The jar and the wheel are attached to each
[GitHub release](https://github.com/bromo-dev/bromo-otel-extensions/releases), or build from source (see each
directory's README).

Releases are per language: a tag `java/vX.Y.Z` or `python/vX.Y.Z` builds, tests and publishes that extension
([`release.yml`](.github/workflows/release.yml)).

## Quick start

Java, with the OpenTelemetry agent:

```shell
java -javaagent:opentelemetry-javaagent.jar \
     -Dotel.javaagent.extensions=bromo-otel-java-extension.jar \
     -Dotel.propagators=tracecontext,xrequestid \
     -Dotel.instrumentation.logback-mdc.add-baggage=true \
     -jar app.jar
```

Python, with auto-instrumentation:

```shell
pip install bromo-otel-python-extension   # once published; until then from python/
OTEL_PROPAGATORS=tracecontext,xrequestid opentelemetry-instrument python app.py
```

Optional, Java and Python: keep trace headers off partner hosts.

```shell
BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS=api.partner.example,*.bank.example
```

## How it behaves

The rules every implementation follows (which request id is kept, what is generated, how hosts match) are in
[SPEC.md](SPEC.md), with shared test cases in [`testdata/`](testdata) that each language's tests read.

## Repository layout

| Path | |
|---|---|
| [`SPEC.md`](SPEC.md) | behaviour shared by all languages |
| [`testdata/`](testdata) | test cases shared by all languages |
| [`java/`](java) | the Java agent extension (Maven) |
| [`python/`](python) | the Python package |

Each language is versioned and released on its own, tagged `java/vX.Y.Z` and `python/vX.Y.Z`.

## Contributing and security

See [CONTRIBUTING.md](CONTRIBUTING.md). Report vulnerabilities privately as described in [SECURITY.md](SECURITY.md).

## License

[Apache License 2.0](LICENSE). This project is not affiliated with or endorsed by the OpenTelemetry project or the
Cloud Native Computing Foundation; OpenTelemetry is a trademark of The Linux Foundation.
