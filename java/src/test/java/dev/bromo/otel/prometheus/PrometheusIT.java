/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.proto.collector.metrics.v1.ExportMetricsServiceRequest;
import io.opentelemetry.proto.metrics.v1.Metric;
import io.prometheus.client.CollectorRegistry;
import io.prometheus.client.Counter;
import io.prometheus.client.Histogram;
import io.prometheus.client.exporter.common.TextFormat;
import java.io.File;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultSingletonBeanRegistry;

class PrometheusIT {
    @TempDir Path tmp;

    @Test void disabledKeepsAgentMetrics() throws Exception {
        assertThat(run(false, "present")).extracting(Metric::getName).contains("original").doesNotContain("orders_total");
    }

    @Test void enabledWithoutPrometheusKeepsAgentMetrics() throws Exception {
        assertThat(run(true, "absent")).extracting(Metric::getName).contains("original");
    }

    @Test void removedSingletonStopsContributingEvenIfStillReferenced() throws Exception {
        assertThat(run(true, "removed")).extracting(Metric::getName)
                .contains("original").doesNotContain("unrelated_total");
    }

    @Test void emptyRegistryKeepsAgentMetrics() throws Exception {
        assertThat(run(true, "empty")).extracting(Metric::getName).contains("original");
    }

    @Test void enabledExportsTheMeterRegistryWithoutAnEndpoint() throws Exception {
        var metrics = run(true, "present");
        assertThat(metrics).extracting(Metric::getName).contains("orders_total", "latency_bucket", "latency_count")
                .allMatch(name -> name.startsWith("orders_") || name.startsWith("latency_"));
        Metric orders = metrics.stream().filter(m -> m.getName().equals("orders_total")).findFirst().orElseThrow();
        assertThat(orders.getSum().getIsMonotonic()).isTrue();
        var point = orders.getSum().getDataPoints(0);
        assertThat(point.getAsDouble()).isEqualTo(7);
        assertThat(point.getAttributes(0).getValue().getStringValue()).isEqualTo("ok");
    }

    @Test void boot3ModernClientExportsWithoutAnEndpoint() throws Exception {
        assertThat(run(true, "boot3-modern")).extracting(Metric::getName)
                .contains("orders_total", "latency_bucket").doesNotContain("original");
    }

    @Test void unmanagedRegistryKeepsAgentMetrics() throws Exception {
        assertThat(run(true, "unmanaged")).extracting(Metric::getName)
                .contains("original").doesNotContain("unrelated_total");
    }

    @Test void boot4ConvertsModernSnapshotsWithoutSimpleclient() throws Exception {
        var metrics = run(true, "boot4");
        assertThat(metrics).extracting(Metric::getName).containsExactlyInAnyOrder(
                "orders_total", "queue_depth", "latency_bucket", "latency_count", "latency_sum",
                "duration", "duration_count", "duration_sum");
        var byName = metrics.stream().collect(java.util.stream.Collectors.toMap(Metric::getName, m -> m));
        var counter = byName.get("orders_total").getSum().getDataPoints(0);
        assertThat(counter.getAsDouble()).isEqualTo(7);
        assertThat(counter.getAttributes(0).getValue().getStringValue()).isEqualTo("ok");
        assertThat(byName.get("queue_depth").getGauge().getDataPoints(0).getAsDouble()).isEqualTo(5);
        var buckets = byName.get("latency_bucket").getSum().getDataPointsList();
        assertThat(buckets).extracting(p -> p.getAsDouble()).containsExactly(2.0, 5.0, 6.0);
        assertThat(buckets.get(2).getAttributesList()).anyMatch(a ->
                a.getKey().equals("le") && a.getValue().getStringValue().equals("+Inf"));
        assertThat(buckets.get(2).getAttributesList()).anyMatch(a ->
                a.getKey().equals("path") && a.getValue().getStringValue().equals("/pay"));
        assertThat(byName.get("latency_count").getSum().getDataPoints(0).getAsDouble()).isEqualTo(6);
        assertThat(byName.get("latency_sum").getGauge().getDataPoints(0).getAsDouble()).isEqualTo(6.5);
        var quantile = byName.get("duration").getGauge().getDataPoints(0);
        assertThat(quantile.getAsDouble()).isEqualTo(3.5);
        assertThat(quantile.getAttributes(0).getKey()).isEqualTo("quantile");
        assertThat(quantile.getAttributes(0).getValue().getStringValue()).isEqualTo("0.9");
    }

    @Test void boot4EmptyRegistryKeepsAgentMetrics() throws Exception {
        assertThat(run(true, "boot4-empty")).extracting(Metric::getName).contains("original");
    }

    @Test void boot4DisabledKeepsAgentMetrics() throws Exception {
        assertThat(run(false, "boot4")).extracting(Metric::getName).contains("original").doesNotContain("orders_total");
    }

    private static String location(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    private List<Metric> run(boolean enabled, String mode) throws Exception {
        var received = new CopyOnWriteArrayList<ExportMetricsServiceRequest>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/metrics", exchange -> {
            if ("fixture".equals(exchange.getRequestHeaders().getFirst("x-arms-project"))) {
                received.add(ExportMetricsServiceRequest.parseFrom(exchange.getRequestBody()));
            }
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        try {
            var cp = new ArrayList<>(List.of(location(Probe.class), "target/smoke-lib/*"));
            if (mode.startsWith("boot4")) {
                cp.add("target/spring7/*");
            } else {
                cp.add(location(DefaultSingletonBeanRegistry.class));
                cp.add(location(org.springframework.core.SpringVersion.class));
                cp.add(location(org.apache.commons.logging.Log.class));
            }
            if (mode.startsWith("boot4")) {
                cp.add(location(io.prometheus.metrics.model.registry.PrometheusRegistry.class));
                cp.add(location(io.prometheus.metrics.config.PrometheusProperties.class));
            } else if (mode.equals("boot3-modern")) {
                cp.add("target/boot3-modern/*");
            } else if (!mode.equals("absent")) {
                cp.add(location(CollectorRegistry.class));
                cp.add(location(TextFormat.class));
                cp.add(location(io.micrometer.prometheus.PrometheusMeterRegistry.class));
                cp.add(location(io.micrometer.core.instrument.MeterRegistry.class));
                cp.add(location(io.micrometer.common.KeyValue.class));
                cp.add(location(io.micrometer.observation.Observation.class));
            }
            var pb = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-javaagent:target/agent/opentelemetry-javaagent.jar", "-cp", String.join(File.pathSeparator, cp),
                    Probe.class.getName(), mode);
            var env = pb.environment();
            env.keySet().removeIf(key -> key.startsWith("OTEL_") || key.startsWith("BROMO_"));
            env.put("OTEL_JAVAAGENT_EXTENSIONS", System.getProperty("extension.jar"));
            env.put("OTEL_TRACES_EXPORTER", "none");
            env.put("OTEL_LOGS_EXPORTER", "none");
            env.put("OTEL_METRICS_EXPORTER", "otlp");
            env.put("OTEL_EXPORTER_OTLP_PROTOCOL", "http/protobuf");
            env.put("OTEL_EXPORTER_OTLP_HEADERS", "x-arms-project=fixture");
            env.put("OTEL_EXPORTER_OTLP_METRICS_ENDPOINT", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/metrics");
            env.put("OTEL_METRIC_EXPORT_INTERVAL", "500");
            env.put("OTEL_SERVICE_NAME", "fixture");
            env.put("BROMO_PROMETHEUS_ENABLED", String.valueOf(enabled));
            var log = tmp.resolve("agent.log");
            var process = pb.redirectErrorStream(true).redirectOutput(log.toFile()).start();
            try {
                assertThat(process.waitFor(40, TimeUnit.SECONDS)).isTrue();
                assertThat(process.exitValue()).as(Files.readString(log)).isZero();
            } finally {
                process.destroyForcibly();
            }
            assertThat(received).as(Files.readString(log)).isNotEmpty();
            var last = received.get(received.size() - 1).getResourceMetrics(0);
            assertThat(last.getResource().getAttributesList()).anyMatch(a ->
                    a.getKey().equals("service.name") && a.getValue().getStringValue().equals("fixture"));
            return last.getScopeMetricsList().stream().flatMap(s -> s.getMetricsList().stream()).toList();
        } finally {
            server.stop(0);
        }
    }

    public static class Probe {
        static final DefaultSingletonBeanRegistry beans = new DefaultSingletonBeanRegistry();

        public static void main(String[] args) throws Exception {
            if (args[0].startsWith("boot")) ModernFixture.install(beans, args[0]);
            else if (!args[0].equals("absent")) Fixture.install(args[0]);
            GlobalOpenTelemetry.getMeter("test").counterBuilder("original").build().add(1);
            Thread.sleep(1600);
        }
    }

    static class Fixture {
        static final CollectorRegistry unrelated = new CollectorRegistry();
        static void install(String mode) {
            Counter.build("unrelated", "Unrelated").register(unrelated).inc();
            if (mode.equals("unmanaged")) return;
            if (mode.equals("removed")) {
                Probe.beans.registerSingleton("gone", unrelated);
                Probe.beans.destroySingleton("gone");
                return;
            }
            var meters = new io.micrometer.prometheus.PrometheusMeterRegistry(
                    io.micrometer.prometheus.PrometheusConfig.DEFAULT);
            var registry = meters.getPrometheusRegistry();
            if (mode.equals("present")) {
                Counter.build("orders", "Orders").labelNames("result").register(registry).labels("ok").inc(7);
                Histogram.build("latency", "Latency").register(registry).observe(0.1);
            }
            Probe.beans.registerSingleton("meters", meters);
            Probe.beans.registerSingleton("other", unrelated);
        }
    }
}
