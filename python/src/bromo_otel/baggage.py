# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

"""W3C baggage propagation that keeps the Bromo request ID separate."""

from opentelemetry import baggage
from opentelemetry.baggage.propagation import W3CBaggagePropagator
from opentelemetry.context import Context
from opentelemetry.propagators.textmap import default_getter, default_setter

from bromo_otel.requestid import BAGGAGE_KEY


class BromoBaggagePropagator(W3CBaggagePropagator):
    def inject(self, carrier, context=None, setter=default_setter):
        super().inject(carrier, baggage.remove_baggage(BAGGAGE_KEY, context), setter)

    def extract(self, carrier, context=None, getter=default_getter):
        if context is None:
            context = Context()
        request_id = baggage.get_baggage(BAGGAGE_KEY, context)
        extracted = super().extract(carrier, context, getter)
        if request_id is not None:
            return baggage.set_baggage(BAGGAGE_KEY, request_id, extracted)
        return baggage.remove_baggage(BAGGAGE_KEY, extracted)
