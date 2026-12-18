#!/bin/sh
# The extension on a Java 8 runtime: compiles src/smoke/java/Java8Smoke.java for Java 8 and runs it on JAVA8_HOME with
# the agent and the packaged extension attached. Run after `mvn verify` (it leaves the jar, the agent and the
# OpenTelemetry API in target/).
#
#   JAVA8_HOME=/path/to/jdk8 src/smoke/java8-smoke.sh
set -eu
: "${JAVA8_HOME:?set JAVA8_HOME to a JDK 8 installation}"
cd "$(dirname "$0")/../.."

extension=$(ls -t target/bromo-otel-java-extension-*.jar | grep -v -e sources -e javadoc | head -1)
classpath=$(ls target/smoke-lib/*.jar | tr '\n' ':')
mkdir -p target/smoke-classes
"${JAVA8_HOME}/bin/javac" -cp "${classpath}" -d target/smoke-classes src/smoke/java/Java8Smoke.java

log=target/smoke-classes/startup.log
"${JAVA8_HOME}/bin/java" \
  -javaagent:target/agent/opentelemetry-javaagent.jar \
  -Dotel.javaagent.extensions="${extension}" \
  -Dotel.service.name=smoke-app -Dotel.service.name.prefix=test \
  -Dotel.propagators=tracecontext,xrequestid \
  -Dotel.traces.exporter=none -Dotel.metrics.exporter=none -Dotel.logs.exporter=none \
  -Dbromo.otel.propagation.excluded-hosts=127.0.0.1 \
  -cp "${classpath}target/smoke-classes" Java8Smoke > "$log" 2>&1 || { cat "$log"; exit 1; }
cat "$log"
version=${extension#target/bromo-otel-java-extension-}
grep -Fq "bromo-otel-java-extension - version: ${version%.jar}" "$log"
grep -Fq "bromo-otel-java-extension - service.name: smoke-app" "$log"

# An ONS application without any OpenTelemetry API jars of its own.
ons_classpath=target/ons-smoke-lib/ons-client.jar
"${JAVA8_HOME}/bin/javac" -cp "$ons_classpath" -d target/smoke-classes src/smoke/java/OnsJava8Smoke.java
"${JAVA8_HOME}/bin/java" \
  -javaagent:target/agent/opentelemetry-javaagent.jar \
  -Dotel.javaagent.extensions="${extension}" \
  -Dotel.service.name=ons-smoke -Dotel.propagators=tracecontext,xrequestid \
  -Dotel.traces.exporter=none -Dotel.metrics.exporter=none -Dotel.logs.exporter=none \
  -cp "${ons_classpath}:target/smoke-classes" com.aliyun.openservices.ons.api.impl.rocketmq.OnsJava8Smoke
