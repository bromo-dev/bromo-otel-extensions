# bromo-otel-python-extension

Additions to [OpenTelemetry Python](https://github.com/open-telemetry/opentelemetry-python) auto-instrumentation,
registered through entry points: installing the package is enough, no code changes. The behaviour is specified in
[SPEC.md](https://github.com/bromo-dev/bromo-otel-extensions/blob/main/SPEC.md).

| Entry point | Group | What it does |
|---|---|---|
| `xrequestid` | `opentelemetry_propagator` | propagates `x-request-id` under its own header, held in process as the baggage entry `request_id` |
| `bromo_baggage` | `opentelemetry_propagator` | propagates W3C baggage while keeping the request ID on its dedicated header |
| `bromo_hostfilter` | `opentelemetry_instrumentor` | keeps trace headers off outbound HTTP calls to listed hosts |
| `bromo_logfields` | `opentelemetry_instrumentor` | puts `request_id`, `trace_id` and `span_id` on every log record |
| `bromo_aliyun_mq_http` | `opentelemetry_instrumentor` | traces publishes, ordinary and ordered receives, and transaction half-message receives when `mq-http-sdk` is installed |

## Use it

```shell
pip install opentelemetry-distro opentelemetry-exporter-otlp-proto-http
opentelemetry-bootstrap -a install
pip install bromo-otel-python-extension

OTEL_PROPAGATORS=tracecontext,xrequestid \
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf \
opentelemetry-instrument python app.py
```

- List `xrequestid` after `tracecontext`. To propagate additional baggage over HTTP and gRPC, use
  `OTEL_PROPAGATORS=tracecontext,bromo_baggage,xrequestid`. This keeps `request_id` on `x-request-id`.
- Propagation works without any backend: set `OTEL_TRACES_EXPORTER`, `OTEL_METRICS_EXPORTER` and
  `OTEL_LOGS_EXPORTER` to `none` until one exists.
- Log fields: use them in a format, `%(request_id)s %(trace_id)s %(span_id)s`; a JSON formatter finds them as record
  attributes. Outside a request they are empty strings, so a format never fails. Off:
  `OTEL_PYTHON_DISABLED_INSTRUMENTATIONS=bromo_logfields`.
- Partner calls: list the hosts that must get no trace headers. Their client spans are still recorded.

  ```shell
  BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS=api.partner.example,*.bank.example   # deny list
  BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS=*.svc.cluster.local                   # or an allow list
  ```

  Patterns and precedence: [SPEC.md §3](https://github.com/bromo-dev/bromo-otel-extensions/blob/main/SPEC.md#3-trace-header-filter-by-host).
  It works with the HTTP client instrumentations (requests, urllib, urllib3, httpx, aiohttp-client), whether or not the
  call is sampled. In code, instrument it before those clients. Without either list it changes nothing. Off:
  `OTEL_PYTHON_DISABLED_INSTRUMENTATIONS=bromo_hostfilter`.

The module can also be used directly:

```python
from bromo_otel.requestid import current_request_id

current_request_id()  # the request id of the current context, or None outside a request
```

### Aliyun RocketMQ HTTP

The SDK instrumentor carries W3C trace context and baggage in message properties. It carries the request
ID in the dedicated `x-request-id` property. Baggage is current during `process_record()` and restored when the
handler finishes. Send, receive and process spans report the SDK's HTTP access point in
`server.address` and `server.port`. An explicit port takes precedence over the HTTP (80) or HTTPS (443)
default. The SDK does not expose the broker behind the gateway.
For older backends, spans also carry `net.peer.name`, `net.peer.port`, `messaging.system` and
`messaging.operation`. A send uses the legacy operation `publish` and the current operation `send`.

Empty batches and `MessageNotExist` produce no receive span. The caller still receives the original
result or exception. Other failures produce an error span with the time spent polling.

Pass the original message returned by a traced poll to `process_record()`. The extension associates
the receiving endpoint with that object, including for ordered batches and transaction half messages.
It does not write endpoint details into message properties or assume the producer uses the same gateway.
Send and process spans carry the message tag when present.
Receive spans link to the publish spans of the messages in the batch and include each message's
tag on its link. A receive span has a tag attribute when every message in the batch shares that tag.
Use `process_record()` where the consumer calls its handler to start a span for that message and
make its context current:

```python
from bromo_otel.aliyun_mq_http import process_record

for message in consumer.consume_message_orderly(batch_size=16, wait_seconds=1):
    with process_record(message, topic="orders", consumer_group="workers"):
        handle_message(message)
```

Use `transactional=True` in handlers for transaction half messages. The SDK remains an application
dependency. Disable the automatic SDK hooks with `OTEL_PYTHON_DISABLED_INSTRUMENTATIONS=bromo_aliyun_mq_http`.

## Automatic startup

When a Bromo instrumentor starts, it prints `bromo-otel-python-extension - version: <version>`
to standard error once per interpreter.

After installing this extension's wheel, use its runtime profile to prepare a Python 3.14 or 3.15
interpreter for automatic instrumentation:

```shell
python -m pip install -r "$(python -m bromo_otel.autostart requirements)"
python -m bromo_otel.autostart install
```

The setup command installs a `sitecustomize.py` hook and requires that the interpreter has no
existing `sitecustomize.py` in its site-packages. The hook starts OpenTelemetry on each startup.
It defaults to `tracecontext,xrequestid` propagation and disabled exporters. Deployments can
override those settings using environment variables and set `OTEL_SDK_DISABLED=true` to opt out.

Define the prefix and collector settings in the common ConfigMap for the namespace:

```yaml
apiVersion: v1
kind: ConfigMap
metadata:
  name: platform-env
data:
  OTEL_SERVICE_NAME_PREFIX: example
  OTEL_TRACES_EXPORTER: otlp
  OTEL_EXPORTER_OTLP_ENDPOINT: https://collector.example.com
```

In the service's container spec, reference that ConfigMap and set the service name:

```yaml
envFrom:
  - configMapRef:
      name: platform-env
env:
  - name: OTEL_SERVICE_NAME
    value: orders
```

The service exports as `example-orders`. Name precedence is `OTEL_SERVICE_NAME`, then
`SERVICE_NAME`, then `service.name` in `OTEL_RESOURCE_ATTRIBUTES`. An empty prefix leaves the
name as supplied. An already-prefixed name is preserved. Load collector credentials from a Secret.

## Supported versions

The extension supports Python 3.14 and 3.15. Each minor version has its own runtime requirements file.
For Elasticsearch, use the client's
[native OpenTelemetry instrumentation](https://www.elastic.co/docs/reference/elasticsearch/clients/python/opentelemetry).

## Develop

```shell
uv run --python 3.14 pytest
uv run --python 3.15 pytest
```

`tests/test_end_to_end.py` runs a script under `opentelemetry-instrument` with the requests instrumentation, as a
service runs. The tests read the cases shared with the Java implementation in
[`../testdata`](https://github.com/bromo-dev/bromo-otel-extensions/tree/main/testdata).
