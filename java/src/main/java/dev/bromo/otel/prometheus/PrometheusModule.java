/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.prometheus;

import static io.opentelemetry.javaagent.extension.matcher.AgentElementMatchers.hasClassesNamed;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.takesArguments;

import io.opentelemetry.javaagent.extension.instrumentation.InstrumentationModule;
import io.opentelemetry.javaagent.extension.instrumentation.TypeInstrumentation;
import io.opentelemetry.javaagent.extension.instrumentation.TypeTransformer;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.matcher.ElementMatcher;

/** Observe completed Spring singletons without requesting beans or initializing Actuator. */
public final class PrometheusModule extends InstrumentationModule {
    static final String SINGLETONS = "org.springframework.beans.factory.support.DefaultSingletonBeanRegistry";
    static final String BRIDGE = "dev.bromo.otel.prometheus.SpringRegistryBridge";

    public PrometheusModule() {
        super("bromo-prometheus");
    }

    @Override public boolean defaultEnabled(ConfigProperties config) {
        return config.getBoolean("bromo.prometheus.enabled", false);
    }

    @Override public ElementMatcher.Junction<ClassLoader> classLoaderMatcher() {
        return hasClassesNamed(SpringRegistryBridge.LEGACY).or(hasClassesNamed(SpringRegistryBridge.MODERN));
    }

    @Override public List<String> getAdditionalHelperClassNames() {
        return Arrays.asList("dev.bromo.otel.prometheus.RegistryBridge",
                "dev.bromo.otel.prometheus.SnapshotRegistryBridge", BRIDGE);
    }

    @Override public List<TypeInstrumentation> typeInstrumentations() {
        return Collections.singletonList(new TypeInstrumentation() {
            @Override public ElementMatcher<TypeDescription> typeMatcher() {
                return named(SINGLETONS);
            }

            @Override public void transform(TypeTransformer transformer) {
                transformer.applyTransformer((builder, type, loader, module, domain) -> {
                    PrometheusCustomizer.observe(loader);
                    return builder;
                });
                transformer.applyAdviceToMethod(named("addSingleton").and(takesArguments(String.class, Object.class)),
                        Register.class.getName());
                transformer.applyAdviceToMethod(named("removeSingleton").and(takesArguments(String.class))
                        .or(named("clearSingletonCache").and(takesArguments(0))), Remove.class.getName());
            }
        });
    }

    public static final class Register {
        @Advice.OnMethodExit(suppress = Throwable.class)
        public static void exit(@Advice.This Object owner, @Advice.Argument(0) String name,
                @Advice.Argument(1) Object bean) throws ReflectiveOperationException {
            SpringRegistryBridge.register(owner, name, bean);
        }
    }

    public static final class Remove {
        @Advice.OnMethodExit(suppress = Throwable.class)
        public static void exit(@Advice.This Object owner, @Advice.Argument(value = 0, optional = true) String name) {
            SpringRegistryBridge.remove(owner, name);
        }
    }
}
