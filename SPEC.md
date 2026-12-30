# Behaviour specification

What every implementation in this repository does, so that a request keeps the same request id and the same trace
across services written in different languages. The shared cases in [`testdata/`](testdata) are part of this
specification: each implementation's tests read them.

Status of each part per language:

| Part | Java | Python |
|---|---|---|
| [`xrequestid` propagator](#1-the-xrequestid-propagator) | yes | yes |
| [Log record fields](#2-log-fields) | through the agent's MDC | yes (`bromo_logfields`) |
| [Trace header filter by host](#3-trace-header-filter-by-host) | yes | yes (`bromo_hostfilter`) |
| [Apply deployment service-name prefixes](#4-apply-deployment-service-name-prefixes) | yes | yes (opt-in automatic startup) |
| [Java messaging](#5-java-messaging) | ONS and RocketMQ | separate HTTP SDK instrumentation |
| [Prometheus metrics](#7-prometheus-metrics) | opt-in Spring-managed Prometheus registry | no |

## 1. The `xrequestid` propagator

A text map propagator, selected by name: `OTEL_PROPAGATORS=tracecontext,xrequestid`.

| | |
|---|---|
| Header | `x-request-id`, lower case, on every channel the instrumentation propagates context on (HTTP, gRPC metadata, message headers) |
| In process | the baggage entry `request_id` |
| Order | after `tracecontext`, so that extraction can fall back to the trace id just extracted |

### Extract

1. Read `x-request-id`. Several values (repeated headers) count as one value joined with commas.
2. Split the value on commas and take the **last non-blank part**, trimmed of white space.
3. Keep it when it matches `[A-Za-z0-9._-]{1,128}`. Such a value is safe in a header, a log line and a message
   property.
4. Otherwise, or without the header: the trace id of the span context already extracted (32 lower-case hex
   characters), so that whatever did arrive still correlates.
5. Otherwise: a new random id in the same format, never all zeros.
6. Store it as the baggage entry `request_id`; other baggage entries are kept.

Cases: [`testdata/request-id.json`](testdata/request-id.json) (steps 1 to 3).

### Inject

Write the baggage entry `request_id` as `x-request-id` when there is one; write nothing otherwise.

### Failures

The propagator never throws or raises: a composite propagator calls the configured propagators in turn, and a
failure here must not cost the others, `traceparent` included. On a failure, extract returns the context it was given
and inject writes nothing.

### The `baggage` propagator

In Python, select `bromo_baggage` to propagate other W3C baggage while keeping `request_id` on
`x-request-id`. The standard `baggage` propagator includes `request_id` in the baggage header.

## 2. Log fields

Each log record carries:

| Field | Value | Outside a request |
|---|---|---|
| `request_id` | the baggage entry `request_id` | empty |
| `trace_id` | the current span's trace id, 32 lower-case hex characters | empty |
| `span_id` | the current span's span id, 16 lower-case hex characters | empty |

- **Java**: the OpenTelemetry agent writes `trace_id` and `span_id` to the logging MDC, and with
  `OTEL_INSTRUMENTATION_LOGBACK_MDC_ADD_BAGGAGE=true` the request id as `baggage.request_id`. The log format maps
  that to `request_id`.
- **Python**: the instrumentor `bromo_logfields` sets the three as attributes of every `logging.LogRecord`, empty
  strings outside a request, so a format string such as `%(request_id)s` never fails. A value the log call itself
  passes under one of these names (`extra={"request_id": ...}`) wins.

## 3. Trace header filter by host

Some outbound HTTP calls must not carry trace headers: calls to partners outside the system, which may sign every
header or reject unknown ones, and must not learn internal ids. The filter decides per call, from the target host,
whether the call carries `traceparent`, `tracestate` and `x-request-id`.

| Setting (environment variable / Java system property) | Effect |
|---|---|
| neither | every host gets trace headers |
| `BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS` / `bromo.otel.propagation.excluded-hosts` | deny list: these hosts get none, every other host does |
| `BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS` / `bromo.otel.propagation.internal-hosts` | allow list: only these hosts get them |
| both | only the internal hosts, minus the excluded ones: excluded wins |

- Comma-separated patterns. A pattern is a host name or IP address, `*.` plus a domain suffix (`*.bank.example`
  matches `pay.bank.example` and `a.b.bank.example`, not `bank.example`), or `*` for every host.
- Matching ignores case and a trailing dot. A pattern written as a URL or with a port is reduced to its host;
  IPv6 brackets are removed.
- A call whose host is unknown gets trace headers only without an allow list.
- Decided per call: a call made within a filtered one (from its callback, say) is decided on its own host.
- The call's client span is still recorded; only the headers are left out. Extraction is unchanged.
- HTTP clients only; gRPC and messaging are not filtered.

Cases: [`testdata/host-policy.json`](testdata/host-policy.json).

- **Java**: Java system properties or environment variables, as above. Covers every HTTP client the agent
  instruments.
- **Python**: the environment variables. The instrumentor `bromo_hostfilter` wraps the configured propagators and
  reads the target host from the client span the HTTP client instrumentations (requests, urllib, urllib3, httpx,
  aiohttp-client) start before they inject. The decision does not depend on
  sampling: with either list set, an HTTP client span the sampler drops is recorded without being sampled, so that its
  host is known; it is not exported, and the headers sent still say "not sampled". A call under a span that is not
  recording all the same (a tracer provider other than the SDK's) counts as one to an unknown host.

## 4. Apply deployment service-name prefixes

The Java extension preserves explicit `OTEL_SERVICE_NAME` (system property `otel.service.name`) and
`service.name` in `OTEL_RESOURCE_ATTRIBUTES` without adding a prefix. Otherwise, a nonblank
`SERVICE_NAME` overrides the agent's detected name, even without a prefix. The corresponding JVM
property `-Dservice.name` takes precedence over `SERVICE_NAME`.
Blank or missing `SERVICE_NAME` falls back to detection.

`OTEL_SERVICE_NAME_PREFIX` (system property `otel.service.name.prefix`) applies to both `SERVICE_NAME`
and detected names. For example, `SERVICE_NAME=orders` and `OTEL_SERVICE_NAME_PREFIX=example`
produce `example-orders`. Missing, unknown and already-prefixed names receive no additional prefix.

Python automatic startup uses `OTEL_SERVICE_NAME_PREFIX`, with the base name chosen from
`OTEL_SERVICE_NAME`, `SERVICE_NAME` or `service.name` in `OTEL_RESOURCE_ATTRIBUTES`, in that order.
It applies the prefix before SDK initialization and preserves an already-prefixed name.

## 5. Java messaging

- ONS producers inject the configured propagators into the SDK's outgoing message properties.
  The original application message retains its own user properties.
- A single-message push callback or transaction check extracts its parent from the message.
  Each attempt gets a new span. The previous context is restored on return and on failure.
  A batch callback for multiple messages links to their valid contexts without choosing one as the parent.
- A non-empty pull or a failed poll produces a receive span. Processing after the poll has no automatic scope.
- The native RocketMQ 5.x instrumentation owns propagation and span creation. The extension adds
  `server.address` and `server.port` when the SDK returns an unambiguous endpoint.
- No message payloads, credentials or arbitrary message properties are copied into span attributes.

## 6. Python RocketMQ HTTP endpoints

- Send, receive and process spans also expose legacy `messaging.system=rocketmq` and
  `messaging.operation` (`publish`, `receive`, `process`) alongside current messaging attributes.
  Mirror the HTTP access point in `net.peer.name` and `net.peer.port` when known.
- Empty batches and the SDK's `MessageNotExist` exception produce no receive span. Preserve the
  SDK return value or exception. For non-empty polls and other failures, include the time spent polling.
- Send and receive spans use the local SDK client's HTTP access point for `server.address` and
  `server.port`. Use the explicit port when present, otherwise 80 for HTTP or 443 for HTTPS.
  Exclude credentials, paths and query strings. The gateway does not expose the backend broker address.
- A process span uses the receiving client's endpoint for the original message object, even if the
  poll was not sampled. This applies to ordinary, ordered and transaction half messages.
  Do not propagate the endpoint in message properties or retain messages after the caller releases them.
- When the endpoint is unavailable, omit its attributes and preserve message processing.

## 7. Prometheus metrics

The Java extension accepts `BROMO_PROMETHEUS_ENABLED` (system property `bromo.prometheus.enabled`),
defaulting to false. This switch is an exception to the naming convention below. When enabled, use a
nonempty snapshot from the application's Spring-managed Prometheus registry in place of the agent's
original metric batch. Spring Boot 3 and 4 applications need no scrape endpoint. Prefer the native
registry backing a `PrometheusMeterRegistry` singleton. Otherwise accept a Spring singleton of type
`CollectorRegistry` (simpleclient) or `PrometheusRegistry` (Prometheus Java 1.x). Count references to the
same object once and fall back if multiple distinct registries have equal priority. Ignore unmanaged
instances and forget removed singletons.
Preserve resource attributes, sample names and labels. Use cumulative monotonic sums for counters,
histogram buckets and counts, and gauges for other samples. Fall back to the original batch on missing,
empty, oversized or failed collection. Reevaluate on each export. Preserve traces and logs.

## 8. Java HTTP client path grouping

`BROMO_OTEL_HTTP_CLIENT_PATHS_ENABLED` (`bromo.otel.http.client.paths.enabled`) defaults to true.
An explicit `false` disables span enrichment and the default Spring client URI fallback.
When enabled, enrich existing HTTP CLIENT spans at start using `url.template` or, if absent,
the path from `url.full`. Discard the authority, query and fragment for grouping. Preserve template
placeholders. Keep short alphabetic words with hyphens or underscores and API versions such as
`v1`. Replace numeric, UUID, encoded and other unrecognized segments with `{id}`.
Treat absent, blank, `/*`, `none` and `unknown` values as missing (case insensitive).
Only fill missing `url.template` and `endpoint`. Change method-only names to `METHOD /path`.
Keep the original URL and all other names. Limit grouping to 512 distinct paths per processor and
skip paths longer than 512 characters. Keep previously admitted paths when the limit is reached.

With Prometheus collection enabled, apply the same missing-value check to the `uri` tag returned by
Spring's default synchronous HTTP client observation convention. Derive a normalized path from
the current HTTP(S) request before aggregation, independently of span sampling. Keep the original
tag on failure or when the separate 512-path budget per application class loader is exhausted.

## Naming

Settings of this project use the prefix `BROMO_OTEL_` (system properties `bromo.otel.`), not `OTEL_`: that prefix
belongs to the OpenTelemetry specification. The propagator name `xrequestid` follows the style of the built-in names
(`tracecontext`, `b3multi`, `xray`).
