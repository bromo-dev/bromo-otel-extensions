/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.junit.jupiter.api.Test;

class PrometheusFallbackTest {
    @Test void switchesOnEachExportAndRecoversAfterCollectorFailure() {
        var original = List.of(ImmutableMetricData.createDoubleGauge(Resource.getDefault(),
                InstrumentationScopeInfo.create("agent"), "original", "", "",
                ImmutableGaugeData.create(List.of(ImmutableDoublePointData.create(
                        0, 100, io.opentelemetry.api.common.Attributes.empty(), 1)))));
        var receiver = new Receiver();
        var exporter = new PrometheusCustomizer.SwitchingExporter(receiver);
        var registry = new CollectorRegistry() {
            boolean failing;
            @Override public Enumeration<Collector.MetricFamilySamples> metricFamilySamples() {
                if (failing) throw new IllegalStateException("test failure");
                return super.metricFamilySamples();
            }
        };
        try {
            PrometheusCustomizer.observe(getClass().getClassLoader(), RegistryBridge.class.getName());
            exporter.export(original);
            assertThat(receiver.last).isSameAs(original);
            RegistryBridge.attach(registry);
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
        } finally {
            RegistryBridge.attach(null);
            PrometheusCustomizer.observe(null, null);
        }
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
