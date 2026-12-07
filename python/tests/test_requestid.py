# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

import json
import pathlib

import pytest
from opentelemetry import baggage, trace
from opentelemetry.context import Context
from opentelemetry.trace import NonRecordingSpan, SpanContext, TraceFlags

from bromo_otel.requestid import XRequestIdPropagator, current_request_id, new_request_id, valid

TESTDATA = pathlib.Path(__file__).resolve().parents[2] / "testdata"
REQUEST_ID = "4bf92f3577b34da6a3ce929d0e0e4736"
TRACE_ID = 0x0AF7651916CD43DD8448EB211C80319C

propagator = XRequestIdPropagator()


def shared_cases():
    cases = json.loads((TESTDATA / "request-id.json").read_text(encoding="utf-8"))["cases"]
    return [pytest.param(c["header"], c["expected"], id=repr(c["header"])[:40]) for c in cases]


@pytest.mark.parametrize("header, expected", shared_cases())
def test_shared_cases(header, expected):
    assert valid(header) == expected


def test_a_received_id_leaves_under_the_same_header():
    context = propagator.extract({"x-request-id": REQUEST_ID})
    sent = {}

    propagator.inject(sent, context)

    assert current_request_id(context) == REQUEST_ID
    assert sent == {"x-request-id": REQUEST_ID}


def test_repeated_headers_count_as_one_joined_value():
    context = propagator.extract({"x-request-id": ["first", REQUEST_ID]})

    assert current_request_id(context) == REQUEST_ID


def test_without_an_id_the_extracted_trace_id_is_used():
    span = NonRecordingSpan(SpanContext(TRACE_ID, 0x00F067AA0BA902B7, is_remote=True, trace_flags=TraceFlags(1)))
    with_trace = trace.set_span_in_context(span, Context())

    context = propagator.extract({}, with_trace)

    assert current_request_id(context) == "0af7651916cd43dd8448eb211c80319c"


def test_with_nothing_a_new_id_is_generated():
    context = propagator.extract({"x-request-id": "bad id\r\n"})

    request_id = current_request_id(context)
    assert request_id is not None and len(request_id) == 32
    assert int(request_id, 16) != 0


def test_new_ids_are_32_lower_case_hex():
    for _ in range(100):
        value = new_request_id()
        assert len(value) == 32 and value == value.lower() and int(value, 16) != 0


def test_other_baggage_is_kept():
    with_baggage = baggage.set_baggage("tenant", "acme", Context())

    context = propagator.extract({"x-request-id": REQUEST_ID}, with_baggage)

    assert baggage.get_baggage("tenant", context) == "acme"


def test_nothing_to_send_without_a_request_id():
    sent = {}

    propagator.inject(sent, Context())

    assert sent == {}


def test_never_raises():
    class Failing:
        def get(self, carrier, key):
            raise RuntimeError

        def keys(self, carrier):
            raise RuntimeError

        def set(self, carrier, key, value):
            raise RuntimeError

    context = Context()
    assert propagator.extract({}, context, Failing()) is context
    propagator.inject({}, propagator.extract({"x-request-id": REQUEST_ID}), Failing())


def test_fields():
    assert propagator.fields == {"x-request-id"}
