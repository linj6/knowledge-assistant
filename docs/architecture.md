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

`StudyWorkflowService` 以任务为单位串联 Planning → Exploring → Outlining → Generating → Validating。Planning 校验知识库归属后生成学习计划。Exploring 再校验归属，复用发布快照检索并给原始 Chunk 分配稳定的任务内 Evidence ID。Outlining 从探索结果中按预算选取证据。Generating 优先保留大纲已引用的全部证据，其余证据按剩余预算选取。Validating 验证生成内容的结构和引用，引用可跨子主题共享，来源元数据由 Java 从实际证据解析。

任务 Context 保存已完成结果、Chat 预算及 Trace。默认 FIXED 路径通常调用 Chat 三次。DYNAMIC 在初始检索后于 Exploring 节点追加受控 Chat 和三个本地知识工具，沿用任务发布快照和证据编号。Validating 在本地运行。空证据、模型失败或非法输出会结束流程，未执行节点标记为 `SKIPPED`。部分有效报告可交付。Task Trace 记录节点状态、模型用量和证据流转，随服务结果返回。测试侧 LIVE Runner 在显式授权后使用独立实验预算，将脱敏请求、原始输出、诊断及报告保存到本地目录。业务入口为 Web「专题学习」及任务 API。

DYNAMIC 在 Exploring 内用 Spring AI ToolCallingManager 执行本地只读工具，支持检索已发布知识、列出已发布文档和分页读取已发布片段。工具响应回注下一轮 Chat。每轮检查调用次数、时间与完整请求预算，动态探索默认最多 5 次 Chat、每批 3 次工具调用、共 10 次工具调用，时限 180 秒。达到限制时可使用已汇聚证据继续 Workflow。

V17 创建任务及结果表，V18 补充表注释，V19 增加来源模式及 V2 证据快照列。正式执行仍限于 LOCAL 并写入 V1。[RS-01 实施与兼容性](archive/p5-rs-01.md)

Redisson 用户锁与数据库活动任务检查约束并发提交。实例内有界队列执行任务，默认 1 个工作线程、8 个排队位置。取消先写数据库，再通过 Redis Pub/Sub 通知执行实例。数据库状态检查和定时扫描负责收敛。最终事务持有任务行锁，原子保存终态和报告、Trace；迟到结果无法交付报告。进程退出遗留任务由超时扫描收敛。

业务 Chat 总预算为 FIXED 120,000、DYNAMIC 200,000 Token；Generating 单请求 80,000，DYNAMIC 探索累计预算 40,000、单请求 24,000，发出请求前计入输出预留。默认排队和执行超时均为 600 秒，单次 Chat 最多 180 秒，取消收敛阈值 180 秒，扫描间隔 60 秒。任务与报告按账号隔离，查看证据时还需通过当前知识库归属和发布版本检查。[P4 最终工程验收](archive/p4.4/p4-final-acceptance.md)

## 长期记忆

Memory 模块保存账号级总开关及手动维护的条目。Conversation 在异步执行时使用提交轮次时确定的服务端用户 ID，按当前问题召回该账号的记忆，并将结果传给 RAG 的生成阶段。知识库检索与引用校验继续使用知识库证据。

生成器按完整请求预算裁剪记忆。有实际注入时使用 Prompt v3，否则按有效历史选择 v1 或 v2。成功且可回答时，Conversation 可随助手消息保存最终注入集合的 Memory Trace，历史接口直接读取消息 JSONB 快照，兼容旧版仅含元数据的记录。V9 创建记忆表及默认关闭的账号开关，V10 增加可空的消息 Trace 字段。
