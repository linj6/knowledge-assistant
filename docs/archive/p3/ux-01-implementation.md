# UX-01 问答配置与 Trace 实施报告

基于 feature/p3-context-engineering 的 673c833c17a58688d8d062ee998811b46c30f904，改动留在工作区待审核。[FINAL-02 清单](final-02-product-acceptance.md) 保留，人工验收仍待执行。RET-06 排在 UX-01 之后。

## 请求与配置

请求为 POST /api/v1/conversations/{id}/turns。示例请求体如下。

```json
{
  "turnId": "74ea0084-9b65-4486-9896-e015255ec6f0",
  "question": "它的实现原理是什么？",
  "detailedTrace": true,
  "strategy": "BM25",
  "queryRewriteEnabled": false
}
```

- strategy 可选 VECTOR、BM25、HYBRID_RRF、HYBRID_RERANK。字段省略或为 null 时使用服务端策略，公共配置为 HYBRID_RRF，local 为 VECTOR。
- queryRewriteEnabled 为可选布尔值，true 和 false 都覆盖服务端配置。省略或传 null 使用服务端配置，随仓库配置默认为关闭。
- 新轮次投递前解析配置，由异步任务持有不可变快照。相同 turnId 的重试读取已有轮次，沿用首次受理的配置。浏览器用 localStorage 保存设置，沿用已有详细 Trace 存储键。
- 改写仍只用于检索。空历史跳过，异常回退到原问题。Generation History、Memory、Prompt、取消和预算沿用原流程。

## Trace 与文件

- Conversation 的 SubmitTurnRequest、ConversationController、TurnService、TurnExecutor 处理协议、受理和异步传递。RagService 解析覆盖值并执行。
- RagTrace 与 RagTraceCapture 新增可空 configuration 对象，包含 strategy、strategySource、queryRewriteEnabled 和 queryRewriteSource。来源分别为 SYSTEM_DEFAULT 或 USER_OVERRIDE。原有 retrieval.strategy 和 diagnostics.actualStrategy 继续区分检索请求与实际执行策略，query.rewriteStatus 和 skipReason 继续反映实际改写结果。
- Chat.vue 和 trace.ts 提供折叠设置、浏览器持久化和按轮次构建请求。TraceDetails.vue、TraceContext.vue 和 trace-context.ts 复用候选数量、Final、Evidence、模型调用计数和真实请求快照。详细模式从 Rewrite 的 USER 消息读取历史正文。
- schemaVersion 保持 1，缺失字段显示「未记录」。历史请求策略可从已有 retrieval.strategy 显示，缺失的来源和 Rewrite 配置保持未知。基础模式沿用已有元数据和正文边界，详细模式沿用脱敏与截断规则。无表结构变更或重复正文存储。

## 定向验证

- Maven 离线定向测试 31 项通过，覆盖四种策略、布尔覆盖与缺省、首轮跳过、模型桩请求、改写回退、排队配置快照和历史 JSON 兼容。Spotless 检查通过。
- PostgreSQL Testcontainers 与 HTTP 定向集成测试 5 项通过，覆盖登录态访问、会话执行和 Trace 持久化、历史注入、会话管理及取消。使用本机已运行的 Docker。
- 前端 Node 测试 9 项通过，覆盖持久化、请求选项快照和 Rewrite 历史读取。前端类型检查、生产构建和 Git 空白检查通过。
- 真实产品浏览器人工验收和真实供应商检索／改写质量验证仍待执行。本轮未执行全量 Maven 回归、RET-06、在线模型调用或索引重建。

## 人工验收清单

记录环境、Profile、浏览器、轮次及 Trace 模式。可用模型桩或已有历史数据完成体验验收。

- [ ] 初次打开会话，高级设置折叠，输入区显示两项系统默认和基础 Trace。切换设置后刷新，验证选项恢复，详细 Trace 只有一个入口。
- [ ] 核对请求载荷。默认选项省略新增字段，关闭 Rewrite 发送 false，开启发送 true。分别选择四种策略并核对请求策略、实际执行策略和来源。
- [ ] 桩阻塞正在执行的请求，切换设置。核对本轮 Trace 保持受理时的配置，下一轮采用新设置。重试相同 turnId 仍使用原轮次。
- [ ] 开启 Rewrite 后首轮显示空历史跳过。多轮比对原问题、生效查询和两种 History。让 Rewrite 桩失败，核对检索回退到原问题。
- [ ] 打开概览、检索、上下文、模型四个 Tab，核对各阶段计数、Final、Evidence、历史数量、候选排名和分数。详细模式核对正文快照与模型用量，基础模式核对正文边界。
- [ ] 打开旧 Trace，核对缺失配置、来源和跳过原因显示「未记录」。切换当前问答设置后重新查看，历史展示保持一致。
