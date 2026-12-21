/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import io.prometheus.metrics.model.registry.Collector;
import io.prometheus.metrics.model.registry.PrometheusRegistry;
import io.prometheus.metrics.model.snapshots.ClassicHistogramBuckets;
import io.prometheus.metrics.model.snapshots.CounterSnapshot;
import io.prometheus.metrics.model.snapshots.GaugeSnapshot;
import io.prometheus.metrics.model.snapshots.HistogramSnapshot;
import io.prometheus.metrics.model.snapshots.Labels;
import io.prometheus.metrics.model.snapshots.Quantile;
import io.prometheus.metrics.model.snapshots.Quantiles;
import io.prometheus.metrics.model.snapshots.SummarySnapshot;
import org.springframework.boot.micrometer.metrics.autoconfigure.export.prometheus.PrometheusScrapeEndpoint;

/** Runs with Boot 4's actual endpoint, with no simpleclient or Boot 3 classes on the class path. */
final class Boot4Fixture {
    private static PrometheusScrapeEndpoint endpoint;

    static void install(String mode) {
        PrometheusRegistry registry = new PrometheusRegistry();
        if (mode.equals("boot4")) {
            registry.register((Collector) () -> CounterSnapshot.builder().name("orders")
                    .dataPoint(CounterSnapshot.CounterDataPointSnapshot.builder()
                            .labels(Labels.of("result", "ok")).value(7).build()).build());
            registry.register((Collector) () -> GaugeSnapshot.builder().name("queue.depth")
                    .dataPoint(GaugeSnapshot.GaugeDataPointSnapshot.builder().value(5).build()).build());
            registry.register((Collector) () -> HistogramSnapshot.builder().name("latency")
                    .dataPoint(HistogramSnapshot.HistogramDataPointSnapshot.builder()
                            .labels(Labels.of("path", "/pay")).sum(6.5)
                            .classicHistogramBuckets(ClassicHistogramBuckets.of(
                                    new double[]{1, 2, Double.POSITIVE_INFINITY}, new long[]{2, 3, 1}))
                            .build()).build());
            registry.register((Collector) () -> SummarySnapshot.builder().name("duration")
                    .dataPoint(SummarySnapshot.SummaryDataPointSnapshot.builder()
                            .count(8).sum(12).quantiles(Quantiles.of(new Quantile(0.9, 3.5))).build()).build());
        }
        endpoint = new PrometheusScrapeEndpoint(registry, null);
    }
}
