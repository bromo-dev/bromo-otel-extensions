/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import java.lang.invoke.MethodHandle;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** Injected into the application loader. Avoid linking either optional client during bean creation. */
public final class SpringRegistryBridge {
    static final String LEGACY = "io.prometheus.client.CollectorRegistry";
    static final String MODERN = "io.prometheus.metrics.model.registry.PrometheusRegistry";
    private static final List<SpringRegistryBridge> candidates = new ArrayList<>();

    private final WeakReference<Object> owner;
    private final String name;
    private final WeakReference<Object> registry;
    private final boolean fromMeter;

    private SpringRegistryBridge(Object owner, String name, Object registry, boolean fromMeter) {
        this.owner = new WeakReference<>(owner);
        this.name = name;
        this.registry = new WeakReference<>(registry);
        this.fromMeter = fromMeter;
    }

    public static void register(Object owner, String name, Object bean) throws ReflectiveOperationException {
        for (Class<?> type = bean.getClass(); type != null; type = type.getSuperclass()) {
            String className = type.getName();
            boolean meter = className.equals("io.micrometer.prometheus.PrometheusMeterRegistry")
                    || className.equals("io.micrometer.prometheusmetrics.PrometheusMeterRegistry");
            if (!meter && !className.equals(LEGACY) && !className.equals(MODERN)) continue;
            Object registry = meter ? type.getMethod("getPrometheusRegistry").invoke(bean) : bean;
            synchronized (candidates) {
                remove(owner, name);
                if (registry != null) candidates.add(new SpringRegistryBridge(owner, name, registry, meter));
            }
            return;
        }
    }

    public static void remove(Object owner, String name) {
        synchronized (candidates) {
            Iterator<SpringRegistryBridge> it = candidates.iterator();
            while (it.hasNext()) {
                SpringRegistryBridge entry = it.next();
                Object factory = entry.owner.get();
                if (factory == null || (factory == owner && (name == null || name.equals(entry.name)))) it.remove();
            }
        }
    }

    // Boot can publish the same native registry through two beans. Never merge unrelated registries.
    private static Object select() {
        synchronized (candidates) {
            for (boolean meter : new boolean[]{true, false}) {
                Object selected = null;
                for (SpringRegistryBridge entry : candidates) {
                    if (entry.fromMeter != meter || entry.owner.get() == null) continue;
                    Object registry = entry.registry.get();
                    if (registry == null) continue;
                    if (selected != null && selected != registry) return null;
                    selected = registry;
                }
                if (selected != null) return selected;
            }
            return null;
        }
    }

    public static void collect(MethodHandle sink) throws Throwable {
        Object registry = select();
        if (registry == null) return;
        for (Class<?> type = registry.getClass(); type != null; type = type.getSuperclass()) {
            if (type.getName().equals(LEGACY)) {
                RegistryBridge.collect(registry, sink);
                return;
            }
            if (type.getName().equals(MODERN)) {
                SnapshotRegistryBridge.collect(registry, sink);
                return;
            }
        }
    }
}
