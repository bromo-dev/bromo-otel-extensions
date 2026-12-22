# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

"""The package as a service runs it: a script started by ``opentelemetry-instrument``, with the requests
instrumentation, calling a local server that records the headers it receives. Once as ``localhost`` (an internal
host) and once as ``127.0.0.1`` (excluded)."""

import json
import os
import subprocess
import sys
import sysconfig
from importlib.metadata import version

import pytest

SCRIPT = r"""
import http.server, json, logging, threading
import requests
from opentelemetry import baggage, context, propagate, trace

received = {}

class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        received[self.path] = {k.lower(): v for k, v in self.headers.items()}
        self.send_response(204)
        self.end_headers()

    def log_message(self, *args):
        pass

server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
threading.Thread(target=server.serve_forever, daemon=True).start()
port = server.server_address[1]

# A request as the server instrumentations start it: extracted from the inbound headers.
inbound = {
    "traceparent": "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
    "x-request-id": "req-e2e",
    "baggage": "tenant=internal,request_id=from-baggage",
}
token = context.attach(propagate.extract(inbound))
with trace.get_tracer("e2e").start_as_current_span("request", kind=trace.SpanKind.SERVER):
    record = logging.getLogRecordFactory()("e2e", logging.INFO, "e2e.py", 1, "message", (), None)
    requests.get(f"http://localhost:{port}/internal", timeout=5)
    requests.get(f"http://127.0.0.1:{port}/partner", timeout=5)
context.detach(token)
server.shutdown()

print(json.dumps({
    "received": received,
    "log": {"request_id": record.request_id, "trace_id": record.trace_id, "span_id": record.span_id},
}))
"""


@pytest.mark.parametrize("flags", ["01", "00"], ids=["sampled", "not_sampled"])
def test_under_opentelemetry_instrument(flags):
    scripts = sysconfig.get_path("scripts")
    env = dict(
        os.environ,
        OTEL_PROPAGATORS="tracecontext,bromo_baggage,xrequestid",
        OTEL_TRACES_EXPORTER="none",
        OTEL_METRICS_EXPORTER="none",
        OTEL_LOGS_EXPORTER="none",
        BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS="127.0.0.1",
        NO_PROXY="*",
    )
    result = subprocess.run(
        [os.path.join(scripts, "opentelemetry-instrument"), sys.executable, "-c", SCRIPT.replace("902b7-01", f"902b7-{flags}")],
        env=env,
        capture_output=True,
        text=True,
        timeout=60,
    )

    assert result.returncode == 0, result.stderr
    package = "bromo-otel-python-extension"
    assert result.stderr.splitlines().count(f"{package} - version: {version(package)}") == 1
    out = json.loads(result.stdout.strip().splitlines()[-1])
    internal, partner = out["received"]["/internal"], out["received"]["/partner"]

    assert internal["x-request-id"] == "req-e2e"
    assert internal["baggage"] == "tenant=internal"
    assert internal["traceparent"].startswith("00-4bf92f3577b34da6a3ce929d0e0e4736-")
    assert internal["traceparent"].endswith(f"-{flags}")
    assert not {"traceparent", "tracestate", "baggage", "x-request-id"} & set(partner)
    assert out["log"]["request_id"] == "req-e2e"
    assert out["log"]["trace_id"] == "4bf92f3577b34da6a3ce929d0e0e4736"
    assert len(out["log"]["span_id"]) == 16
