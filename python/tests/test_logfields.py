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


def test_a_field_passed_as_extra_wins_and_does_not_raise(instrumented):
    # logging refuses an extra whose name is already on the record: the fields must not be, for the caller.
    extra = {"request_id": "from-the-call", "order": 1}
    r = logging.getLogger("test").makeRecord("test", logging.INFO, __file__, 1, "message", (), None, extra=extra)

    assert (r.request_id, r.trace_id, r.order) == ("from-the-call", "", 1)
    assert extra == {"request_id": "from-the-call", "order": 1}


def test_other_names_already_on_the_record_are_still_refused(instrumented):
    with pytest.raises(KeyError):
        logging.getLogger("test").makeRecord("test", logging.INFO, __file__, 1, "m", (), None, extra={"message": "x"})


def test_uninstrument_restores_logging():
    before = logging.getLogRecordFactory(), logging.Logger.makeRecord
    instrumentor = LogFieldsInstrumentor()
    instrumentor.instrument()
    instrumentor.uninstrument()

    assert (logging.getLogRecordFactory(), logging.Logger.makeRecord) == before
