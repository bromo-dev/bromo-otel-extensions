/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import dev.bromo.otel.Constants.Instrumentation;
import dev.bromo.otel.Constants.Metrics;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.sdk.common.InstrumentationScopeInfo;
import io.opentelemetry.sdk.metrics.data.AggregationTemporality;
import io.opentelemetry.sdk.metrics.data.DoublePointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableDoublePointData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableGaugeData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableMetricData;
import io.opentelemetry.sdk.metrics.internal.data.ImmutableSumData;
import io.opentelemetry.sdk.resources.Resource;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Keep classic Prometheus series names and buckets rather than synthesizing different histogram boundaries. */
final class PrometheusSnapshot {
    private static final InstrumentationScopeInfo SCOPE = InstrumentationScopeInfo.create(Metrics.SCOPE);
    private static final MethodHandle ADD;
    static {
        try {
            ADD = MethodHandles.lookup().findVirtual(PrometheusSnapshot.class, Instrumentation.ADD, MethodType.methodType(
                    void.class, String.class, String.class, String.class, List.class, List.class, double.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private final Map<String, Series> series = new LinkedHashMap<>();
    private final long now = TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis());
    private int count;

    MethodHandle sink() { return ADD.bindTo(this); }
    boolean isEmpty() { return series.isEmpty(); }

    private void add(String name, String type, String help, List<String> keys, List<String> values, double value) {
        if (++count > Metrics.MAX_SAMPLES) throw new IllegalStateException("Prometheus sample limit exceeded");
        AttributesBuilder labels = Attributes.builder();
        for (int i = 0; i < keys.size(); i++) labels.put(keys.get(i), values.get(i));
        Series metric = series.computeIfAbsent(name, n -> new Series(n, type, help));
        metric.points.add(ImmutableDoublePointData.create(0, now, labels.build(), value));
    }

    List<MetricData> metrics(Resource resource) {
        List<MetricData> result = new ArrayList<>(series.size());
        series.forEach((name, metric) -> result.add(metric.counter
                ? ImmutableMetricData.createDoubleSum(resource, SCOPE, name, metric.help, "",
                    ImmutableSumData.create(true, AggregationTemporality.CUMULATIVE, metric.points))
                : ImmutableMetricData.createDoubleGauge(resource, SCOPE, name, metric.help, "",
                    ImmutableGaugeData.create(metric.points))));
        return result;
    }

    private static final class Series {
        final boolean counter;
        final String help;
        final List<DoublePointData> points = new ArrayList<>();

        Series(String name, String type, String help) {
            this.help = help == null ? "" : help;
            this.counter = (Metrics.COUNTER.equals(type) && !name.endsWith(Metrics.CREATED_SUFFIX))
                    || (Metrics.HISTOGRAM.equals(type) && name.endsWith(Metrics.BUCKET_SUFFIX))
                    || ((Metrics.HISTOGRAM.equals(type) || Metrics.SUMMARY.equals(type))
                            && name.endsWith(Metrics.COUNT_SUFFIX));
        }
    }
}
