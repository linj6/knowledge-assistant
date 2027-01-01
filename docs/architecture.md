# 当前架构

当前实现是一个 Spring Boot 应用，根包为 `com.lnjecit.knowledge.assistant`。Vue 3 Web UI V2 随 JAR 交付，通过同源 `/api/v1` 调用业务接口。开发时使用 Vite 代理。业务 ID 以字符串传输，写请求携带当前 Session 的 CSRF Token。异步导入 Worker 和会话执行器均在应用进程内。

| Java 包 | 职责 |
| --- | --- |
| `auth`、`knowledge`、`document` | 认证、知识库归属校验、文档及证据查询 |
| `ingestion` | 上传、任务租约与重试、解析切分、向量化、索引验证与发布 |
| `retrieval`、`rag` | 发布快照、策略编排、上下文构建、生成与引用校验 |
| `conversation` | 会话归属、消息持久化、历史选择、轮次调度与取消 |
| `memory` | 账号级记忆管理、按问题召回、注入快照协议 |
| `study` | 专题学习 Workflow、受控动态探索、证据汇聚、结构化大纲和报告、引用校验 |
| `training` | 知识训练计划、异步交互、历史评价与纠正、掌握记录和报告 |
| `evaluation`、`infrastructure` | 评估数据与运行归档，以及数据库、对象存储、模型和 Web 基础设施适配 |

[Java 源码](../src/main/java/com/lnjecit/knowledge/assistant) · [Flyway 迁移](../src/main/resources/db/migration)

| 存储 | 保存内容 |
| --- | --- |
| PostgreSQL / pgvector | 用户、知识库、文档、任务、索引版本、Chunk、向量及会话消息。发布状态以 PostgreSQL 为准 |
| Elasticsearch / IK | Chunk 文本的 BM25 搜索索引 |
| MinIO | 单 Bucket 中的 `staging/` 临时对象和 `originals/` 正式原文件 |
| Redis | Spring Session 登录态 |
| 文件系统 | 评估运行材料，默认位于 `data/evaluation` |

发布前校验负责验证索引完整性。PGVector 校验检查 Chunk 和向量，ES 校验检查索引及 Mapping、Refresh 和分片状态，并完整比较 Chunk 的数量、ID、归属、顺序及正文。关键词检索能力由真实 ES 集成测试验证，检索质量由 [RAG 评估](evaluation.md) 衡量。

## 文档导入与索引发布

```mermaid
flowchart TD
    A["上传与内容去重"] --> B["MinIO 临时对象与正式原文件"]
    B --> C["PostgreSQL 文档与导入任务"]
    C --> D["Worker 读取原文并解析切分"]
    D --> E["Embedding 与 PostgreSQL 写入"]
    E --> F["Elasticsearch 批量索引"]
    F --> G["校验 PostgreSQL 与 Elasticsearch"]
    G --> H["发布索引版本"]
    H --> I["检索读取当前发布快照"]
```

上传和后台建索引分开执行。Worker 领取带租约的任务，按索引版本记录的固定长度或 Markdown 结构感知配置切分，并自动重试可重试故障。最终失败的任务在满足恢复条件时可沿用原版本配置手动重试。索引经过双存储校验才可发布，检索以知识库的已发布文档及版本快照约束候选。对象存储与数据库之间存在失败窗口，上传流程做补偿清理，临时对象由 Bucket 生命周期规则兜底，正式孤儿对象需人工核对。[导入源码](../src/main/java/com/lnjecit/knowledge/assistant/ingestion) · [检索快照](../src/main/java/com/lnjecit/knowledge/assistant/retrieval/snapshot) · [对象存储运维](../infra/minio/README.md)

## 多轮 RAG

```mermaid
flowchart TD
    A["提交问题与轮次 ID"] --> B["持久化用户消息与助手占位"]
    B --> C["异步读取同会话近期已回答轮次"]
    C --> D["可选查询改写"]
    D --> E["检索绑定知识库的发布版本"]
    E --> F["构建证据上下文并生成回答"]
    F --> G["校验引用并保存轮次结果"]
    G --> H["浏览器轮询并展示结果"]
```

查询改写默认关闭。Rewrite History 和 Generation History 分别选取并限额。证据不足的历史轮次仅向改写提供用户问题，生成与 Memory 召回仍使用当前原问题。引用由本轮实际注入的检索证据约束。轮次和引用落在 PostgreSQL，登录态落在 Redis。知识库、文档与会话使用逻辑删除，业务查询按归属和有效状态限制访问。会话历史可按知识库与标题筛选，生成中可请求取消并轮询确认终态。[会话执行器](../src/main/java/com/lnjecit/knowledge/assistant/conversation/service/TurnExecutor.java) · [RAG 源码](../src/main/java/com/lnjecit/knowledge/assistant/rag)

### RAG Trace

RAG 层采集 Query、Retrieval、Context、Generation、Validation 和 Overall 六阶段。Conversation 层在轮次受理时解析请求配置，终态落库后独立尝试写入 Trace。Flyway V16 新增以助手消息为主键的 JSONB 快照表。回查先校验会话与知识库归属，再按会话和助手消息读取；旧数据无需补填。Trace 写入失败保持问答终态，故障或短暂写入窗口可能出现无快照的终态消息。

## 专题学习 Workflow

`StudyWorkflowService` 以任务为单位串联 Planning → Exploring → Outlining → Generating → Validating。Planning 生成学习计划，LOCAL/HYBRID 在生成前校验知识库归属。Exploring 对本地来源再次校验归属，复用发布快照检索，并为收集到的证据分配任务内 Evidence ID。Outlining 从探索结果中按预算选取证据。Generating 优先保留大纲已引用的全部证据，其余证据按剩余预算选取。Validating 验证生成内容的结构和引用，引用可跨子主题共享，来源元数据由 Java 从实际证据解析。

任务 Context 保存已完成结果、Chat 预算及 Trace。LOCAL 默认使用 FIXED，通常调用 Chat 三次。Validating 在本地运行。空证据、模型失败或非法输出会结束流程，未执行节点标记为 `SKIPPED`。部分有效报告可交付。Task Trace 记录节点状态、模型用量和证据流转，随服务结果返回。测试侧 LIVE Runner 在显式授权后使用独立实验预算，将脱敏请求、原始输出、诊断及报告保存到本地目录。业务入口为 Web「专题学习」及任务 API。

DYNAMIC 在 Exploring 内按来源模式装配工具，并用 Spring AI ToolCallingManager 执行：

| 模式 | 本地初始检索 | 动态探索可用工具 |
| --- | --- | --- |
| LOCAL/DYNAMIC | 先基于知识库发布快照检索 | `searchKnowledge`、`listDocuments`、`readDocumentChunks` |
| WEB/DYNAMIC | 无需知识库，跳过本地初始检索 | `searchWeb`、`fetchWebPage` |
| HYBRID/DYNAMIC | 先基于知识库发布快照检索 | `searchKnowledge`、`listDocuments`、`readDocumentChunks`、`searchAuthorizedWeb`、`fetchWebPage` |

本地工具沿用任务发布快照，初始检索和工具结果共用任务内 Evidence ID。HYBRID 的外部搜索由 Planning 生成并经服务端校验的任务内授权查询驱动。Exploring 调用 `searchAuthorizedWeb` 时提交查询 ID，由服务端解析成授权搜索词。[RS-04 来源与工具矩阵](archive/p5-rs-04.md)

工具响应回注下一轮 Chat。每轮检查调用次数、时间与完整请求预算，动态探索默认最多 5 次 Chat、每批 3 次工具调用、共 10 次工具调用，时限 180 秒。达到限制时可使用已汇聚证据继续 Workflow。

V17 创建任务及结果表，V18 补充表注释，V19 增加来源模式及 V2 证据快照列。LOCAL 写入 V1，已确认外发且工具装配完整的 WEB/HYBRID 可通过任务 API 提交并写入 V2。[RS-01 实施与兼容性](archive/p5-rs-01.md)

Redisson 用户锁与数据库活动任务检查约束并发提交。实例内有界队列执行任务，默认 1 个工作线程、8 个排队位置。取消先写数据库，再通过 Redis Pub/Sub 通知执行实例。数据库状态检查和定时扫描负责收敛。最终事务持有任务行锁，原子保存终态和报告、Trace；迟到结果无法交付报告。进程退出遗留任务由超时扫描收敛。

业务 Chat 总预算为 FIXED 120,000、DYNAMIC 200,000 Token；Generating 单请求 80,000，DYNAMIC 探索累计预算 40,000、单请求 24,000，发出请求前计入输出预留。默认排队和执行超时均为 600 秒，单次 Chat 最多 180 秒，取消收敛阈值 180 秒，扫描间隔 60 秒。任务与报告按账号隔离，查看 LOCAL 正文时还需通过当前知识库归属和发布版本检查。[P4 最终工程验收](archive/p4.4/p4-final-acceptance.md)

## 专题学习任务 API（RS-06）

以下路径以 `/api/v1/study/tasks` 为根，按登录账号隔离。成功响应为 `{"code":0,"message":"成功","data":…,"requestId":"…"}`。错误响应沿用该信封，`code` 是数值业务码，`data` 为空。下文报告、证据与 Trace 示例展示 `data`，部分字段按段落说明节选。

### 创建与重新研究

`POST /api/v1/study/tasks` 接收 JSON。三种请求示例依次为旧 LOCAL、WEB 和 HYBRID。

```json
{"topic":"Java 并发","knowledgeBaseId":"42"}
```
```json
{"topic":"公开 Java 文档","sourceMode":"WEB","webEgressConfirmed":true}
```
```json
{"topic":"Java 并发","learningGoal":"核对内部笔记与公开资料","knowledgeBaseId":"42","sourceMode":"HYBRID","explorationMode":"DYNAMIC","webEgressConfirmed":true}
```

| sourceMode | 省略或传 null 的 explorationMode | 允许的 explorationMode | knowledgeBaseId | webEgressConfirmed |
| --- | --- | --- | --- | --- |
| LOCAL（sourceMode 缺省或 null） | FIXED | FIXED、DYNAMIC | 必填，当前账号拥有的正 ID | 可省略 |
| WEB | DYNAMIC | DYNAMIC | 省略或 null | 必须为 JSON 布尔值 true |
| HYBRID | DYNAMIC | DYNAMIC | 必填，当前账号拥有的正 ID | 必须为 JSON 布尔值 true |

`topic` 必填且非空白，最多 200 个 Unicode 码点。`learningGoal` 可省略或传 null，提供时须非空白且最多 1000 个码点。重新研究使用同一个 POST，提交新任务所需的输入并获得新 ID。WEB/HYBRID 的确认来自本次请求，HYBRID 按本次提交时的知识库归属校验。

创建返回 HTTP 201 和 `Location: /api/v1/study/tasks/107`。WEB 的任务对象示例：

```json
{
  "id":"107","knowledgeBaseId":null,"knowledgeBaseName":null,
  "topic":"Offline WEB closure","learningGoal":null,
  "sourceMode":"WEB","explorationMode":"DYNAMIC","status":"PENDING",
  "currentStage":null,"progress":{},"errorCode":null,"errorMessage":null,
  "createdAt":"2026-12-10T07:30:00Z","startedAt":null,"completedAt":null,
  "cancelRequestedAt":null,"updatedAt":"2026-12-10T07:30:00Z"
}
```

任务 ID、知识库 ID 和报告或正文中的文档、索引版本、Chunk 定位 ID 在现行响应中均为十进制 JSON 字符串。前端应保留字符串精度。Evidence ID 是任务内字符串（如 `E1`）。`sourceStart`、`sourceEnd` 是 JSON 数值。WEB 的库 ID 和库名称可空，LOCAL/HYBRID 的任务库名称是创建时的快照。

### 历史、状态、取消与删除

- `GET /api/v1/study/tasks?keyword=closure&sourceMode=WEB&status=SUCCESS&page=1&pageSize=1` 按当前账号查询，支持 `keyword`（主题中不区分大小写的字面子串）、`knowledgeBaseId`、`status`、`sourceMode` 组合筛选。按创建时间和 ID 倒序，`page` 从 1 起，默认 1。`pageSize` 默认 20，范围 1–100。`data` 形如 `{"items":[…],"page":1,"pageSize":1,"total":"1"}`，每项为任务对象。
- `GET /api/v1/study/tasks/{id}` 返回任务对象。活动状态为 `PENDING`、`RUNNING`、`CANCEL_REQUESTED`，终态为 `SUCCESS`、`PARTIAL`、`INSUFFICIENT_EVIDENCE`、`FAILED`、`CANCELLED`。使用 `currentStage` 和 `progress` 展示进度。后者按 `PLANNING`、`EXPLORING`、`OUTLINING`、`GENERATING`、`VALIDATING` 保存已记录的节点状态和可用的时间字段，初始为 `{}`，跳过节点可只有 `status: "SKIPPED"`。任务失败时读取 `errorCode` 和 `errorMessage`。
- `POST /api/v1/study/tasks/{id}/cancel` 返回 HTTP 200 和任务对象。PENDING 直接变为 CANCELLED，RUNNING 可先返回 CANCEL_REQUESTED，再通过详情查询终态。重复请求返回当前状态，终态保持原状态。
- `DELETE /api/v1/study/tasks/{id}` 仅允许删除当前账号的终态任务，返回 HTTP 200，`data` 为空。任务及结果一并删除，后续详情、报告、Trace 和 Evidence 均返回 40404。

### 报告、Trace 和 Evidence

`GET /api/v1/study/tasks/{id}/report` 在 SUCCESS 或 PARTIAL 且已有报告时返回数据。现行 LOCAL 使用 V1，WEB/HYBRID 使用 V2，两者均为 `{content,sources}`，HTTP 层没有 `schemaVersion` 字段。`content` 包含 `overview`、`topics`、`details`、`relationships`、`learningOrder` 和 `gaps`。V1 直接返回保存的报告 JSON，早期历史行沿用原形状（例如 `{"sections":[]}`）。现行 LOCAL 的 V1 Sources 已带 `source:"LOCAL_KNOWLEDGE"`，历史 V1 原样返回，读取时应容许来源字段缺失。

V1 LOCAL Source 和 V2 WEB Source 的示例：

```json
{"evidenceId":"E1","source":"LOCAL_KNOWLEDGE","knowledgeBaseId":"42","documentId":"71","indexVersionId":"81","chunkId":"91","headingPath":"并发","sourceStart":0,"sourceEnd":12}
```
```json
{"evidenceId":"E1","source":"WEB","web":{"requestedUrl":"https://example.org/one","title":"title","fetchedAt":"1970-01-01T00:00:00Z","contentSha256":"79a1c54590fef36f16ca049ac22f4cc08307cd1db4dd8d40048cab9d8ed46241","completeness":"UNKNOWN"}}
```

V2 的 `sources` 仅投影已引用条目。LOCAL_KNOWLEDGE 条目使用平铺定位字段，WEB 条目使用嵌套的 `web` 元数据。`completeness` 为 `UNKNOWN` 或 `TRUNCATED_BY_APPLICATION`。

`GET /api/v1/study/tasks/{id}/trace` 返回已保存的诊断，包括 `nodes`、模型调用用量和可用的规划、探索、大纲、验证结果。响应片段为 `{"elapsedMillis":"120","nodes":[{"stage":"PLANNING","status":"SUCCESS","elapsedMillis":"12","chatCalls":[]}]}`。失败或取消后已有 Trace 仍可读。多来源 Trace 的工具自由本地检索仅保留诊断及命中引用，WEB 正文从 Evidence 接口读取。

`GET /api/v1/study/tasks/{id}/evidence/{evidenceId}` 要求报告可交付且证据已被报告引用。LOCAL 正文响应已带来源标识，定位字段与正文平铺。示例：

```json
{"source":"LOCAL_KNOWLEDGE","chunkId":"91","documentId":"71","indexVersionId":"81","filename":"notes.md","headingPath":"并发","content":"已发布版本的正文","sourceStart":0,"sourceEnd":12}
```

WEB 响应为 `{"source":"WEB","evidenceId":"E1","content":"网页快照正文","web":{…}}`，`web` 字段与报告中的同名元数据结构一致。回查读取任务持久化快照，无额外 Fetch。HYBRID 的库被删除或账号失去库访问权后，任务所有者仍可读取已交付报告、已有 Trace 和所引用的 WEB 快照。LOCAL 正文每次读取都校验当前库归属及引用所指的已发布版本和 Chunk。

### 业务错误

| HTTP | code | 触发条件 |
| --- | --- | --- |
| 400 | 40000 | 输入、枚举、分页或 ID 不合法，来源与探索模式或库参数组合非法，WEB/HYBRID 本次未明确确认外发 |
| 404 | 40401 | 创建所需的库或 LOCAL 正文所需的库不存在、已删除或不属于当前账号 |
| 404 | 40404 | 专题任务不存在或不属于当前账号 |
| 404 | 40405 | 报告尚不可用，或任务状态不可交付。报告和 Evidence 均使用此码 |
| 404 | 40406 | 尚无可读 Trace |
| 404 | 40400 | Evidence 未被引用，或 LOCAL 定位对应的发布版本、文档、Chunk 不可读 |
| 409 | 40912 | 当前账号已有活动专题任务，或尝试删除活动任务 |
| 409 | 40913 | 同账号提交锁繁忙 |
| 503 | 50301 | 提交锁基础设施不可用或等待被中断 |
| 503 | 50302 | WEB/HYBRID 提交时本地网页工具装配不完整，创建被拒绝 |

50302 的装配检查只判断本地工具是否可用，发生在写任务前，也早于库归属查询。执行期工具不可用或调用失败应通过已创建任务的状态和 Trace 处理。例如执行环节发现工具不可用时可得到 `FAILED`、`errorCode: "STUDY_WEB_UNAVAILABLE"`，详情查询仍返回 HTTP 200。

## 知识训练工作台

Vue 工作台通过 `/api/v1/training/tasks` 访问训练任务。服务端从 Session 确定账号，写请求校验 CSRF 和状态版本，异步操作按请求标识去重。训练任务、计划、轮次、执行、掌握记录和报告保存在 PostgreSQL。Worker 处理持久化执行，页面轮询当前状态，服务重启后按已提交进度恢复。

LOCAL 模式按当前权限读取知识库证据，资料不足时可对当前知识点显式授权使用通用知识。历史评价按轮次和修订定位实际交付执行，来源失权后隐藏受限内容。报告复制和 Markdown 导出重新校验来源与版本。动态训练开关 `assistant.training.dynamic-enabled` 默认关闭。[M4 工程验收](archive/p6-m4-acceptance.md)

## 长期记忆

Memory 模块保存账号级总开关及手动维护的条目。Conversation 在异步执行时使用提交轮次时确定的服务端用户 ID，使用全局规则和主题语义召回，仅在主题语义不可用时按原问题匹配关键词，并将结果传给 RAG 生成阶段。语义查询可按需带入最近两条有效用户问题。知识库检索与引用校验继续使用知识库证据。

生成器按完整请求预算裁剪记忆。有实际注入时使用 Prompt v3，否则按有效历史选择 v1 或 v2。成功且可回答时，Conversation 可随助手消息保存最终注入集合的 Memory Trace，历史接口直接读取消息 JSONB 快照，兼容旧版仅含元数据的记录。V9 创建记忆表及默认关闭的账号开关，V10 增加可空的消息 Trace 字段。

V20 增加主题向量、语义状态与代次，保留原有记忆及历史快照，重置已有账号总开关为关闭。条目业务写入先提交，向量结果按账号、条目及代次条件写回。用户可按需触发单条恢复和待生成批量补齐。旧应用写入与 V20 不兼容，回退须配对恢复旧应用与升级前数据库备份。[Memory V2 最终交付](archive/memory-v2-delivery.md)
