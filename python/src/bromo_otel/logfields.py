# Copyright The bromo-dev Authors
# SPDX-License-Identifier: Apache-2.0

"""Puts request_id, trace_id and span_id on every log record: the request id the xrequestid propagator holds, and the
current span's ids in the W3C format (32 and 16 lower-case hex characters).

Loaded as an OpenTelemetry instrumentor (entry point ``bromo_logfields``), so it runs with the other instrumentations,
whether the image's sitecustomize or ``opentelemetry-instrument`` starts them. A formatter shows them with
``%(request_id)s %(trace_id)s %(span_id)s``; a JSON formatter finds them as record attributes. Outside a request they
are empty strings, so a format string never fails.

It wraps the log record factory, and ``Logger.makeRecord`` for calls that pass one of the three names as ``extra``:
``logging`` raises ``KeyError`` for an extra already on the record, so they are set after it, and the caller's value wins.
It changes no handler, format or level. Disable it like any instrumentation:
``OTEL_PYTHON_DISABLED_INSTRUMENTATIONS=bromo_logfields``.
"""

import logging
import typing

from opentelemetry import trace
from opentelemetry.instrumentation.instrumentor import BaseInstrumentor

from bromo_otel import _report_version
from bromo_otel.requestid import current_request_id

FIELDS = ("request_id", "trace_id", "span_id")


class LogFieldsInstrumentor(BaseInstrumentor):
    _previous_factory: typing.Optional[typing.Callable[..., logging.LogRecord]] = None
    _previous_make_record: typing.Optional[typing.Callable[..., logging.LogRecord]] = None

    def instrumentation_dependencies(self) -> typing.Collection[str]:
        return []

    def _instrument(self, **kwargs: typing.Any) -> None:
        _report_version()
        previous = logging.getLogRecordFactory()
        LogFieldsInstrumentor._previous_factory = previous

        def record_factory(*args: typing.Any, **factory_kwargs: typing.Any) -> logging.LogRecord:
            record = previous(*args, **factory_kwargs)
            request_id, trace_id, span_id = "", "", ""
            try:
                request_id = current_request_id() or ""
                span_context = trace.get_current_span().get_span_context()
                if span_context.is_valid:
                    trace_id = trace.format_trace_id(span_context.trace_id)
                    span_id = trace.format_span_id(span_context.span_id)
            except Exception:  # noqa: BLE001 - a log call must never fail because of this
                pass
            record.request_id = request_id
            record.trace_id = trace_id
            record.span_id = span_id
            return record

        logging.setLogRecordFactory(record_factory)

        previous_make_record = logging.Logger.makeRecord
        LogFieldsInstrumentor._previous_make_record = previous_make_record

        def make_record(
            self, name, level, fn, lno, msg, args, exc_info, func=None, extra=None, sinfo=None
        ) -> logging.LogRecord:
            given = {key: extra[key] for key in FIELDS if key in extra} if extra else {}
            if given:
                extra = {key: extra[key] for key in extra if key not in given}
            record = previous_make_record(self, name, level, fn, lno, msg, args, exc_info, func, extra, sinfo)
            record.__dict__.update(given)
            return record

        logging.Logger.makeRecord = make_record  # type: ignore[method-assign]

    def _uninstrument(self, **kwargs: typing.Any) -> None:
        if LogFieldsInstrumentor._previous_factory is not None:
            logging.setLogRecordFactory(LogFieldsInstrumentor._previous_factory)
            LogFieldsInstrumentor._previous_factory = None
        if LogFieldsInstrumentor._previous_make_record is not None:
            logging.Logger.makeRecord = LogFieldsInstrumentor._previous_make_record  # type: ignore[method-assign]
            LogFieldsInstrumentor._previous_make_record = None
