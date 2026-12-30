/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import dev.bromo.otel.Constants.Metrics;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import io.prometheus.metrics.model.snapshots.ClassicHistogramBuckets;
import io.prometheus.metrics.model.snapshots.CounterSnapshot.CounterDataPointSnapshot;
import io.prometheus.metrics.model.snapshots.DataPointSnapshot;
import io.prometheus.metrics.model.snapshots.DistributionDataPointSnapshot;
import io.prometheus.metrics.model.snapshots.GaugeSnapshot.GaugeDataPointSnapshot;
import io.prometheus.metrics.model.snapshots.HistogramSnapshot;
import io.prometheus.metrics.model.snapshots.HistogramSnapshot.HistogramDataPointSnapshot;
import io.prometheus.metrics.model.snapshots.InfoSnapshot.InfoDataPointSnapshot;
import io.prometheus.metrics.model.snapshots.Labels;
import io.prometheus.metrics.model.snapshots.MetricSnapshot;
import io.prometheus.metrics.model.snapshots.Quantile;
import io.prometheus.metrics.model.snapshots.StateSetSnapshot.StateSetDataPointSnapshot;
import io.prometheus.metrics.model.snapshots.SummarySnapshot.SummaryDataPointSnapshot;
import io.prometheus.metrics.model.snapshots.UnknownSnapshot.UnknownDataPointSnapshot;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;

/** Convert the application's Prometheus 1.x snapshots to classic series. */
public final class SnapshotRegistryBridge {
    private final MethodHandle sink;
    private final List<String> keys = new ArrayList<>();
    private final List<String> values = new ArrayList<>();
    private final String name;
    private final String help;

    private SnapshotRegistryBridge(MethodHandle sink, MetricSnapshot metric) {
        this.sink = sink;
        name = metric.getMetadata().getPrometheusName();
        help = metric.getMetadata().getHelp();
    }

    public static void collect(Object registry, MethodHandle sink) throws Throwable {
        PrometheusRegistry current = (PrometheusRegistry) registry;
        for (MetricSnapshot metric : current.scrape()) {
            SnapshotRegistryBridge series = new SnapshotRegistryBridge(sink, metric);
            for (DataPointSnapshot point : metric.getDataPoints()) {
                series.write(metric, point);
            }
        }
    }

    private void write(MetricSnapshot metric, DataPointSnapshot point) throws Throwable {
        keys.clear();
        values.clear();
        Labels labels = point.getLabels();
        for (int i = 0; i < labels.size(); i++) {
            keys.add(labels.getPrometheusName(i));
            values.add(labels.getValue(i));
        }
        if (point instanceof CounterDataPointSnapshot) {
            emit(Metrics.TOTAL_SUFFIX, Metrics.COUNTER, ((CounterDataPointSnapshot) point).getValue());
        } else if (point instanceof GaugeDataPointSnapshot) {
            emit("", Metrics.GAUGE, ((GaugeDataPointSnapshot) point).getValue());
        } else if (point instanceof HistogramDataPointSnapshot) {
            histogram((HistogramDataPointSnapshot) point, ((HistogramSnapshot) metric).isGaugeHistogram());
        } else if (point instanceof SummaryDataPointSnapshot) {
            SummaryDataPointSnapshot summary = (SummaryDataPointSnapshot) point;
            for (Quantile q : summary.getQuantiles()) {
                labeled("", Metrics.SUMMARY, Metrics.QUANTILE, Double.toString(q.getQuantile()), q.getValue());
            }
            totals(summary, Metrics.SUMMARY, false);
        } else if (point instanceof InfoDataPointSnapshot) {
            emit(Metrics.INFO_SUFFIX, Metrics.GAUGE, 1);
        } else if (point instanceof StateSetDataPointSnapshot) {
            StateSetDataPointSnapshot states = (StateSetDataPointSnapshot) point;
            for (int i = 0; i < states.size(); i++) {
                labeled("", Metrics.GAUGE, name, states.getName(i), states.isTrue(i) ? 1 : 0);
            }
        } else if (point instanceof UnknownDataPointSnapshot) {
            emit("", Metrics.GAUGE, ((UnknownDataPointSnapshot) point).getValue());
        }
    }

    private void histogram(HistogramDataPointSnapshot point, boolean gauge) throws Throwable {
        String type = gauge ? Metrics.GAUGE : Metrics.HISTOGRAM;
        ClassicHistogramBuckets buckets = point.getClassicBuckets();
        // The Java client stores per-bucket counts. Classic le series are cumulative.
        long cumulative = 0;
        for (int i = 0; i < buckets.size(); i++) {
            cumulative += buckets.getCount(i);
            double upper = buckets.getUpperBound(i);
            String le = upper == Double.POSITIVE_INFINITY ? Metrics.INFINITY : Double.toString(upper);
            labeled(Metrics.BUCKET_SUFFIX, type, Metrics.UPPER_BOUND, le, cumulative);
        }
        if (buckets.isEmpty() && point.hasCount()) {
            labeled(Metrics.BUCKET_SUFFIX, type, Metrics.UPPER_BOUND, Metrics.INFINITY, point.getCount());
        }
        totals(point, type, gauge);
    }

    private void totals(DistributionDataPointSnapshot point, String type, boolean gauge) throws Throwable {
        if (point.hasCount()) emit(gauge ? Metrics.GAUGE_COUNT_SUFFIX : Metrics.COUNT_SUFFIX, type, point.getCount());
        if (point.hasSum()) emit(gauge ? Metrics.GAUGE_SUM_SUFFIX : Metrics.SUM_SUFFIX, type, point.getSum());
    }

    private void labeled(String suffix, String type, String key, String label, double value) throws Throwable {
        keys.add(key);
        values.add(label);
        emit(suffix, type, value);
        keys.remove(keys.size() - 1);
        values.remove(values.size() - 1);
    }

    private void emit(String suffix, String type, double value) throws Throwable {
        sink.invokeExact(name + suffix, type, help, keys, values, value);
    }
}
