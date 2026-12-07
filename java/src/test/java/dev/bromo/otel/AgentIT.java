/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import io.opentelemetry.context.propagation.TextMapPropagator;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Runs in a JVM with the OpenTelemetry Java agent and the packaged extension attached, as a service does (see the
 * failsafe configuration in pom.xml): {@code otel.propagators=tracecontext,xrequestid} and
 * {@code bromo.otel.propagation.excluded-hosts=127.0.0.1}. The OpenTelemetry API calls here go to the agent.
 *
 * <p>Calls go to a local server that records the headers it receives, once as {@code localhost} (an internal host)
 * and once as {@code 127.0.0.1} (excluded). The JDK HTTP client is one of the clients the agent instruments.
 */
class AgentIT {

    private static final String REQUEST_ID = "req-it-1";

    private static final TextMapGetter<Map<String, String>> GETTER = new TextMapGetter<Map<String, String>>() {
        @Override
        public Iterable<String> keys(Map<String, String> carrier) {
            return carrier.keySet();
        }

        @Override
        public String get(Map<String, String> carrier, String key) {
            return carrier == null ? null : carrier.get(key);
        }
    };

    private static final AtomicReference<Map<String, String>> received = new AtomicReference<>();
    private static HttpServer server;

    @BeforeAll
    static void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            Map<String, String> headers = new HashMap<>();
            exchange.getRequestHeaders()
                    .forEach((name, values) -> headers.put(name.toLowerCase(Locale.ROOT), String.join(",", values)));
            received.set(headers);
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    @Test
    void theAgentLoadedThePropagatorByName() {
        assertThat(propagator().fields()).contains("traceparent", "x-request-id");
    }

    @Test
    void aReceivedRequestIdIsKept() {
        Context context = propagator().extract(Context.root(), Map.of("x-request-id", REQUEST_ID), GETTER);

        assertThat(Baggage.fromContext(context).getEntryValue("request_id")).isEqualTo(REQUEST_ID);
    }

    @Test
    void withoutARequestIdTheTraceIdIsUsed() {
        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        Map<String, String> inbound = Map.of("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01");

        Context context = propagator().extract(Context.root(), inbound, GETTER);

        assertThat(Baggage.fromContext(context).getEntryValue("request_id")).isEqualTo(traceId);
    }

    @Test
    void anInternalHostGetsTraceHeaders() throws Exception {
        String traceId = callWithinARequest("localhost");

        assertThat(received.get()).containsEntry("x-request-id", REQUEST_ID);
        assertThat(received.get().get("traceparent")).contains(traceId);
    }

    @Test
    void anExcludedHostGetsNone() throws Exception {
        callWithinARequest("127.0.0.1");

        assertThat(received.get()).doesNotContainKeys("traceparent", "tracestate", "x-request-id");
    }

    /** Calls {@code host} as a service does while it handles a request; returns that request's trace id. */
    private static String callWithinARequest(String host) throws Exception {
        received.set(null);
        Span span = GlobalOpenTelemetry.getTracer("it").spanBuilder("request").startSpan();
        Context request = Context.current()
                .with(span)
                .with(Baggage.builder().put("request_id", REQUEST_ID).build());
        try (Scope ignored = request.makeCurrent()) {
            HttpResponse<Void> response = HttpClient.newHttpClient()
                    .send(
                            HttpRequest.newBuilder(
                                            URI.create("http://" + host + ":" + server.getAddress().getPort() + "/"))
                                    .build(),
                            HttpResponse.BodyHandlers.discarding());
            assertThat(response.statusCode()).isEqualTo(204);
        } finally {
            span.end();
        }
        assertThat(received.get()).as("headers received from %s", host).isNotNull();
        return span.getSpanContext().getTraceId();
    }

    private static TextMapPropagator propagator() {
        return GlobalOpenTelemetry.getPropagators().getTextMapPropagator();
    }
}
