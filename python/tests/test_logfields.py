# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

import logging

import pytest
from opentelemetry import baggage, context, trace
from opentelemetry.trace import NonRecordingSpan, SpanContext, TraceFlags

from bromo_otel.logfields import LogFieldsInstrumentor


@pytest.fixture
def instrumented():
    instrumentor = LogFieldsInstrumentor()
    instrumentor.instrument()
    yield
    instrumentor.uninstrument()


def record():
    return logging.getLogger("test").makeRecord("test", logging.INFO, __file__, 1, "message", (), None)


def test_fields_within_a_request(instrumented):
    span = NonRecordingSpan(SpanContext(0x0AF7651916CD43DD8448EB211C80319C, 0x00F067AA0BA902B7, False, TraceFlags(1)))
    ctx = baggage.set_baggage("request_id", "req-1", trace.set_span_in_context(span))
    token = context.attach(ctx)
    try:
        r = record()
    finally:
        context.detach(token)

    assert (r.request_id, r.trace_id, r.span_id) == ("req-1", "0af7651916cd43dd8448eb211c80319c", "00f067aa0ba902b7")


def test_empty_strings_outside_a_request(instrumented):
    r = record()

    assert (r.request_id, r.trace_id, r.span_id) == ("", "", "")
    assert logging.Formatter("%(request_id)s|%(trace_id)s|%(span_id)s").format(r) == "||"


def test_uninstrument_restores_the_factory():
    before = logging.getLogRecordFactory()
    instrumentor = LogFieldsInstrumentor()
    instrumentor.instrument()
    instrumentor.uninstrument()

    assert logging.getLogRecordFactory() is before
