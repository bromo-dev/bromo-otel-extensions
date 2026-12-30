/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.requestid;

import dev.bromo.otel.Constants.RequestId;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.context.propagation.TextMapSetter;
import java.security.SecureRandom;
import java.util.Collection;
import java.util.Collections;
import java.util.regex.Pattern;

/**
 * Carries the request id under its own header, {@code x-request-id}, wherever the agent propagates context: HTTP, gRPC,
 * messaging and thread hand-offs.
 *
 * <ul>
 *   <li><b>Inbound</b>: a valid {@code x-request-id} is kept as received. Without one, the request id is the trace id
 *       just extracted, so whatever did arrive still correlates; failing that, a new 32 hex id.
 *   <li><b>In process</b>: held as the baggage entry {@code request_id}, which the agent carries across threads and
 *       writes to the logging MDC as {@code baggage.request_id} when
 *       {@code otel.instrumentation.logback-mdc.add-baggage} is on. Do not enable the {@code baggage} propagator as
 *       well: it would send every entry, this one included, in a {@code baggage} header.
 *   <li><b>Outbound</b>: written as {@code x-request-id}.
 * </ul>
 *
 * <p>Never throws: the agent calls the configured propagators in turn, and a failure here must not cost the others,
 * {@code traceparent} included. List it after {@code tracecontext} in {@code otel.propagators}.
 */
public final class XRequestIdPropagator implements TextMapPropagator {

    /** What a received request id may be: safe in a header, a log line and a message property. */
    private static final Pattern VALID = Pattern.compile(RequestId.VALID_PATTERN);

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] HEX = RequestId.HEX_DIGITS.toCharArray();

    @Override
    public Collection<String> fields() {
        return Collections.singletonList(RequestId.HEADER);
    }

    @Override
    public <C> void inject(Context context, C carrier, TextMapSetter<C> setter) {
        if (context == null || setter == null) {
            return;
        }
        try {
            String requestId = Baggage.fromContext(context).getEntryValue(RequestId.BAGGAGE_KEY);
            if (requestId != null) {
                setter.set(carrier, RequestId.HEADER, requestId);
            }
        } catch (RuntimeException e) {
            // Never let a failure here stop the other propagators.
        }
    }

    @Override
    public <C> Context extract(Context context, C carrier, TextMapGetter<C> getter) {
        if (context == null) {
            return Context.root();
        }
        if (getter == null) {
            return context;
        }
        try {
            String requestId = valid(getter.get(carrier, RequestId.HEADER));
            if (requestId == null) {
                requestId = fallback(context);
            }
            return Baggage.fromContext(context).toBuilder()
                    .put(RequestId.BAGGAGE_KEY, requestId)
                    .build()
                    .storeInContext(context);
        } catch (RuntimeException e) {
            return context;
        }
    }

    /**
     * The received value when it is a valid request id. A proxy may join repeated headers with commas: the last
     * non-blank part counts. The rule all implementations share: ../testdata/request-id.json.
     */
    static String valid(String value) {
        if (value == null) {
            return null;
        }
        String[] parts = value.split(",");
        for (int i = parts.length - 1; i >= 0; i--) {
            String part = parts[i].trim();
            if (!part.isEmpty()) {
                return VALID.matcher(part).matches() ? part : null;
            }
        }
        return null;
    }

    /** The trace id extracted before this propagator ran, else a new 32 hex id. */
    private static String fallback(Context context) {
        SpanContext span = Span.fromContext(context).getSpanContext();
        return span.isValid() ? span.getTraceId() : newRequestId();
    }

    static String newRequestId() {
        byte[] bytes = new byte[RequestId.BYTE_COUNT];
        do {
            RANDOM.nextBytes(bytes);
        } while (allZero(bytes));
        char[] chars = new char[bytes.length * RequestId.HEX_DIGITS_PER_BYTE];
        for (int i = 0; i < bytes.length; i++) {
            chars[i * RequestId.HEX_DIGITS_PER_BYTE] = HEX[(bytes[i] >> RequestId.NIBBLE_BITS) & RequestId.NIBBLE_MASK];
            chars[i * RequestId.HEX_DIGITS_PER_BYTE + 1] = HEX[bytes[i] & RequestId.NIBBLE_MASK];
        }
        return new String(chars);
    }

    private static boolean allZero(byte[] bytes) {
        for (byte b : bytes) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    @Override
    public String toString() {
        return "XRequestIdPropagator";
    }
}
