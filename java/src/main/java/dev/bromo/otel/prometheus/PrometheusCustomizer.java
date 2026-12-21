/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizer;
import io.opentelemetry.sdk.autoconfigure.spi.AutoConfigurationCustomizerProvider;
import io.opentelemetry.sdk.common.CompletableResultCode;
import io.opentelemetry.sdk.common.export.MemoryMode;
import io.opentelemetry.sdk.metrics.Aggregation;
import io.opentelemetry.sdk.metrics.InstrumentType;
import io.opentelemetry.sdk.metrics.data.AggregationTemporality;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.metrics.export.MetricExporter;
import java.lang.ref.WeakReference;
import java.lang.reflect.InvocationTargetException;
import java.util.Collection;
import java.util.logging.Logger;

/** Switch the input to the configured exporter, keeping its resource, authentication and lifecycle. */
public final class PrometheusCustomizer implements AutoConfigurationCustomizerProvider {
    private static final Logger LOG = Logger.getLogger(PrometheusCustomizer.class.getName());
    private static volatile Source application = new Source(null, null);

    static void observe(ClassLoader loader, String bridge) {
        application = new Source(loader, bridge);
    }

    private static final class Source extends WeakReference<ClassLoader> {
        final String bridge;

        Source(ClassLoader loader, String bridge) {
            super(loader);
            this.bridge = bridge;
        }
    }

    @Override public void customize(AutoConfigurationCustomizer customizer) {
        customizer.addMetricExporterCustomizer((exporter, config) ->
                config.getBoolean("bromo.prometheus.enabled", false) ? new SwitchingExporter(exporter) : exporter);
    }

    static final class SwitchingExporter implements MetricExporter {
        private final MetricExporter delegate;
        private boolean active;
        private boolean warned;

        SwitchingExporter(MetricExporter delegate) {
            this.delegate = delegate;
        }

        @Override public CompletableResultCode export(Collection<MetricData> metrics) {
            Collection<MetricData> selected = metrics;
            Source source = application;
            ClassLoader loader = source.get();
            if (loader != null && !metrics.isEmpty()) {
                try {
                    Class<?> bridge = Class.forName(source.bridge, false, loader);
                    PrometheusSnapshot snapshot = new PrometheusSnapshot();
                    bridge.getMethod("collect", java.lang.invoke.MethodHandle.class).invoke(null, snapshot.sink());
                    if (!snapshot.isEmpty()) selected = snapshot.metrics(metrics.iterator().next().getResource());
                    warned = false;
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    Throwable cause = e instanceof InvocationTargetException ? e.getCause() : e;
                    if (cause instanceof VirtualMachineError) throw (VirtualMachineError) cause;
                    if (!warned) LOG.warning("Using original OTel metrics after Prometheus collection failed: "
                            + cause.getClass().getName());
                    warned = true;
                }
            }
            if (active != (selected != metrics)) {
                active = selected != metrics;
                LOG.info(active ? "Using Prometheus registry metrics" : "Resuming original OTel metrics");
            }
            return delegate.export(selected);
        }

        @Override public AggregationTemporality getAggregationTemporality(InstrumentType type) {
            return delegate.getAggregationTemporality(type);
        }
        @Override public Aggregation getDefaultAggregation(InstrumentType type) {
            return delegate.getDefaultAggregation(type);
        }
        @Override public MemoryMode getMemoryMode() { return delegate.getMemoryMode(); }
        @Override public CompletableResultCode flush() { return delegate.flush(); }
        @Override public CompletableResultCode shutdown() { return delegate.shutdown(); }
    }
}
