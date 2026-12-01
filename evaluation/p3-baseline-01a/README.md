# P3.1 BASELINE-01A 审核草案

## 语料身份与发布核验

项目分支 `feature/p3-context-engineering`，代码锚点 `a5f37133f357d47eae15320ae416cb4c3686f4a4`。知识库 `backend-interview-lab`，ID `2127024483081752577`。从来源仓库提交 `ee20bb48ce096ff8804b2f47f1087338fc313429` 逐字节保存五篇 MySQL 原文。路径和原文 SHA-256 在 [gold.json](gold.json) 的 sources 中。区间为 Unicode 码点半开区间，同时保留行号和逐字引文。

使用已运行且健康的 Compose PostgreSQL 与 Elasticsearch 完成只读核验。[发布清单](published-snapshot.json) 记录 18 篇已发布文档、活动版本、来源哈希及切分配置，共 124 个块，PG 与 ES 的块 ID、文档、版本、顺序和正文逐项一致。五篇 Gold 来源共 40 块，Git Commit 和原文 SHA-256 与发布记录一致，已发布正文均等于冻结原文的相应码点切片。全部活动版本使用 FIXED_CODE_POINT v2，800 码点、重叠 120，text-embedding-v4 / 1024 维。实际检索范围为全库 18 篇。

按 `PublishedVersionSnapshot` 的大端编码重算快照哈希为 `72066f15a7f3b6ab8f70da01c3ed37097754da3a59c73ed93f40a96db91e0531`，与三个历史 Trace 一致。后续运行前通过 `PublishedVersionSnapshotService.read` 再核对，并将清单与运行归档共同保存。存在差异时停止并提交审核。

## Gold 草案

[十题逐题 Gold](gold.json) 按 BASELINE-01B 的逐项审核意见定稿，由 [SHA-256](gold.sha256) 锁定。FROZEN 表示区间可供自动评分，未产生独立人工评分。第 1 题补齐 ACID 与隔离级别概览，第 2 题按执行、读写、提交和回滚组织机制，第 3 题把四项事实及区间拆开。第 4 题的具体锁边界列为可选，第 6 题补齐可见性边界和事务 ID 顺序的证据，第 7 题对刷盘条件建立独立限定证据，第 10 题列出事务和锁等待诊断视图。定稿依据是冻结 Git 原文。第 2 题要求逻辑协作，不要求原文缺少的物理写入顺序。

原文能支持 MySQL 8.0 / InnoDB 的机制说明和排查步骤。崩溃恢复篇未做断电实验，长事务和 Purge 段未做专项实验。实际生产实例的阻塞者、锁区间及恢复结果需要实例观测。具体范围边界依赖实际访问路径，不能由 SQL 谓词单独断定。

## 基线与归档

| 项目 | 源码或版本记录 |
| --- | --- |
| 检索策略 | HYBRID_RRF，VECTOR 20，BM25 20，融合 20，RRF K 60，Final 5 |
| 切分 | FIXED_CODE_POINT 800 / overlap 120，仓库配置切分版本 2。活动文档逐项核验待完成 |
| Query Rewrite / History / Memory | 配置默认关闭改写。Runner 走单轮入口，原问题、空 History、空 Memory |
| 模型 | local Profile 指定 text-embedding-v4（1024 维）、qwen-plus、qwen3-rerank。本策略无 Rerank |
| 生成 | rag-answer-v1，温度 0.1，请求估算预算 12,000，输出上限 1,024 |
| Evidence 预算 | ContextProperties 默认估算 4,000 tokens，字符上限 16,000 |

历史三轮 Trace 证实同一快照的 RRF 参数、Context 预算、qwen-plus、请求预算及输出上限与上表一致，改写均为 SKIPPED，History 均为空，各注入 3、3、2 条 Memory，使用 rag-answer-v3。本地配置启用了模型和 Rerank 客户端，基线策略不会调用 Rerank。待跑的单轮基线使用空 Memory，按源码选择 rag-answer-v1。启动应用的实际 Profile、客户端选项和单轮 Prompt 仍须在获授权后的首题核验并脱敏归档。

1. 使用 `P3BaselineRunner.load` 读取冻结题集，按清单核对快照后逐题调用 `capture`，显式传入已核对的快照哈希和模型授权。生成前再次核对检索快照。
2. 用 `resolveCandidates` 按 Trace ID 读取完整候选正文和来源身份。用 `archive` 写入独立文件，建议位于 `target/evaluation/p3-baseline-01a-<run-id>`。详细 Trace、实际 Context 和答案仅保留在本地。有效配置及计费信息由调用方传入，去掉凭据；记录运行 ID、时间、模型版本、状态、实测耗时、调用次数、实际 token 或缺失状态。Trace 记录 Chat 用量及各阶段耗时，Embedding 实际计费数量和 token 需用客户端观测或供应商账单补齐。
3. 使用 `replay` 从两路冻结候选按生产 RRF 规则复算，先对照原始 Final ID 和顺序。复算不得超出各路实际采集的 Top-K。排序采用全候选联合盲审池与 0–3 标签，保留未标注和不可评分状态。Evidence Recall 与 CEC 分别从 Final 和已注入的 Context 计算，来源需先核验内容、索引版本和区间。回答按 M4 人工复核输入计算，保留证据的语义支持、缺项和引用判定。当前尚无已审核标签、回答及线上指标。
4. 按题展示 VECTOR → BM25 → RRF → Final → Context → Answer 的缺口；基线阶段不执行 P3.2 对照矩阵。

每题联合标注池纳入全库候选。其他 13 篇的候选按证据内容标 0–3，可由审阅者为同一必要事实登记等价来源的文档、版本、哈希及区间。当前 Runner 的 Recall/CEC 使用 Gold 固定区间。等价来源在人工语义覆盖表按事实计一次，记录完整、部分或缺失。禁止把等价位置作为额外必需区间加入 ALL 分母。Ranking 使用全池标签，Answer 人工评审可以引用当轮实际注入的任何已核验候选。

同一快照约束由采集和候选解析核验。离线重放、Context 和 Answer 评分入口需由调用方用同一归档绑定题目、快照、候选、答案及人工记录。Answer 仍需映射为 M4 的 DatasetInput、Case 和 Review。Context 分数反映已组装证据，只有生成阶段记录可证明模型实际收到上下文。

## 拟授权的调用量

先跑首题核对快照、Trace、有效 Prompt 和账单，再跑剩下九题。每题最多 1 次查询 Embedding 和 1 次 Chat。全批上限 10 次 Embedding、0 次 Rerank、10 次 Chat、0 次 Rewrite、0 次文档向量化。无自动补跑的预算。证据不足等提前终止可能少于 10 次 Chat。后续 Rerank 另行授权。

按百炼北京按量价格，Embedding 预算以 10 题合计 1,000 输入 tokens 估算，费用约 ¥0.0005。Chat 以估算上限 109,760 输入 tokens 和 10,240 输出 tokens 预留，非思考模式约 ¥0.1083，两项合计约 ¥0.109。若运行时为思考模式，按输出 ¥8/百万 tokens 计，同一用量约 ¥0.170。输入预算来自项目估算器，实际供应商 Token 和账单可能有差异。授权前核对地区、具体模型和模式。 [Embedding 定价](https://help.aliyun.com/zh/model-studio/text-embedding-v4) [Chat 定价](https://help.aliyun.com/zh/model-studio/qwen-plus)

同一查询、模型版本、维度和输入协议可复用已存查询向量。同一发布快照及检索配置可复用候选；同一有效消息、Prompt、预算和模型选项可复用已归档回答及人工判分。Top-K 和 RRF 复算及人工判分不产生模型费用。单轮 Runner 沿用现有 Embedding 服务，复用查询向量需由后续执行入口提供。

## 已知质量问题

- RAG-Q01 核心证据被融合排序及 Final Top-K 截断。
- RAG-Q02 Context 预算导致候选证据未实际注入。
- RAG-Q03 未充分利用部分有效证据。
- RAG-Q04 拒答轮次未进入 History，导致追问主题丢失。保留 TRACE-03A 的多轮记录，本轮空 History 单轮基线无法复现此项。
