/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.hostfilter;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import dev.bromo.otel.TestData;
import dev.bromo.otel.requestid.XRequestIdPropagator;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanContext;
import io.opentelemetry.api.trace.TraceFlags;
import io.opentelemetry.api.trace.TraceState;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.sdk.autoconfigure.spi.internal.DefaultConfigProperties;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class HostFilteringTest {

    private static final AttributeKey<String> SERVER_ADDRESS = AttributeKey.stringKey("server.address");

    private final TextMapPropagator propagator = new HostFilteringPropagator(
            TextMapPropagator.composite(W3CTraceContextPropagator.getInstance(), new XRequestIdPropagator()));

    @AfterEach
    void reset() {
        HostFiltering.use(HostPolicy.ALLOW_ALL);
    }

    @Test
    void sharedCases() {
        SoftAssertions softly = new SoftAssertions();
        for (JsonNode c : TestData.read("host-policy.json").get("cases")) {
            String name = c.get("name").asText();
            HostPolicy policy =
                    HostPolicy.of(TestData.strings(c.get("internal")), TestData.strings(c.get("excluded")));
            softly.assertThat(policy.internal())
                    .as("%s: internal", name)
                    .containsExactlyElementsOf(TestData.strings(c.get("normalized").get("internal")));
            softly.assertThat(policy.excluded())
                    .as("%s: excluded", name)
                    .containsExactlyElementsOf(TestData.strings(c.get("normalized").get("excluded")));
            for (JsonNode pair : c.get("hosts")) {
                String host = TestData.text(pair.get(0));
                softly.assertThat(policy.propagatesTo(host))
                        .as("%s: %s", name, host)
                        .isEqualTo(pair.get(1).asBoolean());
            }
        }
        softly.assertAll();
    }

    @Test
    void withoutListsEveryHostGetsTraceHeaders() {
        HostPolicy policy = HostPolicy.of(List.of(), List.of());

        assertThat(policy.allowsAll()).isTrue();
        assertThat(policy.propagatesTo("api.partner.example")).isTrue();
        assertThat(policy.propagatesTo(null)).isTrue();
    }

    @Test
    void excludedHostsGetNoneAndEveryOtherHostDoes() {
        HostPolicy policy = HostPolicy.of(List.of(), List.of("api.partner.example", "*.bank.example", "203.0.113.7"));

        assertThat(policy.propagatesTo("api.partner.example")).isFalse();
        assertThat(policy.propagatesTo("API.Partner.EXAMPLE.")).isFalse();
        assertThat(policy.propagatesTo("pay.bank.example")).isFalse();
        assertThat(policy.propagatesTo("a.b.bank.example")).isFalse();
        assertThat(policy.propagatesTo("203.0.113.7")).isFalse();
        assertThat(policy.propagatesTo("bank.example")).isTrue();
        assertThat(policy.propagatesTo("limit.orders.svc.cluster.local")).isTrue();
        assertThat(policy.propagatesTo(null)).isTrue();
    }

    @Test
    void internalHostsAreTheOnlyOnesThatGetThem() {
        HostPolicy policy = HostPolicy.of(List.of("*.svc.cluster.local", "localhost"), List.of());

        assertThat(policy.propagatesTo("limit.orders.svc.cluster.local")).isTrue();
        assertThat(policy.propagatesTo("localhost")).isTrue();
        assertThat(policy.propagatesTo("api.partner.example")).isFalse();
        assertThat(policy.propagatesTo("10.0.0.8")).isFalse();
        // Without a known host there is nothing to allow.
        assertThat(policy.propagatesTo(null)).isFalse();
        assertThat(policy.propagatesTo("")).isFalse();
    }

    @Test
    void anAsteriskMatchesEveryHost() {
        HostPolicy none = HostPolicy.of(List.of(), List.of("*"));
        HostPolicy every = HostPolicy.of(List.of("*"), List.of("api.partner.example"));

        assertThat(none.propagatesTo("limit.svc.cluster.local")).isFalse();
        assertThat(every.propagatesTo("limit.svc.cluster.local")).isTrue();
        assertThat(every.propagatesTo("api.partner.example")).isFalse();
    }

    @Test
    void withBothListsExcludedWins() {
        HostPolicy policy =
                HostPolicy.of(List.of("*.svc.cluster.local"), List.of("partner-proxy.ops.svc.cluster.local"));

        assertThat(policy.propagatesTo("limit.orders.svc.cluster.local")).isTrue();
        assertThat(policy.propagatesTo("partner-proxy.ops.svc.cluster.local")).isFalse();
        assertThat(policy.propagatesTo("api.partner.example")).isFalse();
    }

    @Test
    void patternsWrittenAsUrlsOrWithPortsAreReducedToTheirHost() {
        HostPolicy policy = HostPolicy.of(
                List.of(), List.of(" https://API.partner.example:8443/v1/pay ", "bank.example:443", "[2001:db8::1]:443", ""));

        assertThat(policy.excluded()).containsExactly("api.partner.example", "bank.example", "2001:db8::1");
        assertThat(policy.propagatesTo("2001:db8::1")).isFalse();
    }

    @Test
    void readsBothListsFromTheAgentConfiguration() {
        Map<String, String> properties = new HashMap<>();
        properties.put("bromo.otel.propagation.excluded-hosts", "api.partner.example, *.bank.example");
        properties.put("bromo.otel.propagation.internal-hosts", "*.svc.cluster.local");

        HostPolicy policy = HostFiltering.configure(DefaultConfigProperties.createFromMap(properties));

        assertThat(policy.excluded()).containsExactly("api.partner.example", "*.bank.example");
        assertThat(policy.internal()).containsExactly("*.svc.cluster.local");
        assertThat(HostFiltering.policy()).isSameAs(policy);
    }

    @Test
    void aMarkedCallCarriesNoTraceHeadersAtAll() {
        HostFiltering.use(HostPolicy.of(List.of(), List.of("api.partner.example")));
        Context request = requestContext();

        Map<String, String> partner = new HashMap<>();
        propagator.inject(
                HostFiltering.onClientStart(request, Attributes.of(SERVER_ADDRESS, "api.partner.example")),
                partner,
                Map::put);
        Map<String, String> internal = new HashMap<>();
        propagator.inject(
                HostFiltering.onClientStart(request, Attributes.of(SERVER_ADDRESS, "limit.svc.cluster.local")),
                internal,
                Map::put);

        assertThat(partner).isEmpty();
        assertThat(internal).containsKeys("traceparent", "x-request-id");
        assertThat(internal.get("x-request-id")).isEqualTo("req-1");
    }

    @Test
    void anInternalCallMadeWithinAPartnerCallStillCarriesTraceHeaders() {
        HostFiltering.use(HostPolicy.of(List.of(), List.of("api.partner.example")));
        Context partnerCall =
                HostFiltering.onClientStart(requestContext(), Attributes.of(SERVER_ADDRESS, "api.partner.example"));

        // e.g. a callback of the partner call that then calls an internal service
        Context internalCall =
                HostFiltering.onClientStart(partnerCall, Attributes.of(SERVER_ADDRESS, "limit.svc.cluster.local"));
        Map<String, String> internal = new HashMap<>();
        propagator.inject(internalCall, internal, Map::put);

        assertThat(HostFiltering.isSuppressed(partnerCall)).isTrue();
        assertThat(HostFiltering.isSuppressed(internalCall)).isFalse();
        assertThat(internal).containsKeys("traceparent", "x-request-id");
    }

    @Test
    void withoutListsNothingIsMarked() {
        Context request = requestContext();

        Context call = HostFiltering.onClientStart(request, Attributes.of(SERVER_ADDRESS, "api.partner.example"));

        assertThat(call).isSameAs(request);
        assertThat(HostFiltering.isSuppressed(call)).isFalse();
    }

    @Test
    void extractionIsUnchanged() {
        HostFiltering.use(HostPolicy.of(List.of(), List.of("api.partner.example")));
        Map<String, String> inbound = Map.of(
                "traceparent", "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01", "x-request-id", "req-9");

        Context extracted = propagator.extract(Context.root(), inbound, new MapGetter());

        assertThat(Span.fromContext(extracted).getSpanContext().getTraceId())
                .isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(Baggage.fromContext(extracted).getEntryValue("request_id")).isEqualTo("req-9");
    }

    private static Context requestContext() {
        SpanContext span = SpanContext.create(
                "4bf92f3577b34da6a3ce929d0e0e4736",
                "00f067aa0ba902b7",
                TraceFlags.getSampled(),
                TraceState.getDefault());
        return Context.root()
                .with(Span.wrap(span))
                .with(Baggage.builder().put("request_id", "req-1").build());
    }

    private static final class MapGetter
            implements io.opentelemetry.context.propagation.TextMapGetter<Map<String, String>> {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    }
}
