# bromo-otel-java-extension

An extension for the [OpenTelemetry Java agent](https://github.com/open-telemetry/opentelemetry-java-instrumentation).
The agent itself is not modified: the extension loads through the agent's official extension point
(`-Dotel.javaagent.extensions`), the same way as its own `b3` or `jaeger` propagators. The behaviour is specified in
[SPEC.md](../SPEC.md).

| Package | Feature | Agent extension point |
|---|---|---|
| `dev.bromo.otel.requestid` | the `xrequestid` propagator | `ConfigurablePropagatorProvider` |
| `dev.bromo.otel.hostfilter` | trace headers kept off configured hosts | `AutoConfigurationCustomizerProvider`, `InstrumenterCustomizerProvider` |
| `dev.bromo.otel.http` | HTTP client span grouping and Spring client URI fallback | `AutoConfigurationCustomizerProvider`, `SpanProcessor`, `InstrumentationModule` |
| `dev.bromo.otel.servicename` | prefix the service name detected by the agent | `AutoConfigurationCustomizerProvider` |
| `dev.bromo.otel.messaging` | ONS tracing and RocketMQ 5.x endpoints | `InstrumentationModule`, `InstrumenterCustomizerProvider` |
| `dev.bromo.otel.prometheus` | opt-in Prometheus metrics over the existing exporter | `InstrumentationModule`, `AutoConfigurationCustomizerProvider` |

## Use it

```shell
java -javaagent:/otel/opentelemetry-javaagent.jar \
     -Dotel.javaagent.extensions=/otel/bromo-otel-java-extension.jar \
     -Dotel.propagators=tracecontext,xrequestid \
     -Dotel.instrumentation.logback-mdc.add-baggage=true \
     -jar app.jar
```

Every `-Dotel.x.y` option has an environment variable `OTEL_X_Y` with the same meaning; containers usually use the
variables. Propagation works without any backend: set `OTEL_TRACES_EXPORTER`, `OTEL_METRICS_EXPORTER` and
`OTEL_LOGS_EXPORTER` to `none` until one exists.

- List `xrequestid` after `tracecontext`. Do not add `baggage`: it would send every baggage entry, this one
  included, in a `baggage` header.
- Logs: the agent puts `trace_id` and `span_id` in the MDC, and with `add-baggage` the request id as
  `baggage.request_id`. Map that to `request_id` in the log format, e.g. Logback `%X{baggage.request_id}`.
- Use the OpenTelemetry agent, or a distribution of it that loads extensions. Some vendors' own agents do not load
  extensions; vendors that accept OTLP take this agent's data directly.

## Prometheus metrics

Set `BROMO_PROMETHEUS_ENABLED=true` at JVM startup to prefer the application's Prometheus registry.
The switch defaults to off. Keep the existing agent extension path, OTLP endpoint, headers and export
interval. Use `OTEL_METRICS_EXPORTER=otlp` for OTLP delivery. Setting it to `none` disables both sources.

Spring Boot 3.x and 4.x applications can keep `/actuator/prometheus` disabled. With Spring Boot metrics
auto-configuration enabled, `micrometer-registry-prometheus` normally creates a `PrometheusMeterRegistry`
bean. The extension reads its backing Prometheus registry directly. The dependency alone cannot supply
metrics if no registry bean is created. The extension never requests a bean or scrapes an HTTP endpoint.

The extension observes Spring singleton registration and removal. It prefers the registry behind a
`PrometheusMeterRegistry`, then a native `CollectorRegistry` or `PrometheusRegistry` singleton. References
to the same registry count once. Standalone instances outside Spring are ignored. If more than one
distinct registry has the highest priority, the extension keeps the original OTel batch.

Each export uses one source. A missing registry, an empty snapshot, a collection error or more than
10,000 samples preserves the original OTel metrics for that cycle. The next export tries again.
Delivery errors follow the existing exporter's retry policy. The extension adds no HTTP client, timer
or service credentials. The application supplies its own Prometheus client.

`mvn verify` runs the Java agent in isolated JVMs without Actuator, using Spring Framework 6 and 7
with simpleclient 0.16.0 and Prometheus Java 1.x. To exercise the newer Spring 7 and Prometheus pair,
run `mvn verify -Dspring7.version=7.0.9 -Dprometheus-model.version=1.7.0`.

Classic histograms export cumulative
`_bucket` samples with `le` labels, plus count and sum when available. Native-only histograms use the
classic `+Inf` bucket without native bucket detail. Summary quantiles retain their `quantile` labels.
The extension does not generate a scrape health metric (`up`).

## Java messaging

The agent loads the extension with the same settings shown above. Neither client is bundled in the extension.

| Client tested | Behaviour |
|---|---|
| Alibaba Cloud ONS for RocketMQ 4.x (`ons-client:1.8.8.8.Final`) | Traces synchronous, asynchronous, one-way, delayed, ordered and transactional sends, transaction checks, push callbacks, batches and polling. |
| Apache RocketMQ (`rocketmq-client-java:5.0.7`) | Adds the routed endpoint from the send receipt or received message to the agent's existing spans. Requires the agent's RocketMQ 5.x instrumentation. |

ONS uses the `dev.bromo.aliyun-ons` scope. To disable that module, set
`OTEL_INSTRUMENTATION_BROMO_ALIYUN_ONS_ENABLED=false`. The HTTP host filter applies only to HTTP.
Use `tracecontext,xrequestid` on both sides to carry the trace and request ID. Multi-message batches
and polls use span links. See [the messaging contract](../SPEC.md#5-java-messaging).

The endpoint can identify a proxy in managed deployments. Missing or ambiguous routes leave the address
unset. A failed send may have no receipt. Check the exported span before relying on a backend's topology view.

## Group outbound HTTP calls by path

Path grouping is enabled by default. Set `BROMO_OTEL_HTTP_CLIENT_PATHS_ENABLED=false` to opt out.
For HTTP client spans, the extension fills missing `url.template` and `endpoint` attributes and expands
method-only span names. Blank values, `/*`, `unknown` and `none` count as missing.

With `BROMO_PROMETHEUS_ENABLED=true`, the extension also fills missing `uri` tags in Spring's
`DefaultClientRequestObservationConvention` using the request URI before Micrometer aggregation.
This affects all consumers of those observations, including local Prometheus scrapes. It works with
unsampled requests and keeps existing route templates. Custom conventions that bypass the default
`uri` method and other HTTP libraries are outside this fallback. Set
`OTEL_INSTRUMENTATION_BROMO_SPRING_CLIENT_PATHS_ENABLED=false` to disable only this instrumentation.
Restart after changing settings. Previously aggregated metrics retain their original tags.

| Request | Client span name | Path for grouping |
|---|---|---|
| `GET /v1/items/123?expand=true` | `GET /v1/items/{id}` | `/v1/items/{id}` |
| `GET /v1/items/456` | `GET /v1/items/{id}` | `/v1/items/{id}` |
| `GET /v1/items/search` | `GET /v1/items/search` | `/v1/items/search` |

Review path conventions before deploying the extension. In the absence of a framework template,
the fallback uses heuristics. Alphabetic slugs can contain personal data, and static segments with
digits can be grouped together. Disable grouping for services with sensitive text in paths.
The original `url.full` is unchanged. Check fresh client spans and any downstream aggregation rules
separately. Disable the switch and restart the service to roll back.

## Keep trace headers off partner calls

| Environment variable (system property) | Effect |
|---|---|
| neither | every host gets trace headers |
| `BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS` (`bromo.otel.propagation.excluded-hosts`) | deny list: these hosts get none, every other host does. For a service that calls a few partners |
| `BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS` (`bromo.otel.propagation.internal-hosts`) | allow list: only these hosts get them. For a service where a partner missing from a list must not leak; every internal host form must be listed, or that hop loses its trace |
| both | only the internal hosts, minus the excluded ones: excluded wins |

```shell
BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS=api.partner.example,*.bank.example
BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS=*.svc.cluster.local,localhost
```

Pattern syntax and the exact rules: [SPEC.md §3](../SPEC.md#3-trace-header-filter-by-host). The agent logs the
extension version, effective rule and resolved service name once at startup:

```
bromo-otel-java-extension - version: <version>
bromo-otel-java-extension - service.name: example-orders
bromo-otel-java-extension: HTTP trace headers go to all hosts except [api.partner.example, *.bank.example]
```

Covers every HTTP client the agent instruments: RestTemplate and RestClient through their HTTP libraries, Feign,
OkHttp, Apache HttpClient, the JDK clients, WebClient. Not gRPC or messaging.

## In a container image

Put the agent and the extension in the image, and the settings in its environment:

```dockerfile
COPY opentelemetry-javaagent.jar bromo-otel-java-extension.jar /otel/
ENV JAVA_TOOL_OPTIONS="-javaagent:/otel/opentelemetry-javaagent.jar" \
    OTEL_JAVAAGENT_EXTENSIONS=/otel/bromo-otel-java-extension.jar \
    OTEL_PROPAGATORS=tracecontext,xrequestid \
    OTEL_INSTRUMENTATION_LOGBACK_MDC_ADD_BAGGAGE=true
```

A deployment then overrides any of them with a variable of the same name, and turns the agent off with
`OTEL_JAVAAGENT_ENABLED=false`.

The Java extension preserves explicit `OTEL_SERVICE_NAME` (system property `otel.service.name`) and
`service.name` in `OTEL_RESOURCE_ATTRIBUTES` without adding a prefix. Otherwise, a nonblank
`SERVICE_NAME` overrides the agent's detected name, even without a prefix. The corresponding JVM
property `-Dservice.name` takes precedence over `SERVICE_NAME`.
Blank or missing `SERVICE_NAME` falls back to detection.

`OTEL_SERVICE_NAME_PREFIX` (system property `otel.service.name.prefix`) applies to both `SERVICE_NAME`
and detected names. For example, `SERVICE_NAME=orders` and `OTEL_SERVICE_NAME_PREFIX=example`
produce `example-orders`. Missing, unknown and already-prefixed names receive no additional prefix.

## Build

CI tests JDK 8, 17, 21 and 25 independently. On JDK 17 or later, run the full JUnit 6 suite:

```shell
mvn verify
```

`mvn verify` runs the unit tests, which read the shared cases in [`../testdata`](../testdata), then the integration
tests ([`AgentIT`](src/test/java/dev/bromo/otel/AgentIT.java)): a JVM with the real agent and the packaged jar
attached, making HTTP calls to a local server. [OnsIT](src/test/java/dev/bromo/otel/messaging/OnsIT.java)
runs the ONS SDK with an in-memory transport and no broker.

On JDK 8, build the extension and run the standalone [agent tests](src/smoke). JUnit 6 requires JDK 17.

```shell
export JAVA_HOME=/path/to/jdk8
mvn -Dmaven.test.skip=true pre-integration-test
JAVA8_HOME="$JAVA_HOME" src/smoke/java8-smoke.sh
```

The script uses the compiler and runtime in `JAVA8_HOME`. It checks HTTP propagation without ONS, then runs
an ONS consumer and producer with an in-memory transport and no application-side OpenTelemetry API.
The ONS check verifies context propagation and cleanup between messages.

The jar is `target/bromo-otel-java-extension-<version>.jar`. CI builds it on every change to `main` (the
`bromo-otel-java-extension` artifact of the `java` workflow); a tag `java/vX.Y.Z` publishes it as a GitHub release.

## Agent versions

The host filter and RocketMQ enrichment use the agent's instrumenter customizer, an incubating API. Before using another agent version,
set `opentelemetry-javaagent.version` in [`pom.xml`](pom.xml) to it and run `mvn verify`: the integration tests
attach that agent.
