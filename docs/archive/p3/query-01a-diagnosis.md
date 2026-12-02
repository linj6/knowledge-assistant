# QUERY-01A 多轮 History 与 Query Rewrite 诊断

QUERY-01A 设计已审核通过。下文描述 P3.3 收尾提交 `857c59d` 的基线，落地差异见文末 QUERY-01B。实验目标是让已完成拒答的用户问题在后续检索中提供指代线索，同时保持回答证据边界。

## 当前调用链

1. 会话提交完成后，`TurnExecutor.execute` 在工作线程调用 `TurnHistoryService.select`。实际选择器是 `TurnHistoryService`，历史分页使用的 `selectHistory` 是另一条查询。生成与改写目前共用同一份 `List<HistoryTurn>`。[TurnExecutor](../../../src/main/java/com/lnjecit/knowledge/assistant/conversation/service/TurnExecutor.java) · [TurnHistoryService](../../../src/main/java/com/lnjecit/knowledge/assistant/conversation/service/TurnHistoryService.java)
2. `selectRecentAnsweredTurns` 以当前轮助手消息为锚点，限定同会话且助手的 `(created_at, id)` 严格早于锚点，按 turn_id 配对 USER。仅接受助手状态 `ANSWERED`、问答正文非 null 的记录，倒序取最近三轮。默认 History 预算 2,000，按问题和回答分别估算后相加。超出剩余预算的整轮跳过，继续检查 SQL 已取回的较早轮次，入选结果反转为旧到新。预算为零时不查询。[MessageMapper](../../../src/main/resources/mapper/conversation/MessageMapper.xml) · [TurnHistoryService](../../../src/main/java/com/lnjecit/knowledge/assistant/conversation/service/TurnHistoryService.java)
3. History 选完后，`MemoryRecallService` 用用户 ID 和当前原问题召回 Memory，存储不可用时降级为空。之后才进入 `RagService` 的 Query 阶段，因此 Memory 始终先于 Rewrite，Rewrite 输入也不含 Memory。检索使用生效查询及当前知识库和策略。Evidence 由检索结果组装，`AnswerGenerator` 用当前原问题、当轮 Evidence、生成 History 和 Memory 构造请求。生成预算可能继续裁掉 Memory 和较旧历史，实际注入决定 v1/v2/v3。检索空结果直接拒答，生成后解析结构化结果并校验当轮引用。[TurnExecutor](../../../src/main/java/com/lnjecit/knowledge/assistant/conversation/service/TurnExecutor.java) · [RagService](../../../src/main/java/com/lnjecit/knowledge/assistant/rag/RagService.java) · [AnswerGenerator](../../../src/main/java/com/lnjecit/knowledge/assistant/rag/generation/AnswerGenerator.java)

### 改写触发与回退

`assistant.rag.query-rewrite.enabled` 默认 false。开关开启且 History 非空时，`RagService` 调用 `QueryRewriter` 一次。后者将最近最多三组旧到新的 `question / answer` 与当前原问题序列化为 JSON，用 `query-rewrite-v1` 约束独立问题逐字保留、只补明确指代或省略。请求预算为 12,000，输出预留 256，温度 0，OpenAI 客户端分支重试为 0。输出必须是仅含非空字符串 `standaloneQuery` 的严格 JSON，值最多 4,000 个 UTF-16 单元。

| 情形 | Query 状态与行为 |
| --- | --- |
| 开关关闭或 History 为空 | SKIPPED，原问题直接进入检索，无改写模型调用 |
| 合法结果等于原问题 | UNCHANGED，保持原问题 |
| 合法结果与原问题不同 | REWRITTEN，检索使用改写结果。协议通过仅说明格式合法，主题是否正确需验收 |
| 缺模型、预算超限、可归类的模型调用故障、截断或无效输出 | FALLBACK，原问题进入检索，已尝试的模型调用不由改写器重试 |
| 取消或未识别的程序异常 | 继续传播，由执行链处理取消或失败。不会按正常回退继续检索 |

[QueryRewriter](../../../src/main/java/com/lnjecit/knowledge/assistant/rag/rewrite/QueryRewriter.java) · [改写 Prompt](../../../src/main/resources/prompts/query-rewrite-v1.txt) · [配置](../../../src/main/resources/application.yml)

### 当前 Trace

BASIC 和 DETAILED 都保存 Query 的 original、effective、rewriteStatus、阶段状态和耗时。实际发起的改写模型调用归 QUERY，回答调用归 GENERATION，各自有可用及实际注入历史数、预算、用量等元数据。可用数来自调用方已选列表，未代表数据库所有原始轮次。详细模式可查看已捕获且未截断的请求、响应和实际历史正文，沿用现行脱敏、截断和权限限制。未发起改写时没有 QUERY 模型调用项。当前 SKIPPED 不能区分开关关闭和无历史，亦没有逐轮排除理由。助手终态提交后才独立存储 Trace，能回查的阶段以已采集并写入的快照为准。[RagTrace](../../../src/main/java/com/lnjecit/knowledge/assistant/rag/trace/RagTrace.java) · [RagTraceCapture](../../../src/main/java/com/lnjecit/knowledge/assistant/rag/trace/RagTraceCapture.java) · [TRACE-03A/B](p3-implementation.md#trace-03a-实施记录)

## RAG-Q04 根因

在既有 PostgreSQL 上用只读事务检查会话 `2127608296576913409` 的三组 USER/ASSISTANT 消息和持久化 Trace。第二、第三轮为 DETAILED，第一轮为 BASIC。三轮都只有 GENERATION 调用记录，均用 v3。

| 轮次 | 用户原问题 | 助手状态 | 改写状态及生效查询 | 生成 History / Memory |
| --- | --- | --- | --- | --- |
| 1 | MySQL 事务 | INSUFFICIENT_EVIDENCE | SKIPPED，原问题 | 0 / 3 |
| 2 | MySQL 事务 | INSUFFICIENT_EVIDENCE | SKIPPED，原问题 | 0 / 3 |
| 3 | 那它的实现原理是什么？ | ANSWERED | SKIPPED，原问题 | 0 / 2 |

按第三轮锚点复核，前序符合现有 ANSWERED 正文筛选的候选为 **0**，有用户问题的拒答轮次为 **2**。因此主题线索在 SQL 的助手状态筛选处丢失，发生在 History 预算及模型改写之前。即使开关开启，空列表也足以使 Rewrite 跳过。历史 Trace 未单列当时开关值，无法确认该次运行是否还同时命中关闭分支。第三轮直接用含「它」的原句检索，详细 Trace 的生成请求未注入历史轮次，最终引用 E1/E3 回答检出的 MVCC 子主题。Memory 虽有注入，仍未将原始查询解析为 MySQL 事务整体实现原理。前两轮自身的检索与拒答判断另见 TRACE-03A，本诊断定位第三轮主题承接失败。

## 建议的轮次规则

按助手消息状态判断同一 turn_id 下的用户问题和助手正文是否可用。两条分支均保留当前会话、当前轮之前及非空正文约束。

| 前序状态 | Query Rewrite | Answer Generation |
| --- | --- | --- |
| ANSWERED | 保留完整问答，用于指代及省略的解析 | 维持完整问答，仅用于理解当前问题 |
| INSUFFICIENT_EVIDENCE | 仅保留用户问题，无论拒答是模型生成还是空检索直接返回 | 整轮不注入，保持现有行为 |
| FAILED | 不纳入。用户可重新提交，避免自动承接执行失败的旧意图 | 不纳入 |
| CANCELLED | 不纳入。取消表示该轮已撤回 | 不纳入 |
| PROCESSING / CANCEL_REQUESTED | 不纳入。轮次尚无最终结果 | 不纳入 |

生成时技术事实继续由当轮 Evidence 支持，历史回答及旧引用只作语境。用户主动切换主题时，当前明确主题优先。两条用途各自限额，避免新加入的拒答轮次挤掉生成侧的正常问答。

## 最小改动设计

1. 保留 `selectRecentAnsweredTurns` 和现有生成选择。为 Rewrite 增加同会话、同排序和锚点约束的三轮候选查询，只纳入前述 ANSWERED 与 INSUFFICIENT_EVIDENCE。拒答分支只投影用户问题，允许助手正文为 null。复用 `TurnHistoryService` 的整轮预算计算和旧到新顺序，两份列表分别使用现行 2,000 限额。生成候选先筛选再定上限，Rewrite 也先筛选再限三轮。
2. `TurnExecutor` 将两份列表交给会话 RAG 路径，保留已有调用入口兼容性。开关关闭时可沿用现有路径，避免额外候选查询。Memory 继续用原问题召回且先于 Rewrite。 `RagService` 的开关和空列表判断只看 Rewrite History，使用现有 `QueryRewriter`、回退和日志。优先复用 `HistoryTurn` 及现有 JSON 形状，问题独立项的 answer 序列化为空字符串，禁止填入拒答文案或伪造回答。先用现有 Rewrite Prompt 验证该表示。若后续实测表明模型误解空字段，再单独评审 Rewrite Prompt 契约的最小澄清。
3. 改写结果仍仅用于检索。生成保持原问题与 ANSWERED 历史，使用当轮 Evidence 验证事实及引用。RAG-Q04 型案例需要额外检查这种输入能否让生成保持事务整体范围。桩可证明原问题、正确检索意图和证据路由，真实回答是否充分仍待授权后验证。
4. 复用 Trace 的 QUERY/GENERATION 两份调用计数及 DETAILED 消息核对实际载荷。后续若必须区分开关关闭和历史过滤为空，再评估向 Query 增加兼容的可选原因字段。现有 Trace 格式足够验证首轮实验。

## 验收案例与实施顺序

下表除开关边界外均使用 Rewrite 开启。模型桩预先固定合法输出或故障，检索桩捕获实际查询并返回冻结证据，生成桩核对收到的原问题和上下文。

| 场景 | 期望历史输入 | Rewrite 行为与检索意图 | 生成检查 |
| --- | --- | --- | --- |
| 独立问题「MySQL 的 Read View 如何判断可见性？」 | 新会话，两份均空 | SKIPPED，零 Rewrite 调用，检索完整原句 | 原问题及当前证据 |
| 正常追问「那它在 RR 下何时创建？」 | 前有已回答的 Read View 问答，两份都包含它 | REWRITTEN，检索「MySQL InnoDB Read View 在 RR 下何时创建？」 | 原追问及正常历史，当前证据支撑创建时点 |
| RAG-Q04「那它的实现原理是什么？」 | Rewrite 收到两条「MySQL 事务」及空 answer，生成无历史 | 基线 SKIPPED，候选 REWRITTEN，检索「MySQL 事务的实现原理是什么？」；验收整体事务意图，避免收窄为 MVCC | 原追问，拒答文本和旧引用均未进入，当前证据覆盖面单独记录 |
| 主动换题「换个话题，Redis Cache-aside 如何处理缓存未命中？」 | 之前是已回答的 MySQL 事务，两份仍可带该轮 | 有历史时允许一次 Rewrite 调用，桩逐字返回原问题，UNCHANGED，保留 Redis 检索意图 | 当前明确主题优先，答案引用 Redis 当轮证据 |
| Rewrite 失败 | 用 RAG-Q04 的问题独立历史，同时覆盖格式错误与可归类的超时桩 | FALLBACK，检索逐字原问题，最多一次调用。记录代词未解的检索风险 | 原问题，拒答正文无注入。检索空结果时直接拒答 |

先扩展现有 `DatabaseIT` 历史配对用例，验证拒答正文 null 和非 null、失败、取消、取消请求、处理中、缺消息、其他会话及当前轮之后的记录。复用 `TurnHistoryServiceTests` 检查倒序筛选、超预算跳过和预算为零，再复用 `QueryRewriterTests`、`RagTraceTests` 和 `TurnTraceTests` 检查开关关闭、改写输入、实际检索参数、失败回退及取消后不检索。运行同一冻结输入的基线和候选，比较主题保持、误改写、调用次数、估算预算及两阶段历史注入。模型桩不提供模型语义效果或真实召回收益的证据，后者留待单独授权。

## QUERY-01B 落地

Rewrite 从最近三条符合条件的问答中选择历史。正常轮保留完整问答，拒答轮只保留用户问题，SQL 将 `answer` 投影为空字符串，包括助手正文为 null 的拒答。两份历史分别使用既有预算筛选和排序。开关关闭时省去 Rewrite 历史查询。现有 Rewrite Prompt 的 JSON 形状可容纳空 `answer`，继续沿用原版本。

Query Trace 新增可空的 `skipReason`。关闭开关记录 `DISABLED`，有效 Rewrite 历史为空记录 `EMPTY_HISTORY`。旧快照缺省该字段。QUERY 和 GENERATION 的模型调用分别记录各自可用与注入历史数，详细模式沿用现有请求快照、脱敏和截断。

RAG-Q04 的离线桩基线以「那它的实现原理是什么？」检索，修复路径的 QUERY 输入包含两条「MySQL 事务」及空回答，桩输出「MySQL 事务的实现原理是什么？」并由检索桩接收。生成请求保留原追问、当轮证据和 Memory，历史注入为零。真实模型能否稳定补全指代、检索能否覆盖事务整体机制，仍待后续验收。
