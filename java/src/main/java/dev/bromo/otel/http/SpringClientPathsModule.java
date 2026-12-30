/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.http;

import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.returns;
import static net.bytebuddy.matcher.ElementMatchers.takesArgument;
import static net.bytebuddy.matcher.ElementMatchers.takesArguments;

import dev.bromo.otel.Constants.Config;
import dev.bromo.otel.Constants.Http;
import dev.bromo.otel.Constants.Instrumentation;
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

    public SpringClientPathsModule() {
        super(Instrumentation.SPRING_PATHS_MODULE);
    }

    @Override public boolean defaultEnabled(ConfigProperties config) {
        return config.getBoolean(Config.PROMETHEUS_ENABLED, Config.PROMETHEUS_DEFAULT)
                && config.getBoolean(Config.HTTP_CLIENT_PATHS_ENABLED, Config.HTTP_CLIENT_PATHS_DEFAULT);
    }

    @Override public void configure(IgnoredTypesBuilder builder, ConfigProperties config) {
        if (defaultEnabled(config)) builder.allowClass(Instrumentation.SPRING_CONVENTION);
    }

    @Override public List<String> getAdditionalHelperClassNames() {
        return Arrays.asList(ClientRoutes.class.getName(), SpringClientTags.class.getName());
    }

    @Override public List<TypeInstrumentation> typeInstrumentations() {
        return Collections.singletonList(new TypeInstrumentation() {
            @Override public ElementMatcher<TypeDescription> typeMatcher() {
                return named(Instrumentation.SPRING_CONVENTION);
            }

            @Override public void transform(TypeTransformer transformer) {
                transformer.applyAdviceToMethod(named(Http.URI_TAG).and(takesArguments(1))
                        .and(takesArgument(0, named(Instrumentation.SPRING_CONTEXT)))
                        .and(returns(named(Instrumentation.KEY_VALUE))), UriAdvice.class.getName());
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
