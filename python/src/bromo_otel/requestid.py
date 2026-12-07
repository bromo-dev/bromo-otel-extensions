# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

"""The x-request-id propagator, the same as the Java extension's ``XRequestIdPropagator``.

Carries the request id under its own header, ``x-request-id``, wherever the instrumentation propagates context:

* Inbound: a valid ``x-request-id`` is kept as received. Without one, the request id is the trace id just
  extracted, so whatever did arrive still correlates; failing that, a new 32 hex id.
* In process: held as the baggage entry ``request_id``, which the context carries across ``await`` and, with the
  threading instrumentation, across threads. Do not enable the ``baggage`` propagator as well: it would send every
  entry, this one included, in a ``baggage`` header.
* Outbound: written as ``x-request-id``.

Never raises: the composite propagator calls the configured propagators in turn, and a failure here must not cost the
others, ``traceparent`` included. List it after ``tracecontext`` in ``OTEL_PROPAGATORS``.
"""

import re
import secrets
import typing

from opentelemetry import baggage, trace
from opentelemetry.context import Context
from opentelemetry.propagators.textmap import (
    CarrierT,
    Getter,
    Setter,
    TextMapPropagator,
    default_getter,
    default_setter,
)

HEADER = "x-request-id"
"""The header, identical on every channel; lower case, as gRPC metadata and message properties need."""

BAGGAGE_KEY = "request_id"
"""The baggage entry holding the request id in process."""

_VALID = re.compile(r"[A-Za-z0-9._-]{1,128}")


def valid(value: typing.Optional[str]) -> typing.Optional[str]:
    """The received value when it is a valid request id.

    A proxy may join repeated headers with commas: the last non-blank part counts. The rule all implementations
    share: ../testdata/request-id.json.
    """
    if not value:
        return None
    for part in reversed(value.split(",")):
        part = part.strip()
        if part:
            return part if _VALID.fullmatch(part) else None
    return None


def new_request_id() -> str:
    """A new random id in the trace id format: 32 lower-case hex characters, never all zeros."""
    while True:
        value = secrets.token_hex(16)
        if value.strip("0"):
            return value


def current_request_id(context: typing.Optional[Context] = None) -> typing.Optional[str]:
    """The request id held in the context (the current one by default), or None outside a request."""
    value = baggage.get_baggage(BAGGAGE_KEY, context)
    return value if isinstance(value, str) else None


class XRequestIdPropagator(TextMapPropagator):
    """Selected by name: ``OTEL_PROPAGATORS=tracecontext,xrequestid``."""

    def extract(
        self,
        carrier: CarrierT,
        context: typing.Optional[Context] = None,
        getter: Getter[CarrierT] = default_getter,
    ) -> Context:
        if context is None:
            context = Context()
        try:
            values = getter.get(carrier, HEADER)
            # Repeated headers count as one joined value, as a proxy would send them.
            request_id = valid(",".join(values) if values else None)
            if request_id is None:
                request_id = self._fallback(context)
            return baggage.set_baggage(BAGGAGE_KEY, request_id, context)
        except Exception:  # noqa: BLE001 - never let a failure here stop the other propagators
            return context

    def inject(
        self,
        carrier: CarrierT,
        context: typing.Optional[Context] = None,
        setter: Setter[CarrierT] = default_setter,
    ) -> None:
        try:
            request_id = current_request_id(context)
            if request_id:
                setter.set(carrier, HEADER, request_id)
        except Exception:  # noqa: BLE001 - never let a failure here stop the other propagators
            pass

    @property
    def fields(self) -> typing.Set[str]:
        return {HEADER}

    @staticmethod
    def _fallback(context: Context) -> str:
        """The trace id extracted before this propagator ran, else a new 32 hex id."""
        span_context = trace.get_current_span(context).get_span_context()
        if span_context.is_valid:
            return trace.format_trace_id(span_context.trace_id)
        return new_request_id()

    def __repr__(self) -> str:
        return "XRequestIdPropagator"
