# 核心功能

## 用户权限与知识库

用户可以注册、登录、查询登录态及登出。业务接口使用 Redis 支持的 Session Cookie，写请求受 CSRF 校验。知识库归属当前账号，文档证据、导入任务、检索和会话按归属校验。主站提供「知识库」「检索」「问答」页面。评估 API 当前由安全配置拒绝访问。[安全配置](../src/main/java/com/lnjecit/knowledge/assistant/infrastructure/web/SecurityConfiguration.java) · [知识库接口](../src/main/java/com/lnjecit/knowledge/assistant/knowledge/controller/KnowledgeBaseController.java)

知识库与文档支持逻辑删除。存在未结束的导入任务时，相关知识库和文档不可删除。活动问答轮次也会阻止知识库删除。知识库删除后，其会话、轮次、导入任务及引用证据不可访问。文档删除后可重新上传相同内容，已有会话中的回答仍保留，原文引用和导入任务不可访问。已取得发布快照的检索和单轮问答可以继续完成。

## 文档导入

支持 UTF-8 Markdown / TXT，单文件上限 2 MiB。同一知识库内重复内容复用已有导入结果，新任务返回 HTTP 202，重复内容返回 200。页面可查询任务进度及文档列表，并预览原文与已发布 Chunk。上传可选 multipart 字段为 `strategy`、`chunkSize`、`chunkOverlap`，各字段缺省时继承服务端配置。策略支持 `FIXED_CODE_POINT` 和 `MARKDOWN_STRUCTURE_AWARE`，默认固定长度 800、重叠 120，单位为 Unicode 码点。长度须为正整数且不超过 Embedding 输入上限，重叠须为非负整数且小于长度。上传和任务查询通过 `data.chunkingConfig` 返回索引版本实际采用的配置，重复上传返回已有任务的配置。结构感知优先保留完整结构，超长结构优先沿原始行拆分，必要时使用码点窗口。重叠用于超长结构内部，普通 TXT 可按段落或码点窗口切分。发布后才能参与检索。[导入接口](../src/main/java/com/lnjecit/knowledge/assistant/ingestion/controller/DocumentImportController.java) · [默认配置](../src/main/resources/application.yml)

最终失败的导入可通过 `POST /api/v1/import-tasks/{taskId}:retry` 手动重试，无需请求体。HTTP 202 返回同一任务和原切分配置，自动重试额度恢复，Worker 继续构建或重新核验后发布。资源不存在、越权或已删除时返回 404。任务尚未最终失败或已成功时返回 409（40907），失败原因或版本状态无法安全恢复时返回 409（40908），例如原文校验失败、索引版本已发布或版本处于无恢复路径的 `FAILED` 状态。

## 四种检索策略

| 策略 | 行为 |
| --- | --- |
| `VECTOR` | 对问题生成 Embedding，在 pgvector 检索相近 Chunk |
| `BM25` | 在 Elasticsearch / IK 中进行关键词检索 |
| `HYBRID_RRF` | 融合向量与 BM25 候选，按各路排名累加贡献 |
| `HYBRID_RERANK` | 以 RRF 候选为输入，调用配置的重排模型 |

检索页可对比各路结果，从文档列表进入检索测试后可返回来源知识库。四种策略已实现，M4 冻结评估范围为前三种。[检索编排](../src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java) · [M4 评估](evaluation.md)

## 引用与多轮会话

单轮入口为 `POST /api/v1/chat/answers`。主站问答使用绑定一个知识库的会话。后端从检索候选构建上下文，校验生成结果中的引用身份，证据不足时可返回拒答。引用可打开对应版本的 Chunk；引用校验覆盖身份与范围，正文是否支持结论需另行判断。同一会话可参考有预算限制的近期已回答轮次。[RAG 源码](../src/main/java/com/lnjecit/knowledge/assistant/rag) · [历史选择](../src/main/java/com/lnjecit/knowledge/assistant/conversation/service/TurnHistoryService.java)

会话列表 `GET /api/v1/conversations` 支持可选的 `knowledgeBaseId`。省略时跨知识库返回当前账号的有效会话，排除已删除会话和已删除知识库。可用 `keyword` 按标题做忽略大小写的字面搜索，空白关键词会被忽略。列表按最近问答活动时间和会话 ID 降序。使用 `PATCH /api/v1/conversations/{id}` 提交 `{"title":"标题"}` 可在生成期间重命名，标题去除首尾空白后须为 1～200 个字符。重命名保留问答活动时间，自动标题写入会保留手动标题。使用 `DELETE /api/v1/conversations/{id}` 可逻辑删除会话并保留消息、轮次、引用和 Memory Trace。活动轮次期间删除返回 HTTP 409。

## 问答设置与 RAG Trace

单轮问答、检索工作台及多轮问答缺省使用 `assistant.retrieval.default-strategy`。公共配置为 `HYBRID_RRF`，仓库 local 配置为 `VECTOR`。多轮问答可在高级设置选择策略和 Query Rewrite；省略选项时继承服务端配置。Rewrite 默认关闭。轮次受理时保存执行配置，同一轮次 ID 重试沿用首次受理结果。

Query Rewrite 仅改变检索查询。改写历史包含近期已回答轮次及证据不足轮次的问题；生成历史独立筛选近期已回答轮次。首轮无可用历史时跳过改写，改写失败时使用原问题检索。

Retrieval Fallback 默认关闭。只有请求与实际执行均为 `HYBRID_RRF`，且首轮返回证据不足时，才会从同一次发布快照的两路原始候选前五块中去重补充证据（向量最多三块，BM25 最多两块）。预算内有新增证据才追加一次生成，全程最多补偿一次，复用首轮检索和改写结果。补偿回答通过结构和引用校验后交付第二轮。补偿仍拒答或出现已分类的生成、解析、引用失败时保留首轮拒答。取消时以会话取消终态为准。[实验报告](../evaluation/fb-04/README.md)

手动启用时，在 Git 忽略的 `config/application-local.yml` 中设置 `assistant.rag.retrieval-fallback.enabled: true`，以 local Profile 重启。在问答高级设置中显式选择 `HYBRID_RRF`，或将 `assistant.retrieval.default-strategy` 配为 `HYBRID_RRF`，因为仓库 local 配置默认使用 `VECTOR`。十道冻结题的配对实验验证了补偿机制，未观察到正确回答质量提升。

终态助手消息可打开「执行详情」。BASIC 展示阶段、配置和计数；DETAILED 在此基础上显示经脱敏和限长处理的候选与模型快照，可核对实际注入的 Evidence、History 和 Memory。历史 Trace 缺失字段显示「未记录」。回查需要有权访问对应会话和知识库。无快照的消息无法回查 Trace。

## 取消与恢复

同一会话只允许一个活动轮次。同一轮次 ID 和问题的重复提交读取已有状态。页面轮询查询轮次，取消会请求中断处理，再通过服务端状态确认结果。重进页面可读取已保存消息，启动时会收敛上次进程中断留下的活动轮次。生成中断后可重新发起提问。导入恢复独立于对话，Worker 按任务租约与重试规则处理遗留任务。[轮次服务](../src/main/java/com/lnjecit/knowledge/assistant/conversation/service/TurnService.java) · [轮次执行器](../src/main/java/com/lnjecit/knowledge/assistant/conversation/service/TurnExecutor.java) · [导入任务](../src/main/java/com/lnjecit/knowledge/assistant/ingestion/task)

## 长期记忆

记忆总开关按账号保存，新老账号默认关闭。在「记忆」页可手动新增、编辑、启用、停用和删除记忆。每个账号最多保存 50 条（含停用条目），单条正文最多 500 个 Unicode 码点。当前仅支持显式手动管理。

V20 升级关闭已有账号的记忆总开关，保留正文、关键词、单条启停和历史问答快照。历史主题标记为待生成，迁移不调用模型。阅读外发说明后可重新开启。主题语义状态和条目启停分别显示。账号开关和条目均启用时，可恢复待生成、失败或不可用的单条向量，也可手动补齐一批已启用的待生成主题（每次最多 10 条）。重新开启总开关不会自动补齐。模型关闭、未配置或未获线上调用授权时仍可管理记忆，未尝试的生成保持待生成。

同步保存可能等待 Embedding 返回。正文提交成功后，语义失败或状态未确认会单独提示。批量结果显示实际尝试、就绪、失败、跳过、未确认和剩余待生成数量，剩余数量有时无法确认。请求超时或断网时，先刷新核对实际结果，再决定是否手动操作。

实际注入的记忆类型和正文可能发送给 Chat 模型。生成主题向量时，规范化正文与关键词可能发送给 Embedding 模型，输入排除内部 ID 和状态。关闭账号开关后停止发起新的记忆模型调用，已发出的请求可能继续完成。语义召回可能向 Embedding 模型发送当前问题和必要的近期用户问题，输入排除内部元数据。

仅多轮会话问答召回记忆。已启用的主题优先按语义相似度召回。语义不可用时按当前问题匹配关键词，忽略大小写。有效向量低于阈值时不补做关键词匹配。全局记忆按规则选择，默认最多 3 条、300 估算 Token。注入顺序为回答偏好、语义主题、关键词主题和全局背景。默认每轮最多选取 10 条、1,000 估算 Token，生成阶段还会按完整请求 12,000 估算 Token（含 1,024 输出预留）从末尾裁剪记忆。

Memory Trace 记录实际注入的条数及每条记忆的 ID、类型、范围和注入时的正文。成功且可回答的结果可在当轮和历史消息中查看。旧记录仅保留当时写入的条数与元数据。记忆用于个性化，知识库引用与拒答仍以检索证据为准。修改、停用和删除记忆影响后续召回。删除记忆不会清除历史问答中已保存的记忆快照。
