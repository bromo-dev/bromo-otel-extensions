# bromo-otel-python-extension

Additions to [OpenTelemetry Python](https://github.com/open-telemetry/opentelemetry-python) auto-instrumentation,
registered through entry points: installing the package is enough, no code changes. The behaviour is specified in
[SPEC.md](https://github.com/bromo-dev/bromo-otel-extensions/blob/main/SPEC.md).

| Entry point | Group | What it does |
|---|---|---|
| `xrequestid` | `opentelemetry_propagator` | propagates `x-request-id` under its own header, held in process as the baggage entry `request_id` |
| `bromo_hostfilter` | `opentelemetry_instrumentor` | keeps trace headers off outbound HTTP calls to listed hosts |
| `bromo_logfields` | `opentelemetry_instrumentor` | puts `request_id`, `trace_id` and `span_id` on every log record |

## Use it

```shell
pip install opentelemetry-distro opentelemetry-exporter-otlp-proto-http
opentelemetry-bootstrap -a install
pip install bromo-otel-python-extension

OTEL_PROPAGATORS=tracecontext,xrequestid \
OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf \
opentelemetry-instrument python app.py
```

- List `xrequestid` after `tracecontext`. Do not add `baggage`: it would send every baggage entry, this one
  included, in a `baggage` header.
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
  It works with the HTTP client instrumentations (requests, urllib, urllib3, httpx, aiohttp-client) and needs their
  client span to be recording, as it is with the default sampler. Without either list it changes nothing. Off:
  `OTEL_PYTHON_DISABLED_INSTRUMENTATIONS=bromo_hostfilter`.

The module can also be used directly:

```python
from bromo_otel.requestid import current_request_id

current_request_id()  # the request id of the current context, or None outside a request
```

## Automatic startup

When either Bromo instrumentor starts, it prints `bromo-otel-python-extension - version: <version>`
to standard error once per interpreter.

After installing this extension's wheel, use its runtime profile to prepare a Python 3.8 or 3.9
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

CI tests Python 3.8 through 3.15 with the newest compatible OpenTelemetry packages.
For automatic startup, `python -m bromo_otel.autostart requirements` returns a bundled
requirements file on Python 3.8, 3.9, 3.14 and 3.15. Each Python version has an independent
set of pinned runtime dependencies.

## Develop

```shell
uv run pytest                  # or: pip install -e . pytest && pytest
uv run --python 3.8 pytest     # another Python
```

`tests/test_end_to_end.py` runs a script under `opentelemetry-instrument` with the requests instrumentation, as a
service runs. The tests read the cases shared with the Java implementation in
[`../testdata`](https://github.com/bromo-dev/bromo-otel-extensions/tree/main/testdata).
