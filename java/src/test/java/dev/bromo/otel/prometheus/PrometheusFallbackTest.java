/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.prometheus.PrometheusConfig;
import io.micrometer.prometheus.PrometheusMeterRegistry;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.data.AggregationTemporality;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.export.MetricExporter;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableDoublePointData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableGaugeData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableMetricData;
import io.opentelemetry.sdk.resources.Resource;
import io.prometheus.client.Collector;
import io.prometheus.client.CollectorRegistry;
import io.prometheus.client.Gauge;
import java.util.Collection;
import java.util.Enumeration;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PrometheusFallbackTest {
    private final List<MetricData> original = List.of(ImmutableMetricData.createDoubleGauge(Resource.getDefault(),
                InstrumentationScopeInfo.create("agent"), "original", "", "",
                ImmutableGaugeData.create(List.of(ImmutableDoublePointData.create(
                        0, 100, io.opentelemetry.api.common.Attributes.empty(), 1)))));
    private final Receiver receiver = new Receiver();
    private final PrometheusCustomizer.SwitchingExporter exporter = new PrometheusCustomizer.SwitchingExporter(receiver);

    @BeforeEach void observe() {
        PrometheusCustomizer.observe(getClass().getClassLoader());
    }

    @AfterEach void reset() {
        SpringRegistryBridge.remove(this, null);
        PrometheusCustomizer.observe(null);
    }

    @Test void ignoresDuplicateReferencesAndFallsBackUntilSelectionIsUnambiguous() throws Exception {
        var first = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        var second = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        try {
            first.counter("first").increment();
            second.counter("second").increment();
            SpringRegistryBridge.register(this, "native", first.getPrometheusRegistry());
            SpringRegistryBridge.register(this, "alias", first.getPrometheusRegistry());
            exporter.export(original);
            assertThat(receiver.last).extracting(MetricData::getName).containsExactly("first_total");
            SpringRegistryBridge.register(this, "other", second.getPrometheusRegistry());
            exporter.export(original);
            assertThat(receiver.last).isSameAs(original);
            SpringRegistryBridge.register(this, "one", first);
            SpringRegistryBridge.register(this, "two", second);
            exporter.export(original);
            assertThat(receiver.last).isSameAs(original);
            SpringRegistryBridge.remove(this, "one");
            exporter.export(original);
            assertThat(receiver.last).extracting(MetricData::getName).containsExactly("second_total");
            SpringRegistryBridge.remove(this, null);
            exporter.export(original);
            assertThat(receiver.last).isSameAs(original);
        } finally {
            first.close();
            second.close();
        }
    }

    @Test void oversizedSnapshotFallsBackWithoutExportingPartialData() throws Exception {
        var registry = new CollectorRegistry();
        var gauge = Gauge.build("jobs", "Jobs").labelNames("id").register(registry);
        for (int i = 0; i <= 10000; i++) gauge.labels(Integer.toString(i)).set(i);
        SpringRegistryBridge.register(this, "jobs", registry);
        exporter.export(original);
        assertThat(receiver.last).isSameAs(original);
        gauge.clear();
        gauge.labels("ok").set(1);
        exporter.export(original);
        assertThat(receiver.last).extracting(MetricData::getName).containsExactly("jobs");
    }

    @Test void switchesOnEachExportAndRecoversAfterCollectorFailure() throws Exception {
        var registry = new CollectorRegistry() {
            boolean failing;
            @Override public Enumeration<Collector.MetricFamilySamples> metricFamilySamples() {
                if (failing) throw new IllegalStateException("test failure");
                return super.metricFamilySamples();
            }
        };
        exporter.export(original);
        assertThat(receiver.last).isSameAs(original);
        SpringRegistryBridge.register(this, "test", registry);
        Gauge.build("pending", "Pending").register(registry).set(12);
        exporter.export(original);
        assertThat(receiver.last).extracting(MetricData::getName).containsExactly("pending");
        registry.failing = true;
        exporter.export(original);
        assertThat(receiver.last).isSameAs(original);
        registry.failing = false;
        exporter.export(original);
        assertThat(receiver.last).extracting(MetricData::getName).containsExactly("pending");
        registry.clear();
        exporter.export(original);
        assertThat(receiver.last).isSameAs(original);
    }

    static final class Receiver implements MetricExporter {
        Collection<MetricData> last;
        @Override public CompletableResultCode export(Collection<MetricData> batch) {
            last = batch;
            return CompletableResultCode.ofSuccess();
        }
        @Override public AggregationTemporality getAggregationTemporality(InstrumentType type) {
            return AggregationTemporality.CUMULATIVE;
        }
        @Override public CompletableResultCode flush() { return CompletableResultCode.ofSuccess(); }
        @Override public CompletableResultCode shutdown() { return CompletableResultCode.ofSuccess(); }
    }
}
