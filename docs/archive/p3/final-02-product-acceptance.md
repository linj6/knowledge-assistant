# P3.5 FINAL-02 真实产品验收清单

分支 `feature/p3-context-engineering`。状态为待用户人工验收。工程验收已记录在提交 `8c979d3919b46184b5f54d02974de7a34783692b`，其父提交为 `80fa4a7c307345aa58cc4164d20033068719658e`。沿用现有提交及标题。 [FINAL-01 与 FINAL-01A](final-01-engineering-acceptance.md) · [P3 实施记录](p3-implementation.md)

## 已有验证

- FINAL-01/01A 已覆盖迁移兼容、Trace 归属和降级、检索默认及显式覆盖、Rewrite 和生成历史筛选、前端测试与构建。执行范围和跳过项沿用工程验收报告。
- Docker Compose 的 PostgreSQL、Redis、Elasticsearch、MinIO 均健康。运行中的 8080 Java 进程带 `spring.profiles.active=local`。5173 前端首页返回 200，5173 转发的知识库 API 在无登录态时返回 401。Node 24.15.0、npm 11.12.1，前端依赖目录存在。
- 配置与代码默认值为 local VECTOR、Final Top-K 5、Evidence 4000 估算 Token、Rewrite 关闭。当前进程已确认选择 local，四项实际生效结果由新轮次和工作台默认模式核验。
- 只读 SQL 确认 `backend-interview-lab` 有 2 个会话、3 条带引用消息，关联 1 条 BASIC 和 2 条 DETAILED Trace。三条历史记录均为 HYBRID_RRF、Final 5、Evidence 4000、`rag-answer-v3`，Rewrite 为 SKIPPED 且旧记录没有跳过原因。History 注入均为 0，Memory 注入分别为 3、3、2，可复用详细记录核对 Memory。数据库共存有 3 条 Memory。历史记录反映各自生成时的参数。

## 人工操作

浏览器控制工具无法连接 Windows 控制管道。请在原浏览器打开 `http://localhost:5173/`，使用已有账号操作。

1. **复用历史记录，无新增问答。** 选中 `backend-interview-lab`，切换两个历史会话并刷新。核对会话、历史问答及引用恢复，点击 Citation 核对文档名、章节、来源和证据。打开一条 BASIC 和一条 DETAILED Trace，对照模式及阶段信息。详细 Trace 展开检索候选及模型请求，核对候选正文和来源、实际注入的 Evidence、非空 Memory，以及 History 为空的真实状态。若账号看不到已有会话，记录所用账号与现象后暂停新问答。
2. **四道核心题，各发送一次。** 前三题各新建独立会话，提交前开启「详细 Trace」。第四题使用已有事务主题会话，提交前同样开启详细 Trace。保持默认设置进行首轮验收。

| 题目 | 核对点 |
| --- | --- |
| MySQL 事务 | 给出事务基本含义和边界，关键主张有证据支持。 |
| MySQL 事务原理 | 解释日志、并发控制与实现机制，核对引用正文与叙述的对应关系。 |
| ACID 四个特性及 InnoDB 实现机制 | 四项逐一覆盖，核对 undo、redo、锁/MVCC 的适用范围及必要条件。 |
| 那它的实现原理是什么？ | 在原事务会话追问。详细 Trace 应显示用于解析指代的非空 History，检查回答延续事务主题。 |

3. **随核心题核对当前配置。** 核对新详细 Trace 的请求与实际检索策略、Final Top-K、Evidence 预算、Rewrite 状态和跳过原因。检索工作台先核对「服务端默认」及四个可选值 VECTOR、BM25、HYBRID_RRF、HYBRID_RERANK。若需确认四种策略实际返回，在同一知识库及同一问题上用一次对比模式，记录实际策略、降级和错误。工作台检索可能触发 Embedding 与 Rerank，按实际需要安排。
4. **补验 Rewrite 与取消。** 默认关闭的样本沿用核心题。开启 Rewrite 需使用本地个人配置 `assistant.rag.query-rewrite.enabled=true` 并重启后端，选有历史的事务会话做一次有指代的追问，核对原问题、生效检索问题、改写状态与生成 History，完成后恢复原设置。取消优先复用历史取消轮，如无样本，再用单独会话发起一轮并在生成中点击取消。刷新及切换回来，确认终态稳定，无重复消息或迟到答案覆盖。取消前可能已发出供应商请求。补验由用户按需操作。

### 逐题记录

记录复核日期、会话与助手消息定位、实际 Prompt 版本和模型、请求及实际策略、Final Top-K、Evidence 预算及实际证据片段定位、History 注入轮数和上下文、Memory 注入条目、Rewrite 状态及原始和生效查询、回答与 Citation、事实和引用核对结果。截断、脱敏、缺项、拒答或降级按实际情况标记。含私人内容的完整截图与原始负载留在本地。

## 已知质量限制

- MySQL 部分题目仍有初召回缺口、事实遗漏或条件误述。追问需要同时核对指代承接和子意图覆盖。以实际证据检查引用支撑范围。
- 历史原始归档缺失，RET-01/02、CTX-03、RET-03/05 及历史 M4 LIVE 完整复算仍受限。共享冻结材料与已完成抽验见工程报告。

## 合并状态

真实登录态下的历史 UI 回查、当前参数的实际生效结果及核心问答仍待验收。当前未确认新的产品功能缺陷。若复现会话恢复失败、授权回查错误或 Trace 展示与已持久化内容不符，记录最短复现路径和对应消息，再定位最小修复。产品验收完成前保留合并待定。
