# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

"""OpenTelemetry finds both by name once the package is installed, as auto-instrumentation does."""

import os
import subprocess
import sys

SCRIPT = """
from opentelemetry import propagate
from opentelemetry.util._importlib_metadata import entry_points

fields = propagate.get_global_textmap().fields
assert {"traceparent", "baggage", "x-request-id"} <= set(fields), fields

(instrumentor,) = entry_points(group="opentelemetry_instrumentor", name="bromo_logfields")
assert instrumentor.load().__name__ == "LogFieldsInstrumentor"
(instrumentor,) = entry_points(group="opentelemetry_instrumentor", name="bromo_aliyun_mq_http")
assert instrumentor.load().__name__ == "AliyunMqHttpInstrumentor"
print("ok")
"""


def test_entry_points():
    env = dict(os.environ, OTEL_PROPAGATORS="tracecontext,bromo_baggage,xrequestid")
    result = subprocess.run([sys.executable, "-c", SCRIPT], env=env, capture_output=True, text=True)

    assert result.returncode == 0, result.stderr
    assert result.stdout.strip() == "ok"
