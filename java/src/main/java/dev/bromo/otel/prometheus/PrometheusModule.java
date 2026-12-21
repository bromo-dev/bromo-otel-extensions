/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import static net.bytebuddy.matcher.ElementMatchers.isConstructor;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.takesArgument;
import static net.bytebuddy.matcher.ElementMatchers.takesArguments;

import io.opentelemetry.javaagent.extension.instrumentation.InstrumentationModule;
import io.opentelemetry.javaagent.extension.instrumentation.TypeInstrumentation;
import io.opentelemetry.javaagent.extension.instrumentation.TypeTransformer;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import java.util.Collections;
import java.util.List;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;

/** Separate injection paths keep each application's class loader independent of the other client. */
public abstract class PrometheusModule extends InstrumentationModule {
    static final String LEGACY = "org.springframework.boot.actuate.metrics.export.prometheus.PrometheusScrapeEndpoint";
    static final String BOOT4 = "org.springframework.boot.micrometer.metrics.autoconfigure.export.prometheus.PrometheusScrapeEndpoint";
    private final String endpoint;
    private final String registry;
    private final String bridge;
    private final int arity;
    private final Class<?> advice;

    private PrometheusModule(String name, String endpoint, String registry, String bridge, int arity, Class<?> advice) {
        super(name);
        this.endpoint = endpoint;
        this.registry = registry;
        this.bridge = bridge;
        this.arity = arity;
        this.advice = advice;
    }

    public static final class Simpleclient extends PrometheusModule {
        public Simpleclient() {
            super("bromo-prometheus", LEGACY, "io.prometheus.client.CollectorRegistry",
                    "dev.bromo.otel.prometheus.RegistryBridge", 1, Capture.class);
        }

        public static final class Capture {
            @Advice.OnMethodExit(suppress = Throwable.class)
            public static void exit(@Advice.Argument(0) Object registry) {
                RegistryBridge.attach(registry);
            }
        }
    }

    public static final class Boot4 extends PrometheusModule {
        public Boot4() {
            super("bromo-prometheus-boot4", BOOT4, "io.prometheus.metrics.model.registry.PrometheusRegistry",
                    "dev.bromo.otel.prometheus.SnapshotRegistryBridge", 2, Capture.class);
        }

        public static final class Capture {
            @Advice.OnMethodExit(suppress = Throwable.class)
            public static void exit(@Advice.Argument(0) Object registry) {
                SnapshotRegistryBridge.attach(registry);
            }
        }
    }

    @Override public boolean defaultEnabled(ConfigProperties config) {
        return config.getBoolean("bromo.prometheus.enabled", false);
    }

    @Override public List<String> getAdditionalHelperClassNames() {
        return Collections.singletonList(bridge);
    }

    @Override public List<TypeInstrumentation> typeInstrumentations() {
        return Collections.singletonList(new TypeInstrumentation() {
            @Override public ElementMatcher<TypeDescription> typeMatcher() {
                return named(endpoint);
            }

            @Override public void transform(TypeTransformer transformer) {
                transformer.applyTransformer((builder, type, loader, module, domain) -> {
                    PrometheusCustomizer.observe(loader, bridge);
                    return builder;
                });
                transformer.applyAdviceToMethod(isConstructor().and(takesArguments(arity))
                        .and(takesArgument(0, named(registry))), advice.getName());
            }
        });
    }
}
