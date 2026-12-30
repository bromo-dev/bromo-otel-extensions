/*
 * Copyright The bromo-dev Authors
 * SPDX-License-Identifier: Apache-2.0
 */

package dev.bromo.otel;

/** Compile-time constants shared by the agent and helpers injected into application class loaders. */
public final class Constants {
    private Constants() {}

    public static final class Config {
        private Config() {}

        public static final String SERVICE_NAME = "service.name";
        public static final String OTEL_SERVICE_NAME = "otel.service.name";
        public static final String RESOURCE_ATTRIBUTES = "otel.resource.attributes";
        public static final String SERVICE_NAME_PREFIX = "otel.service.name.prefix";
        public static final String PREFIX_SEPARATOR = "-";
        public static final String UNKNOWN_SERVICE = "unknown_service";
        public static final String UNKNOWN_SERVICE_PREFIX = UNKNOWN_SERVICE + ":";
        public static final String PROMETHEUS_ENABLED = "bromo.prometheus.enabled";
        public static final boolean PROMETHEUS_DEFAULT = false;
        public static final String HTTP_CLIENT_PATHS_ENABLED = "bromo.otel.http.client.paths.enabled";
        public static final boolean HTTP_CLIENT_PATHS_DEFAULT = true;
        public static final String EXCLUDED_HOSTS = "bromo.otel.propagation.excluded-hosts";
        public static final String INTERNAL_HOSTS = "bromo.otel.propagation.internal-hosts";
    }

    public static final class Extension {
        private Extension() {}

        public static final String POM_PROPERTIES =
                "/META-INF/maven/dev.bromo/bromo-otel-java-extension/pom.properties";
        public static final String VERSION_KEY = "version";
        public static final String UNKNOWN_VERSION = "unknown";
    }

    public static final class RequestId {
        private RequestId() {}

        /** Keep the header lowercase for gRPC metadata and message properties. */
        public static final String HEADER = "x-request-id";
        /** In-process baggage entry holding the request ID. */
        public static final String BAGGAGE_KEY = "request_id";
        /** Provider name in {@code otel.propagators}. */
        public static final String PROPAGATOR = "xrequestid";
        public static final String VALID_PATTERN = "[A-Za-z0-9._-]{1,128}";
        public static final String HEX_DIGITS = "0123456789abcdef";
        public static final int BYTE_COUNT = 16;
        public static final int HEX_DIGITS_PER_BYTE = 2;
        public static final int NIBBLE_BITS = 4;
        public static final int NIBBLE_MASK = 0xf;
    }

    public static final class Telemetry {
        private Telemetry() {}

        public static final String SERVER_ADDRESS = "server.address";
        public static final String SERVER_PORT = "server.port";
        public static final int MAX_PORT = 65535;
        public static final String ERROR_TYPE = "error.type";
        public static final String HTTP_METHOD = "http.request.method";
        public static final String URL_FULL = "url.full";
        public static final String URL_TEMPLATE = "url.template";
        public static final String ENDPOINT = "endpoint";
        public static final String MESSAGING_SYSTEM = "messaging.system";
        public static final String DESTINATION = "messaging.destination.name";
        public static final String OPERATION = "messaging.operation";
        public static final String MESSAGE_ID = "messaging.message.id";
        public static final String BODY_SIZE = "messaging.message.body.size";
        public static final String BATCH_COUNT = "messaging.batch.message_count";
        public static final String MESSAGE_TYPE = "messaging.rocketmq.message.type";
        public static final String MESSAGE_TAG = "messaging.rocketmq.message.tag";
        public static final String DELIVERY_TIMESTAMP = "messaging.rocketmq.message.delivery_timestamp";
        public static final String DELIVERY_ATTEMPT = "messaging.rocketmq.message.delivery_attempt";
        public static final String CLIENT_GROUP = "messaging.rocketmq.client_group";
        public static final String TRANSACTION_STATUS = "messaging.rocketmq.transaction.status";
    }

    public static final class Http {
        private Http() {}

        public static final String SUPPRESSED_CONTEXT = "bromo-trace-headers-suppressed";
        public static final String ALL_HOSTS = "*";
        public static final String SUBDOMAIN = "*.";
        public static final String SCHEME_SEPARATOR = "://";
        public static final int MAX_ROUTES = 512;
        public static final int MAX_PATH_LENGTH = 512;
        public static final String HTTP_SCHEME = "http://";
        public static final String HTTPS_SCHEME = "https://";
        public static final String NETWORK_PATH = "//";
        public static final String AUTHORITY_END = "/?#";
        public static final String PATH_END = "?#";
        public static final String WILDCARD_PATH = "/*";
        public static final String UNKNOWN_PATH = "UNKNOWN";
        public static final String NO_PATH = "NONE";
        public static final String REDACTED_ID = "{id}";
        public static final String URI_TAG = "uri";
        public static final String LITERAL_PATTERN = "[a-zA-Z][a-zA-Z_-]{0,31}|v[0-9]{1,2}";
        public static final String HEX_ID_PATTERN = "[a-fA-F]{12,}";
        public static final String SENSITIVE_PATTERN = "(?i).*(token|password|secret|key|email|phone|username)s?";
        public static final String PLACEHOLDER_PATTERN = "\\{[a-zA-Z_][a-zA-Z_0-9]{0,31}\\}";
    }

    public static final class Metrics {
        private Metrics() {}

        public static final String SCOPE = "dev.bromo.prometheus";
        public static final int MAX_SAMPLES = 10000;
        public static final String COUNTER = "COUNTER";
        public static final String GAUGE = "GAUGE";
        public static final String SUMMARY = "SUMMARY";
        public static final String HISTOGRAM = "HISTOGRAM";
        public static final String QUANTILE = "quantile";
        public static final String UPPER_BOUND = "le";
        public static final String INFINITY = "+Inf";
        public static final String TOTAL_SUFFIX = "_total";
        public static final String INFO_SUFFIX = "_info";
        public static final String CREATED_SUFFIX = "_created";
        public static final String BUCKET_SUFFIX = "_bucket";
        public static final String COUNT_SUFFIX = "_count";
        public static final String SUM_SUFFIX = "_sum";
        public static final String GAUGE_COUNT_SUFFIX = "_gcount";
        public static final String GAUGE_SUM_SUFFIX = "_gsum";
    }

    public static final class Ons {
        private Ons() {}

        public static final String CONTEXT = "bromo-ons";
        public static final String TRACER = "dev.bromo.aliyun-ons";
        public static final String SYSTEM = "rocketmq";
        public static final String PUBLISH = "publish";
        public static final String PROCESS = "process";
        public static final String CHECK = "check";
        public static final String RECEIVE = "receive";
        public static final String ASYNC = "async";
        public static final String TRANSACTION = "transaction";
        public static final String FIFO = "fifo";
        public static final String DELAY = "delay";
        public static final String NORMAL = "normal";
        public static final String RECONSUME_LATER = "RECONSUME_LATER";
        public static final String SUSPEND_QUEUE = "SUSPEND_CURRENT_QUEUE_A_MOMENT";
        public static final String COMMIT = "COMMIT_MESSAGE";
        public static final String ROLLBACK = "ROLLBACK_MESSAGE";
        public static final String UNKNOWN = "UNKNOW";
    }

    public static final class Instrumentation {
        private Instrumentation() {}

        public static final String SPRING_PATHS_MODULE = "bromo-spring-client-paths";
        public static final String SPRING_CONVENTION =
                "org.springframework.http.client.observation.DefaultClientRequestObservationConvention";
        public static final String SPRING_CONTEXT =
                "org.springframework.http.client.observation.ClientRequestObservationContext";
        public static final String HTTP_REQUEST = "org.springframework.http.HttpRequest";
        public static final String KEY_VALUE = "io.micrometer.common.KeyValue";
        public static final String PROMETHEUS_MODULE = "bromo-prometheus";
        public static final String SINGLETONS =
                "org.springframework.beans.factory.support.DefaultSingletonBeanRegistry";
        public static final String SPRING_BRIDGE = "dev.bromo.otel.prometheus.SpringRegistryBridge";
        public static final String REGISTRY_BRIDGE = "dev.bromo.otel.prometheus.RegistryBridge";
        public static final String SNAPSHOT_BRIDGE = "dev.bromo.otel.prometheus.SnapshotRegistryBridge";
        public static final String LEGACY_REGISTRY = "io.prometheus.client.CollectorRegistry";
        public static final String MODERN_REGISTRY = "io.prometheus.metrics.model.registry.PrometheusRegistry";
        public static final String LEGACY_METER = "io.micrometer.prometheus.PrometheusMeterRegistry";
        public static final String MODERN_METER = "io.micrometer.prometheusmetrics.PrometheusMeterRegistry";
        public static final String ONS_MODULE = "bromo-aliyun-ons";
        public static final String ONS_API = "com.aliyun.openservices.ons.api.";
        public static final String ONS_IMPL = ONS_API + "impl.rocketmq.";
        public static final String ONS_SHADE = "com.aliyun.openservices.shade.com.alibaba.rocketmq.";
        public static final String ONS_HELPER = "dev.bromo.otel.messaging.OnsTrace";
        public static final String ORDER_PRODUCER = "OrderProducerImpl";
        public static final String TRANSACTION_PRODUCER = "TransactionProducerImpl";
        public static final String BATCH_CONSUMER = "BatchConsumerImpl";
        public static final String ROCKETMQ_CLIENT = "io.opentelemetry.rocketmq-client-5.0";
        public static final String MESSAGE_VIEW = "org.apache.rocketmq.client.java.message.MessageViewImpl";
        public static final String SEND_RECEIPT = "org.apache.rocketmq.client.java.impl.producer.SendReceiptImpl";
        public static final String PRODUCER = ONS_IMPL + "ProducerImpl";
        public static final String ORDERED_PRODUCER_TYPE = ONS_IMPL + ORDER_PRODUCER;
        public static final String TRANSACTION_PRODUCER_TYPE = ONS_IMPL + TRANSACTION_PRODUCER;
        public static final String MESSAGE = ONS_API + "Message";
        public static final String CALLBACK = ONS_API + "SendCallback";
        public static final String UTIL = ONS_IMPL + "ONSUtil";
        public static final String CLIENT = ONS_SHADE + "client.impl.MQClientAPIImpl";
        public static final String LISTENER = ONS_IMPL + "ConsumerImpl$MessageListenerImpl";
        public static final String ORDER_LISTENER = ONS_IMPL + "OrderConsumerImpl$MessageListenerOrderlyImpl";
        public static final String BATCH_LISTENER = ONS_IMPL + "BatchConsumerImpl$BatchMessageListenerImpl";
        public static final String PULL_CONSUMER = ONS_IMPL + "PullConsumerImpl";
        public static final String INVOCATION_CONTEXT = ONS_API + "spi.DefaultInvocationContext";
        public static final String FACTORY_PREFIX = ONS_API + "impl.ONSFactoryImpl$";
        public static final String MESSAGE_EXT = ONS_SHADE + "common.message.MessageExt";
        public static final String PROPERTIES_GETTER = ONS_HELPER + "$PropertiesGetter";
        public static final String SEND = "send";
        public static final String SEND_ONEWAY = "sendOneway";
        public static final String SEND_ASYNC = "sendAsync";
        public static final String MSG_CONVERT = "msgConvert";
        public static final String SEND_MESSAGE = "sendMessage";
        public static final String CONSUME_MESSAGE = "consumeMessage";
        public static final String POLL = "poll";
        public static final String SET_CONSUMER_GROUP = "setConsumerGroup";
        public static final String CHECK_LOCAL_TRANSACTION_STATE = "checkLocalTransactionState";
        public static final String GET_ENDPOINTS = "getEndpoints";
        public static final String GET_ADDRESSES = "getAddresses";
        public static final String GET_HOST = "getHost";
        public static final String GET_PORT = "getPort";
        public static final String GET_VALUE = "getValue";
        public static final String OF = "of";
        public static final String GET_CARRIER = "getCarrier";
        public static final String GET_URI = "getURI";
        public static final String ADD_SINGLETON = "addSingleton";
        public static final String REMOVE_SINGLETON = "removeSingleton";
        public static final String CLEAR_SINGLETON_CACHE = "clearSingletonCache";
        public static final String GET_PROMETHEUS_REGISTRY = "getPrometheusRegistry";
        public static final String ADD = "add";
        public static final String COLLECT = "collect";
        public static final String ORIGIN_TYPE = "#t";
    }
}
