/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.requestid;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.bromo.otel.TestData;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.context.propagation.TextMapSetter;
import java.util.HashMap;
import java.util.Map;
import java.util.ServiceLoader;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.Test;

class XRequestIdPropagatorTest {

    private static final String REQUEST_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };
    private static final TextMapSetter<Map<String, String>> SETTER = Map::put;

    private final XRequestIdPropagator propagator = new XRequestIdPropagator();

    @Test
    void aReceivedIdLeavesUnderTheSameHeader() {
        Context context = propagator.extract(Context.root(), Map.of("x-request-id", REQUEST_ID), GETTER);
        Map<String, String> sent = new HashMap<>();

        propagator.inject(context, sent, SETTER);

        assertThat(Baggage.fromContext(context).getEntryValue("request_id")).isEqualTo(REQUEST_ID);
        assertThat(sent).containsExactly(Map.entry("x-request-id", REQUEST_ID));
    }

    @Test
    void withoutAnIdTheExtractedTraceIdIsUsed() {
        Context withTrace = Context.root()
                .with(Span.wrap(SpanContext.createFromRemoteParent(
                        TRACE_ID, "00f067aa0ba902b7", TraceFlags.getSampled(), TraceState.getDefault())));

        Context context = propagator.extract(withTrace, Map.of(), GETTER);

        assertThat(Baggage.fromContext(context).getEntryValue("request_id")).isEqualTo(TRACE_ID);
    }

    @Test
    void withNothingANewIdIsGenerated() {
        Context context = propagator.extract(Context.root(), Map.of("x-request-id", "bad id\r\n"), GETTER);

        assertThat(Baggage.fromContext(context).getEntryValue("request_id")).matches("[0-9a-f]{32}");
    }

    @Test
    void sharedCases() {
        SoftAssertions softly = new SoftAssertions();
        for (JsonNode c : TestData.read("request-id.json").get("cases")) {
            String header = c.get("header").asText();
            softly.assertThat(XRequestIdPropagator.valid(header))
                    .as("x-request-id: %s", header)
                    .isEqualTo(TestData.text(c.get("expected")));
        }
        softly.assertAll();
    }

    @Test
    void ofJoinedRepeatedValuesTheLastValidOneCounts() {
        assertThat(XRequestIdPropagator.valid("first, " + REQUEST_ID)).isEqualTo(REQUEST_ID);
        assertThat(XRequestIdPropagator.valid(REQUEST_ID + ", bad id")).isNull();
    }

    @Test
    void otherBaggageIsKept() {
        Context withBaggage = Baggage.builder().put("tenant", "acme").build().storeInContext(Context.root());

        Context context = propagator.extract(withBaggage, Map.of("x-request-id", REQUEST_ID), GETTER);

        assertThat(Baggage.fromContext(context).getEntryValue("tenant")).isEqualTo("acme");
    }

    @Test
    void nothingToSendWithoutARequestId() {
        Map<String, String> sent = new HashMap<>();

        propagator.inject(Context.root(), sent, SETTER);

        assertThat(sent).isEmpty();
    }

    @Test
    void neverThrows() {
        TextMapGetter<Map<String, String>> failing = new TextMapGetter<>() {
            @Override
            public Iterable<String> keys(Map<String, String> carrier) {
                throw new IllegalStateException();
            }

            @Override
            public String get(Map<String, String> carrier, String key) {
                throw new IllegalStateException();
            }
        };
        TextMapSetter<Map<String, String>> failingSetter = (carrier, key, value) -> {
            throw new IllegalStateException();
        };
        Context withId = propagator.extract(Context.root(), Map.of("x-request-id", REQUEST_ID), GETTER);

        assertThat(propagator.extract(Context.root(), Map.of(), failing)).isSameAs(Context.root());
        propagator.inject(withId, new HashMap<>(), failingSetter);
    }

    @Test
    void theAgentFindsItByName() {
        assertThat(
                        ServiceLoader.load(io.opentelemetry.sdk.autoconfigure.spi.ConfigurablePropagatorProvider.class)
                                .stream()
                                .map(ServiceLoader.Provider::get)
                                .filter(provider -> provider.getName().equals("xrequestid"))
                                .map(provider -> provider.getPropagator(null))
                                .findFirst())
                .get()
                .isInstanceOf(TextMapPropagator.class);
    }
}
