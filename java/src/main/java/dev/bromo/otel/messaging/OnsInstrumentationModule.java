/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel.messaging;

import static net.bytebuddy.matcher.ElementMatchers.nameStartsWith;
import static net.bytebuddy.matcher.ElementMatchers.named;
import static net.bytebuddy.matcher.ElementMatchers.namedOneOf;
import static net.bytebuddy.matcher.ElementMatchers.takesArgument;
import static net.bytebuddy.matcher.ElementMatchers.takesArguments;

import dev.bromo.otel.Constants.Instrumentation;
import dev.bromo.otel.Constants.Ons;
import com.aliyun.openservices.ons.api.Message;
import com.aliyun.openservices.ons.api.SendCallback;
import com.aliyun.openservices.ons.api.SendResult;
import com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.MessageExt;
import io.opentelemetry.javaagent.extension.instrumentation.InstrumentationModule;
import io.opentelemetry.javaagent.extension.instrumentation.TypeInstrumentation;
import io.opentelemetry.javaagent.extension.instrumentation.TypeTransformer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.description.method.MethodDescription;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.implementation.bytecode.assign.Assigner;
import net.bytebuddy.matcher.ElementMatcher;

/** Alibaba Cloud ONS relocates the remoting client. The Apache RocketMQ module cannot see it. */
public final class OnsInstrumentationModule extends InstrumentationModule {

    public OnsInstrumentationModule() {
        super(Instrumentation.ONS_MODULE);
    }

    @Override
    public List<String> getAdditionalHelperClassNames() {
        return Arrays.asList(Instrumentation.PROPERTIES_GETTER, Instrumentation.ONS_HELPER);
    }

    @Override
    public List<TypeInstrumentation> typeInstrumentations() {
        return Arrays.asList(
                bind(namedOneOf(Instrumentation.PRODUCER, Instrumentation.ORDERED_PRODUCER_TYPE,
                                Instrumentation.TRANSACTION_PRODUCER_TYPE),
                        namedOneOf(Instrumentation.SEND, Instrumentation.SEND_ONEWAY)
                                .and(takesArgument(0, named(Instrumentation.MESSAGE))), Send.class),
                bind(named(Instrumentation.PRODUCER), named(Instrumentation.SEND_ASYNC).and(takesArguments(2))
                        .and(takesArgument(1, named(Instrumentation.CALLBACK))), Async.class),
                bind(named(Instrumentation.UTIL), named(Instrumentation.MSG_CONVERT)
                                .and(takesArgument(0, named(Instrumentation.MESSAGE))),
                        Inject.class),
                bind(named(Instrumentation.CLIENT),
                        named(Instrumentation.SEND_MESSAGE).and(takesArgument(0, String.class)), Broker.class),
                bind(namedOneOf(Instrumentation.LISTENER,
                                Instrumentation.ORDER_LISTENER,
                                Instrumentation.BATCH_LISTENER),
                        named(Instrumentation.CONSUME_MESSAGE).and(takesArgument(0, List.class)), Consume.class),
                bind(named(Instrumentation.PULL_CONSUMER),
                        named(Instrumentation.POLL).and(takesArguments(long.class)), Poll.class),
                bind(named(Instrumentation.INVOCATION_CONTEXT), named(Instrumentation.SET_CONSUMER_GROUP), Group.class),
                bind(nameStartsWith(Instrumentation.FACTORY_PREFIX),
                        named(Instrumentation.CHECK_LOCAL_TRANSACTION_STATE)
                                .and(takesArgument(0, named(Instrumentation.MESSAGE_EXT))),
                        Check.class));
    }

    private static TypeInstrumentation bind(ElementMatcher<TypeDescription> type,
            ElementMatcher<? super MethodDescription> method, Class<?> advice) {
        return new TypeInstrumentation() {
            @Override public ElementMatcher<TypeDescription> typeMatcher() { return type; }
            @Override public void transform(TypeTransformer transformer) {
                transformer.applyAdviceToMethod(method, advice.getName());
            }
        };
    }

    public static class Send {
        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static OnsTrace enter(@Advice.Argument(0) Message message,
                @Advice.Origin(Instrumentation.ORIGIN_TYPE) String type) {
            return OnsTrace.publish(message, type, null);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.Enter OnsTrace trace, @Advice.Argument(0) Message message,
                @Advice.Return(typing = Assigner.Typing.DYNAMIC) SendResult result,
                @Advice.Thrown Throwable error) {
            if (trace != null) trace.sent(message, result, error);
        }
    }

    public static class Async {
        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static OnsTrace enter(@Advice.Argument(0) Message message,
                @Advice.Argument(value = 1, readOnly = false) SendCallback callback) {
            OnsTrace trace = OnsTrace.publish(message, Ons.ASYNC, callback);
            if (trace != null && callback != null) callback = trace;
            return trace;
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.Enter OnsTrace trace, @Advice.Argument(0) Message message,
                @Advice.Thrown Throwable error) {
            if (trace != null) trace.sent(message, null, error);
        }
    }

    public static class Inject {
        @Advice.OnMethodExit(suppress = Throwable.class)
        public static void exit(@Advice.Return com.aliyun.openservices.shade.com.alibaba.rocketmq.common.message.Message wire) {
            OnsTrace.inject(wire);
        }
    }

    public static class Broker {
        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void enter(@Advice.Argument(0) String address) { OnsTrace.broker(address); }
    }

    public static class Group {
        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static void enter(@Advice.Argument(0) String group) { OnsTrace.group(group); }
    }

    public static class Consume {
        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static OnsTrace enter(@Advice.Argument(0) List<MessageExt> messages,
                @Advice.Origin(Instrumentation.ORIGIN_TYPE) String type) {
            return OnsTrace.process(messages, type.contains(Instrumentation.BATCH_CONSUMER), false);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.Enter OnsTrace trace, @Advice.Return Object status, @Advice.Thrown Throwable error) {
            if (trace != null) trace.consumed(status, error);
        }
    }

    public static class Poll {
        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static long enter() { return System.currentTimeMillis(); }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.Enter long start, @Advice.Return List<Message> messages,
                @Advice.Thrown Throwable error) {
            OnsTrace.receive(start, messages, error);
        }
    }

    public static class Check {
        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static OnsTrace enter(@Advice.Argument(0) MessageExt message) {
            return OnsTrace.process(Collections.singletonList(message), false, true);
        }

        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.Enter OnsTrace trace, @Advice.Return Object status, @Advice.Thrown Throwable error) {
            if (trace != null) trace.consumed(status, error);
        }
    }
}
