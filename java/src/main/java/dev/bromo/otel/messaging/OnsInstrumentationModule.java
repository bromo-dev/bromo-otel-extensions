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
    private static final String API = "com.aliyun.openservices.ons.api.";
    private static final String IMPL = API + "impl.rocketmq.";
    private static final String SHADE = "com.aliyun.openservices.shade.com.alibaba.rocketmq.";
    private static final String HELPER = "dev.bromo.otel.messaging.OnsTrace";

    public OnsInstrumentationModule() {
        super("bromo-aliyun-ons");
    }

    @Override
    public List<String> getAdditionalHelperClassNames() {
        return Arrays.asList(HELPER + "$PropertiesGetter", HELPER);
    }

    @Override
    public List<TypeInstrumentation> typeInstrumentations() {
        return Arrays.asList(
                bind(namedOneOf(IMPL + "ProducerImpl", IMPL + "OrderProducerImpl", IMPL + "TransactionProducerImpl"),
                        namedOneOf("send", "sendOneway").and(takesArgument(0, named(API + "Message"))), Send.class),
                bind(named(IMPL + "ProducerImpl"), named("sendAsync").and(takesArguments(2))
                        .and(takesArgument(1, named(API + "SendCallback"))), Async.class),
                bind(named(IMPL + "ONSUtil"), named("msgConvert").and(takesArgument(0, named(API + "Message"))),
                        Inject.class),
                bind(named(SHADE + "client.impl.MQClientAPIImpl"),
                        named("sendMessage").and(takesArgument(0, String.class)), Broker.class),
                bind(namedOneOf(IMPL + "ConsumerImpl$MessageListenerImpl",
                                IMPL + "OrderConsumerImpl$MessageListenerOrderlyImpl",
                                IMPL + "BatchConsumerImpl$BatchMessageListenerImpl"),
                        named("consumeMessage").and(takesArgument(0, List.class)), Consume.class),
                bind(named(IMPL + "PullConsumerImpl"), named("poll").and(takesArguments(long.class)), Poll.class),
                bind(named(API + "spi.DefaultInvocationContext"), named("setConsumerGroup"), Group.class),
                bind(nameStartsWith(API + "impl.ONSFactoryImpl$"),
                        named("checkLocalTransactionState").and(takesArgument(0, named(SHADE + "common.message.MessageExt"))),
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
        public static OnsTrace enter(@Advice.Argument(0) Message message, @Advice.Origin("#t") String type) {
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
            OnsTrace trace = OnsTrace.publish(message, "async", callback);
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
        public static OnsTrace enter(@Advice.Argument(0) List<MessageExt> messages, @Advice.Origin("#t") String type) {
            return OnsTrace.process(messages, type.contains("BatchConsumerImpl"), false);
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
