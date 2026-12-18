/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.baggage.Baggage;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapGetter;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.URI;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The extension on a Java 8 runtime, as a service there runs it: java8-smoke.sh compiles this for Java 8 and starts it
 * with the agent and the packaged extension attached, {@code otel.propagators=tracecontext,xrequestid} and
 * {@code bromo.otel.propagation.excluded-hosts=127.0.0.1}. Calls a local server once as {@code localhost} and once as
 * {@code 127.0.0.1} through HttpURLConnection, then checks what the server received. Exits 1 on any difference.
 */
public final class Java8Smoke {

    private static final Map<String, Map<String, String>> received = new ConcurrentHashMap<>();

    public static void main(String[] args) {
        // Exit on every path: HttpServer.stop leaves its dispatcher thread running on some Java 8 builds.
        try {
            run();
            System.exit(0);
        } catch (Throwable e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void run() throws Exception {
        check("Java 8 runtime", "1.8".equals(System.getProperty("java.specification.version")));
        HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/", exchange -> {
            Map<String, String> headers = new HashMap<>();
            exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(), values.get(0)));
            received.put(exchange.getRequestURI().getPath(), headers);
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
        });
        server.start();
        int port = server.getAddress().getPort();

        Context inbound = GlobalOpenTelemetry.getPropagators().getTextMapPropagator().extract(
                Context.root(), Collections.singletonMap("x-request-id", "req-java8"), new TextMapGetter<Map<String, String>>() {
                    @Override
                    public String get(Map<String, String> carrier, String key) {
                        return carrier == null ? null : carrier.get(key);
                    }
                });
        Span span = GlobalOpenTelemetry.getTracer("smoke").spanBuilder("request").setParent(inbound).startSpan();
        try (Scope ignored = inbound.with(span).makeCurrent()) {
            call("http://localhost:" + port + "/internal");
            call("http://127.0.0.1:" + port + "/partner");
        } finally {
            span.end();
            server.stop(0);
        }

        Map<String, String> internal = received.get("/internal");
        Map<String, String> partner = received.get("/partner");
        String requestId = Baggage.fromContext(inbound).getEntryValue("request_id");
        check("the agent loaded the propagator by name", "req-java8".equals(requestId));
        check("an internal host gets x-request-id", internal != null && "req-java8".equals(internal.get("x-request-id")));
        check("an internal host gets traceparent", internal != null && internal.containsKey("traceparent"));
        check("an excluded host gets no trace headers", partner != null
                && !partner.containsKey("traceparent") && !partner.containsKey("x-request-id"));
        System.out.println("java8-smoke: passed on Java " + System.getProperty("java.version"));
    }

    private static void call(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create(url).toURL().openConnection();
        connection.getResponseCode();
        connection.disconnect();
    }

    private static void check(String what, boolean ok) {
        if (!ok) {
            System.err.println("java8-smoke: FAILED: " + what + "; received " + received);
            System.exit(1);
        }
    }
}
