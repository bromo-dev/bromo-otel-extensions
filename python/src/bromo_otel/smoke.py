# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

"""Check that startup registered the propagator, log fields and service name."""

import logging
import sys

from opentelemetry import propagate, trace
from opentelemetry.sdk.trace import TracerProvider
from opentelemetry.sdk.trace.export import SimpleSpanProcessor
from opentelemetry.sdk.trace.export.in_memory_span_exporter import InMemorySpanExporter


def main():
    provider = trace.get_tracer_provider()
    assert isinstance(provider, TracerProvider), "the SDK did not start"
    fields = propagate.get_global_textmap().fields
    assert {"traceparent", "x-request-id"} <= fields, f"propagator fields: {fields}"

    exporter = InMemorySpanExporter()
    provider.add_span_processor(SimpleSpanProcessor(exporter))
    with provider.get_tracer("smoke").start_as_current_span("check"):
        record = logging.getLogger("smoke").makeRecord("smoke", logging.INFO, "", 0, "test", (), None)
        assert record.trace_id and record.span_id, "the log fields are missing"

    span, = exporter.get_finished_spans()
    actual = span.resource.attributes["service.name"]
    assert actual == sys.argv[1], f"expected service.name={sys.argv[1]}, got {actual}"
    print(f"service.name={actual}")


if __name__ == "__main__":
    main()
