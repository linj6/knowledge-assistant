# P5 MCP 技术预研归档（SPIKE-01）

SPIKE-01 在 `feature/p5-research-assistant` 验证百炼联网搜索、网页读取及 Qwen 显式工具调用。比较基线为 `60c10b171528e69ba454e97ec6cc0aaeed259c26`。本报告记录预研结论，正式 WEB/HYBRID 功能由 RS 阶段实现。

## 选型、配置与生命周期

- 使用 Spring AI BOM 管理的 `spring-ai-starter-mcp-client:2.0.2`，传递引入 MCP Java SDK 2.1.0 及 Jackson 3 模块。Maven 仲裁选择项目现有的 `json-schema-validator:3.0.1`，SDK 传递请求的 3.0.6 未胜出。真实路径与定向 Stub 验证通过，结构化输出 schema 的兼容性仍待验证。
- 正式配置默认关闭 `spring.ai.mcp.client.enabled`、`toolcallback.enabled` 和 `annotation-scanner.enabled`。实验在独立 Spring 上下文启用 SYNC、Streamable HTTP、`initialized=false`，使用 `web-search`、`web-fetch` 两个命名连接。从 `mcpSyncClients` 按 `getClientInfo().title()` 获取客户端。按连接使用 transport Customizer 注入 Bearer 头、连接时限和入站大小限制，用同步客户端 Customizer 设置初始化和请求时限。
- 实验显式在使用前初始化并发现工具。SDK 的 `listTools` 和 `callTool` 也可触发按需初始化。SDK 用同一初始化状态协调首次并发调用，正式接入仍需验证初始化失败、会话失效和并发取消。上下文关闭负责清理，实验另外记录同步 `closeGracefully()` 的结果。本地 Stub 已观察带会话 ID 的连接发出 DELETE，真实服务内部是否释放未验证。
- Spring AI 2.0.2 使用 Prompt 自带选项构建调用。首次真实 Chat 因逐轮 Prompt 未指定模型而发出默认 `gpt-5-mini`，返回 404。修正后每轮显式设置 `qwen-plus`、非思考、时限、输出上限及零重试。

## 协议兼容

原始 WebSearch 诊断只发送一次 POST `initialize`。请求头和请求体均为 `2025-11-25`，服务端在 334 ms 返回 HTTP 200、`BaiLianMcpServer 1.0.0`、`2024-11-05`，无会话 ID。SDK 2.1.0 Streamable HTTP 的默认接受列表为 `2025-03-26`、`2025-06-18`、`2025-11-25`，因此拒绝该响应。WebFetch 默认握手也观察到同一版本差异。

两个百炼连接通过公开 transport Customizer 单独设置 `supportedProtocolVersions(List.of("2024-11-05"))`。本地 Stub 验证了请求头和请求体一致，真实复验完成了初始化通知、工具列表、搜索、读取及客户端关闭。这个兼容设置仅适用于已验证的连接。诊断产物包含请求版本、可取得的服务端版本、错误码、脱敏后的 data 和握手时长，凭据与会话标识留在进程内。[SDK 2.1.0 生命周期源码](https://github.com/modelcontextprotocol/java-sdk/blob/v2.1.0/mcp-core/src/main/java/io/modelcontextprotocol/client/LifecycleInitializer.java) · [SDK 2.1.0 传输源码](https://github.com/modelcontextprotocol/java-sdk/blob/v2.1.0/mcp-core/src/main/java/io/modelcontextprotocol/client/transport/HttpClientStreamableHttpTransport.java) · [百炼 MCP 外部调用](https://help.aliyun.com/zh/model-studio/mcp-external-calls/)

## 工具、正文与 Evidence

| 真实工具 | 输入 Schema | 实测业务响应 |
| --- | --- | --- |
| `bailian_web_search` | 对象，必填字符串 `query`，可选整数 `count`，默认 5 | 单个 MCP `text` 块内嵌 JSON，包含 `status`、`pages`、`request_id`、`tools`。每个候选有 `title`、`url`、`snippet`、`hostname`、`hostlogo`。 |
| `web_fetch` | 对象，必填字符串 `url`，长度 1–2,000，不允许额外字段 | 单个 MCP `text` 块内嵌 JSON，包含 `target_status_code` 和 Markdown `content`。目标应为公开 HTTP(S) URL，供应商描述排除私有或需认证页面。 |

两项成功结果均为 `isError=false`，未返回 `structuredContent`。区分 JSON-RPC/传输错误、MCP `isError` 和供应商业务状态。确认搜索状态为 0、网页目标状态为 200 且正文有效后再继续。搜索摘要只提供选源线索，`WEB_PAGE` 的正文来自成功读取的页面。保存请求 URL、候选标题和获取状态。供应商未回传独立最终 URL 或截断字段，重定向后的来源、正文完整性均应保留为未知。实验本身的裁剪标记可单独记录。

搜索返回 5 项，实验筛出 1 项官方候选，实际读取 Oracle Help Center 上的 MySQL 8.4《17.7.2 InnoDB Transaction Model》。向第三轮注入了与工具返回一致的 972 字节正文。该正文支持多版本控制与传统两阶段锁结合、默认非锁定一致性读和行级锁管理。最终回答还讨论了 undo log、锁类型和隔离级别，超出该页实际正文可直接支持的细节。预研验收覆盖引用身份和链路，语义依据需在正式功能验收中单独检查。[实测官方来源](https://docs.oracle.com/cd/E17952_01/mysql-8.4-en/innodb-transaction-model.html)

## Qwen 闭环与费用

| 步骤 | 结果 | 耗时 | 输入 / 输出 token |
| --- | --- | ---: | ---: |
| Chat 1 | `qwen-plus`，`TOOL_CALLS`，只注册 `searchWeb` | 4,174 ms | 256 / 31 |
| WebSearch | 5 项结果，1 项官方候选进入下一轮 | 551 ms | — |
| Chat 2 | `qwen-plus`，`TOOL_CALLS`，只注册 `fetchWebPage`，URL 与候选一致 | 2,021 ms | 411 / 48 |
| WebFetch | 目标 HTTP 200，正文 972 字节 | 600 ms | — |
| Chat 3 | `qwen-plus`，`STOP`，无工具，回答引用实际读取 URL | 10,873 ms | 637 / 477 |

两次 ToolResponse ID 与调用匹配，第三轮保留了搜索及读取历史。复验请求数为 Chat 3、搜索 1、读取 1，共 1,304 输入和 556 输出 token。按验收时北京非思考档估算 Chat ¥0.00216。搜索若有剩余额度则为 ¥0，超额公开价折合约 ¥0.029。WebFetch 免费体验总量由验收方确认为 1,000 次，剩余量、超额单价和实际账单未核实。此前一次 404 的 Chat 请求未返回用量，费用未知，独立于本次成功复验。[百炼 MCP 定价](https://help.aliyun.com/zh/model-studio/mcp-introduction/) · [Qwen Plus 定价](https://help.aliyun.com/zh/model-studio/qwen-plus)

## 异常、取消与安全边界

- 本地 Stub 覆盖请求超时、中断、HTTP 401/429、JSON-RPC 错误、`isError` 和业务层失败。发出前扣减预算，失败或结果未知均不返还。中断标志保留，收到迟到的模型工具指令后也不再发起工具或后续 Chat。
- 线程中断及请求超时结束本地等待，已经送达的请求仍可能继续执行或计费。未经验证的服务端取消、断线恢复和高并发行为不应成为正式接入的前提。
- 业务只接受本次搜索候选中的已核准公开 HTTPS URL。搜索词和页面内容都可能外发，正文按不可信数据注入。正式接入须保留出站目标、数据最小化、重定向与内网边界，限制响应字节数和模型输入，避免记录凭据、会话 ID、工作空间地址或原始私有内容。
- 原始产物位于 Git 忽略的 `.local/evaluation/`，保留 SPIKE-01B 各阶段与 SPIKE-01C 首轮失败、复验记录。执行方式和授权见[现行 LIVE Runner 说明](../evaluation.md#本机实验原始归档与离线复算)。

同一个回环 Stub 退出探针触发 2 秒请求超时，再关闭客户端和 Stub。独立 Java 21 JVM 退出码为 0，进程总耗时约 7.7 秒，未出现线程退出警告。Maven Exec 3.6.2 的清理等待设为 1 秒后，仍报告 Reactor `parallel-*` 线程未响应中断，Maven 退出码为 0，命令总耗时约 15.6 秒。两者都输出了关闭完成标记。耗时包含各自启动开销，只用于说明独立进程能退出。该结果未显示 MCP 阻止独立 JVM 退出，也未验证长期进程的资源占用。保留 Starter 生命周期，未增加全局 Reactor 清理。

## RS-01～RS-04 继承事项

| 接入面 | 需继承的决策 |
| --- | --- |
| RS-02 配置与客户端 | 采用 Starter、默认关闭、按连接认证及协议版本、延迟初始化，由 Spring 管理生命周期。按环境验证生产配置和超时。 |
| RS-03 业务工具 | 保持显式 ToolCallback、按阶段注册和 ToolResponse ID 校验。校验双层错误及同轮候选 URL，执行前扣减预算，取消和失败后停止扩展。 |
| RS-01 Evidence 模型、RS-03 工具产出 | 搜索候选和网页正文分开处理。预研将有效网页正文记作 `WEB_PAGE`，携带可核验来源及裁剪信息。正式证据类型见 [RS-01 归档](p5-rs-01.md)。 |
| RS-04 WEB/HYBRID 流程 | 沿用显式 ChatModel 与 ToolCallingManager，隔离 LOCAL 路径。保留引用到已注入证据的约束，正文不足时允许明确回答不足。 |

正式开发仍需关注供应商限流及失败计费、重定向与完整性、结构化输出 schema、首次初始化并发与会话恢复。单次真实闭环未覆盖长文、私有站点、跨地域、多用户负载及回答质量。上述事项可通过受控的开发验证逐项处理，无需阻断 RS 阶段启动。集中回归留到 RS-08。

## 收尾验证

从比较基线审查 Starter 依赖、正式默认关闭配置、实验 Runner、测试和文档，包含工作区未跟踪的实验文件。普通 Maven `test-compile` 和 `McpSpikeOfflineTests` 的 15 项定向测试通过，Spotless 和 `git diff --check` 通过。SPIKE-01D 只执行本地 Stub 和 Mock，历史 LIVE 结果作为已保存证据。集中回归、长期进程资源检查和其余供应商验证仍待后续阶段完成。
