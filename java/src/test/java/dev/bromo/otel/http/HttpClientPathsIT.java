/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.http;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.proto.collector.trace.v1.ExportTraceServiceRequest;
import io.opentelemetry.proto.trace.v1.Span;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HttpClientPathsIT {
    @TempDir Path tmp;

    @Test void enrichesTheExistingClientSpanByDefault() throws Exception {
        var span = run(null);
        assertThat(span.getName()).isEqualTo("GET /v1/items/{id}");
        var attributes = span.getAttributesList().stream().collect(Collectors.toMap(
                a -> a.getKey(), a -> a.getValue().getStringValue()));
        assertThat(attributes).containsEntry("url.template", "/v1/items/{id}")
                .containsEntry("endpoint", "/v1/items/{id}").doesNotContainKey("http.route");
        assertThat(attributes.get("url.full")).endsWith("/v1/items/123?filter=test");
    }

    @Test void explicitOptOutPreservesTheOriginalSpan() throws Exception {
        var span = run("false");
        assertThat(span.getName()).isEqualTo("GET");
        assertThat(span.getAttributesList()).extracting(a -> a.getKey()).doesNotContain("url.template", "endpoint");
    }

    private Span run(String enabled) throws Exception {
        var spans = new CopyOnWriteArrayList<Span>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/items/", e -> {
            e.sendResponseHeaders(204, -1);
            e.close();
        });
        server.createContext("/v1/traces", e -> {
            var request = ExportTraceServiceRequest.parseFrom(e.getRequestBody());
            request.getResourceSpansList().forEach(r -> r.getScopeSpansList().forEach(s -> spans.addAll(s.getSpansList())));
            e.sendResponseHeaders(200, -1);
            e.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort();
            var pb = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-javaagent:target/agent/opentelemetry-javaagent.jar", "-cp", "target/test-classes",
                    Probe.class.getName(), base);
            var env = pb.environment();
            env.keySet().removeIf(key -> key.startsWith("OTEL_") || key.startsWith("BROMO_"));
            env.put("OTEL_JAVAAGENT_EXTENSIONS", System.getProperty("extension.jar"));
            env.put("OTEL_EXPORTER_OTLP_ENDPOINT", base);
            env.put("OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf");
            env.put("OTEL_METRICS_EXPORTER", "none");
            env.put("OTEL_LOGS_EXPORTER", "none");
            if (enabled != null) env.put("BROMO_OTEL_HTTP_CLIENT_PATHS_ENABLED", enabled);
            var log = tmp.resolve("agent.log");
            var process = pb.redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                assertThat(process.waitFor(40, TimeUnit.SECONDS)).isTrue();
                assertThat(process.exitValue()).as(Files.readString(log)).isZero();
            } finally {
                process.destroyForcibly();
            }
            assertThat(spans).as(Files.readString(log)).hasSize(1);
            assertThat(spans.get(0).getKind()).isEqualTo(Span.SpanKind.SPAN_KIND_CLIENT);
            return spans.get(0);
        } finally {
            server.stop(0);
        }
    }

    public static class Probe {
        public static void main(String[] args) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(args[0] + "/v1/items/123?filter=test")).build();
            HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.discarding());
        }
    }
}
