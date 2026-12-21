/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import io.prometheus.client.Collector.MetricFamilySamples;
import io.prometheus.client.CollectorRegistry;
import java.lang.invoke.MethodHandle;
import java.lang.ref.WeakReference;
import java.util.Enumeration;

/** Injected into the application. Only JDK types cross the agent/application class loader boundary. */
public final class RegistryBridge {
    private static volatile WeakReference<CollectorRegistry> registry = new WeakReference<>(null);

    private RegistryBridge() {}

    public static void attach(Object value) {
        registry = new WeakReference<>((CollectorRegistry) value);
    }

    public static void collect(MethodHandle accept) throws Throwable {
        CollectorRegistry current = registry.get();
        if (current == null) return;
        Enumeration<MetricFamilySamples> families = current.metricFamilySamples();
        while (families.hasMoreElements()) {
            MetricFamilySamples family = families.nextElement();
            for (MetricFamilySamples.Sample sample : family.samples) {
                accept.invokeExact(sample.name, family.type.name(), family.help,
                        sample.labelNames, sample.labelValues, sample.value);
            }
        }
    }
}
