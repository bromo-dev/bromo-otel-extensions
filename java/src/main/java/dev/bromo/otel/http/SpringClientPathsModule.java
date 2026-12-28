/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.http;

import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.returns;
import static net.bytebuddy.matcher.ElementMatchers.takesArgument;
import static net.bytebuddy.matcher.ElementMatchers.takesArguments;

import io.opentelemetry.javaagent.extension.ignore.IgnoredTypesBuilder;
import io.opentelemetry.javaagent.extension.ignore.IgnoredTypesConfigurer;
import io.opentelemetry.javaagent.extension.instrumentation.InstrumentationModule;
import io.opentelemetry.javaagent.extension.instrumentation.TypeInstrumentation;
import io.opentelemetry.javaagent.extension.instrumentation.TypeTransformer;
import io.opentelemetry.sdk.autoconfigure.spi.ConfigProperties;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.implementation.bytecode.assign.Assigner;
import net.bytebuddy.matcher.ElementMatcher;

/** Supply missing Spring client URI tags before Micrometer aggregates requests. */
public final class SpringClientPathsModule extends InstrumentationModule implements IgnoredTypesConfigurer {
    private static final String PACKAGE = "org.springframework.http.client.observation.";
    private static final String CONVENTION = PACKAGE + "DefaultClientRequestObservationConvention";

    public SpringClientPathsModule() {
        super("bromo-spring-client-paths");
    }

    @Override public boolean defaultEnabled(ConfigProperties config) {
        return config.getBoolean("bromo.prometheus.enabled", false)
                && config.getBoolean("bromo.otel.http.client.paths.enabled", true);
    }

    @Override public void configure(IgnoredTypesBuilder builder, ConfigProperties config) {
        if (defaultEnabled(config)) builder.allowClass(CONVENTION);
    }

    @Override public List<String> getAdditionalHelperClassNames() {
        return Arrays.asList(ClientRoutes.class.getName(), SpringClientTags.class.getName());
    }

    @Override public List<TypeInstrumentation> typeInstrumentations() {
        return Collections.singletonList(new TypeInstrumentation() {
            @Override public ElementMatcher<TypeDescription> typeMatcher() {
                return named(CONVENTION);
            }

            @Override public void transform(TypeTransformer transformer) {
                transformer.applyAdviceToMethod(named("uri").and(takesArguments(1))
                        .and(takesArgument(0, named(PACKAGE + "ClientRequestObservationContext")))
                        .and(returns(named("io.micrometer.common.KeyValue"))), UriAdvice.class.getName());
            }
        });
    }

    public static final class UriAdvice {
        @Advice.OnMethodExit(suppress = Throwable.class)
        public static void exit(@Advice.Argument(0) Object context,
                @Advice.Return(readOnly = false, typing = Assigner.Typing.DYNAMIC) Object tag)
                throws ReflectiveOperationException {
            tag = SpringClientTags.resolve(context, tag);
        }
    }
}
