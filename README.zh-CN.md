# bromo-otel-extensions

[English](README.md) | 中文

OpenTelemetry 自动插桩的扩展，提供 Java 和 Python 两种实现，补上了上游项目没有的两项能力：

- **`x-request-id` 传播**：传播器 `xrequestid` 用独立的请求头传递请求 id，覆盖插桩会传播上下文的所有通道（HTTP、gRPC、消息队列、线程切换），和 `traceparent` 并行。一个请求在跨服务、跨语言时始终保持同一个 id，每一行日志都能带上它。
- **对合作方的调用不带 trace 头**：发往指定主机的 HTTP 调用不带 `traceparent`、`tracestate` 和 `x-request-id`，但这些调用的 client span 照常记录。上游没有这个配置项（[open-telemetry/opentelemetry-specification#1633](https://github.com/open-telemetry/opentelemetry-specification/issues/1633)）。

应用本身不需要任何改动：不改代码，不加依赖。扩展通过官方扩展点加载：Java agent 的扩展 jar、Python 的入口点（entry points）。

| 语言 | 目录 | 包 | 适用于 |
|---|---|---|---|
| Java | [`java/`](java) | `dev.bromo:bromo-otel-java-extension` | OpenTelemetry Java agent 2.x（基于 2.34.0 构建和测试），Java 8+ |
| Python | [`python/`](python) | `bromo-otel-python-extension` | Python 3.14 和 3.15 的 OpenTelemetry 自动插桩 |

**状态：0.1，尚未发布**到 Maven Central 和 PyPI。jar 和 wheel 附在每个 [GitHub Release](https://github.com/bromo-dev/bromo-otel-extensions/releases) 上，也可以从源码构建（见各目录的 README）。

两种语言分别发版：打 tag `java/vX.Y.Z` 或 `python/vX.Y.Z`，就会构建、测试并发布对应的扩展（[`release.yml`](.github/workflows/release.yml)）。

## 快速开始

Java，配合 OpenTelemetry agent：

```shell
java -javaagent:opentelemetry-javaagent.jar \
     -Dotel.javaagent.extensions=bromo-otel-java-extension.jar \
     -Dotel.propagators=tracecontext,xrequestid \
     -Dotel.instrumentation.logback-mdc.add-baggage=true \
     -jar app.jar
```

Python，配合自动插桩（发布到 PyPI 之前，从 GitHub Release 安装）：

```shell
pip install https://github.com/bromo-dev/bromo-otel-extensions/releases/download/python%2Fv0.1.0/bromo_otel_python_extension-0.1.0-py3-none-any.whl
OTEL_PROPAGATORS=tracecontext,xrequestid opentelemetry-instrument python app.py
```

可选：不让合作方的主机收到 trace 头（Java 和 Python 都支持）。

```shell
BROMO_OTEL_PROPAGATION_EXCLUDED_HOSTS=api.partner.example,*.bank.example   # 黑名单
BROMO_OTEL_PROPAGATION_INTERNAL_HOSTS=*.svc.cluster.local                   # 或者白名单
```

两个都设置时，只有白名单里的主机能收到，并且黑名单优先。

想直接用现成的容器镜像：[`ghcr.io/bromo-dev/eclipse-temurin`](https://github.com/bromo-dev/containers) 已经内置了 agent 和本扩展。

## 行为规则

所有实现遵循同一套规则（保留哪个请求 id、什么时候生成新的、主机如何匹配），写在 [SPEC.md](SPEC.md) 里；[`testdata/`](testdata) 是两种语言的测试共用的用例。

## 仓库结构

| 路径 | 说明 |
|---|---|
| [`SPEC.md`](SPEC.md) | 所有语言共同遵循的行为规则 |
| [`testdata/`](testdata) | 所有语言共用的测试用例 |
| [`java/`](java) | Java agent 扩展（Maven） |
| [`python/`](python) | Python 包 |

## 参与贡献与安全

见 [CONTRIBUTING.md](CONTRIBUTING.md)。发现安全漏洞请按 [SECURITY.md](SECURITY.md) 私下报告，不要公开提 issue。

## 许可证

[Apache License 2.0](LICENSE)。本项目与 OpenTelemetry 项目及云原生计算基金会（CNCF）没有关联，也未获其背书；OpenTelemetry 是 Linux 基金会的商标。
