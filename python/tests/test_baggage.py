# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

from opentelemetry import baggage
from opentelemetry.context import Context

from bromo_otel.baggage import BromoBaggagePropagator


def test_request_id_is_kept_separate_from_w3c_baggage():
    propagator = BromoBaggagePropagator()
    incoming = baggage.set_baggage("request_id", "from-request-header", Context())
    extracted = propagator.extract({"baggage": "tenant=west,request_id=from-baggage"}, incoming)
    assert baggage.get_baggage("request_id", extracted) == "from-request-header"
    assert baggage.get_baggage("tenant", extracted) == "west"

    outgoing = {}
    propagator.inject(outgoing, extracted)
    assert outgoing == {"baggage": "tenant=west"}


def test_unscoped_incoming_baggage_cannot_supply_a_request_id():
    extracted = BromoBaggagePropagator().extract({"baggage": "tenant=west,request_id=from-baggage"})
    assert baggage.get_baggage("tenant", extracted) == "west"
    assert baggage.get_baggage("request_id", extracted) is None
