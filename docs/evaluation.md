# 评估

M4 指标来自当时冻结的候选、Gold 和人工标签。P2.5 的生产切分与导入流程属于后续实现，评估其效果需要针对当前实现重新采样和评测。

P2.5 的 UX-06-04C 真实在线模型人工验收由用户完成，18 项全部通过。随后 UX-06-04D 修复了文档详情返回导航、检索测试返回来源知识库及 Memory Trace 记忆快照展示。后续人工复验只需覆盖这三处。

## 数据集、Gold 与人工确认

检索实验使用同一来源快照的 8 篇文档和 12 道问题，比较固定代码点切分与 Markdown 结构感知切分。必要证据 Gold 以来源文档和原文区间表示，便于在切分改变时比较覆盖。冻结 fixture 保存两种切分 × 三种策略 × 12 题的 72 条检索记录。每题每种切分取三路 Top-5 并集形成候选池，共 24 池、186 条确认标签。候选相关性按 0–3 分级，标注先由 Codex 提议，再经用户重点复核、修订及整体批准。另有逐题的完整、部分、缺失语义覆盖判定。[证据 Gold](evaluation/m4-01-gold-evidence.json) · [相关性标签](evaluation/m4-b03-relevance-judgments.json) · [冻结候选与排名结果](evaluation/m4-b03-frozen-ranking-evaluation.json)

回答 Gold v1 含 12 道可答题和 4 道不可答题，共 45 条必要事实和 1 条可选事实。事实、限定条件与拒答边界经用户整体批准冻结。实际回答另按适切性、事实正确性、完整性、引用有效性和引用语义支持五维评审，再判定整例。适用维度的质量分母只计 PASS 与 FAIL。目前仓库有协议、评分和工作台验证记录，未发布正式回答通过率。[回答 Gold](../src/main/resources/evaluation/answer-evaluation-v1.json) · [回答评审协议](archive/v1-development/engineering/m4-d01-answer-evaluation-protocol.md) · [评分口径](archive/v1-development/engineering/m4-d02-answer-metrics.md)

## 冻结检索结果

Evidence Recall 是逐题必要证据覆盖比例的宏平均，CEC 统计全部必要证据都被覆盖的题目比例。Hit 统计命中任一证据，MRR 衡量首次命中排名，CCR 记录首次完整覆盖所需的排名。Precision 以相关性 ≥ 2 为命中，分母固定为 K。Pooled nDCG 使用同一候选池内的理想排序归一化。语义完整率来自人工判定。

| 切分 | 策略 | Evidence Recall@5 | CEC@5 | MRR@5 | Precision@5 | Pooled nDCG@5 | 语义完整率@5 |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| 固定 | VECTOR | 0.750 | 0.750 | 0.468 | 0.550 | 0.722 | 0.750 |
| 固定 | BM25 | 0.875 | 0.833 | 0.746 | 0.617 | 0.818 | 0.750 |
| 固定 | HYBRID_RRF | 0.833 | 0.833 | 0.662 | 0.650 | 0.846 | 0.750 |
| 结构 | VECTOR | 0.833 | 0.833 | 0.736 | 0.467 | 0.725 | 0.750 |
| 结构 | BM25 | 0.958 | 0.917 | 0.896 | 0.533 | 0.785 | 0.833 |
| 结构 | HYBRID_RRF | 0.917 | 0.917 | 0.875 | 0.567 | 0.842 | 0.833 |

结构切分在这批题目中提高了三种策略的 Evidence Recall@5，但三种策略的 Precision@5 均下降。区间覆盖和人工语义覆盖也可能分离，例如 Q11 的 Gold 区间覆盖完整，人工仍判为部分覆盖。样本量、候选池深度与语料限制了外推范围。冻结实验未覆盖 Rerank、回答质量、延迟或吞吐量。[B04 冻结汇总与逐题分析](archive/v1-development/engineering/m4-b04-retrieval-evaluation-summary.md)

## 复现与验证边界

OFFLINE 复算读取冻结候选、Gold 和标签，模型调用为零。从仓库根目录运行。两个来源仓库的八篇原文已按原始字节放入 [评估语料目录](../evaluation/corpus/README.md)，读取时映射冻结来源路径并校验 SHA-256，复算无需相邻仓库。

```powershell
mvn test "-Dtest=RetrievalMetricsFixtureTests,EvidenceMetricsTests,RankingMetricsTests,FrozenRankingEvaluationTests"
```

冻结测试将结果与归档比较。使用以下入口生成 manifest、检索明细、指标和报告，输出目录为 `target/evaluation/m4-c01-offline-v1`。

```powershell
mvn test-compile org.codehaus.mojo:exec-maven-plugin:3.5.0:java "-Dexec.mainClass=com.lnjecit.knowledge.assistant.evaluation.runner.OfflineEvaluationRunner" "-Dexec.classpathScope=test"
```

输出目录已存在时，可显式追加 `"-Dexec.args=--overwrite"` 重算。

历史 LIVE 联调在另一个真实知识库运行，BM25、VECTOR、HYBRID_RRF 各成功返回 12 题。向量与融合共享 12 次 Query Embedding；未调用 Chat 或 Rerank。该知识库发布快照与冻结 Gold 不匹配，36 条均无可用质量评分，评分分母为 0。历史 LIVE 产物在本机 `target/` 中，未随 Git 提交。重新运行需要可用的已发布索引、适配当前快照的 Gold 和标签，并在调用真实模型前取得授权。当前评估 HTTP 路由被禁用，命令行入口详见历史运行说明。[LIVE Runner](archive/v1-development/engineering/m4-c02-live-runner.md) · [历史联调验收](archive/v1-development/engineering/m4-c03-evaluation-runner-acceptance.md)

## 本机实验原始归档与离线复算

百炼 MCP LIVE Runner 位于 `src/test/java`，使用正式工程的 Spring AI MCP Starter。取得当次费用授权后，在独立进程环境中设置 `DASHSCOPE_API_KEY`、`SPIKE_MCP_SEARCH_ENDPOINT` 和 `SPIKE_MCP_FETCH_ENDPOINT`，从仓库根目录执行。每次使用新的 `mcp-live-*` 输出目录，保护已有实验产物。

```powershell
mvn test-compile org.codehaus.mojo:exec-maven-plugin:3.6.2:java `
  '-Dexec.classpathScope=test' `
  '-Dexec.mainClass=com.lnjecit.knowledge.assistant.evaluation.runner.McpSpikeLiveRunner' `
  '-Dexec.args=--authorize-online-cost --output=.local/evaluation/mcp-live-acceptance-01'
```

入口使用独立的 Spring 上下文，两个百炼连接各进行一次 `2024-11-05` 兼容握手，搜索和读取各最多调用一次。上述命令只验证 MCP 直连。取得包含模型调用的当次授权后，可在 `-Dexec.args` 中追加 `--qwen`，使用新的输出目录，最多执行三轮北京 qwen-plus 非思考 Chat。单次实验的累计输入预算为 18,000 token，输出上限为 1,536 token。超时和结果未知均占用预算，失败后停止。MCP 离线测试使用本地 Stub 和 Mock。[SPIKE-01 预研归档](archive/p5-mcp-spike-report.md)

Runner 的长期原始请求、响应、候选及评分归档放在 Git 忽略的 `.local/evaluation/<实验目录>/`，目录独立于 Maven 构建输出。应用的评估 Run 由 `EvaluationRunStore` 管理，继续保存在 `data/evaluation/`。可重建的 M4 离线构建产物仍使用 `target`。历史报告与冻结 JSON 中的 `target/evaluation` 路径记录原执行位置，恢复备份时保留子目录和文件名，放入新的归档根目录，并依据冻结清单核对哈希。

默认 Maven 回归不启用这些历史复算。恢复所需归档后，在仓库根目录显式执行以下离线命令。

```powershell
mvn -o '-Dtest=P3Ret01Tests' '-Dp3.ret01=true' test
mvn -o '-Dtest=P3Ret02Tests' '-Dp3.ret02=offline' test
mvn -o '-Dtest=LiveEvaluationRunnerTests#historicalArtifactsRetainScoresAndProtocol' '-Dm4.live.replay=true' test
```

- RET-01 和 RET-02 都需要 `p3-baseline-01b/P3-MYSQL-01.json` 至 `P3-MYSQL-10.json`。RET-02 还需要 `p3-ret-02/` 中同名的十份 Rerank 快照。缺档时命令以失败退出并指出缺失路径。成功后各自产出 `replay.json`。
- RET-01／02／03／05 的 `summarize.py` 与 CTX-03 的 `replay.py` 从新归档目录读入原始文件。需要比对冻结结果时，在隔离副本运行，脚本会写出共享结果。CTX-03 首次运行可从现有数据库只读导出已发布 Chunk，此后使用同目录下的缓存。
- M4 LIVE Runner 默认写入 `.local/evaluation/m4-c02-live-v1`。沿用历史命令时，将 `--output` 指向该根目录下独立的 `m4-c02-live-*` 子目录。历史评分复算使用其中的 `m4-c02-live-bm25-v1` 和 `m4-c02-live-vector-rrf-v1`。

## Memory V2 召回诊断

多轮问答按账号开关召回。语义查询在需要上下文时追加近期用户问题，关键词始终匹配原问题。有效向量低于阈值属于正常未命中。语义模型或向量查询出现可降级故障时，可对全部启用的主题使用关键词。已启用条目读取或最终有效性核对发生可识别存储故障时，问答以空记忆继续。初始账号或开关读取失败会使轮次失败，取消沿轮次取消路径处理。

按请求关联 `MEMORY_RECALL` 的选择数量和耗时、`MEMORY_VECTOR_QUERY` 与 `MEMORY_QUERY_EMBEDDING` 的降级日志、`TURN_MEMORY_RECALL_DEGRADED` 的条目读取故障及 `TURN_MEMORY_INJECTION` 的召回和实际注入数量。需要查看候选来源、Embedding 调用耗时或最终核对前后数量时，可在受控环境查看对应阶段的 DEBUG 日志。已交付轮次的 MemoryTrace 记录 Prompt 裁剪后实际注入的记忆快照。RAG Trace 及 trace-context 保持原诊断口径。

确定性召回及故障复查见 [MEM-03 验证记录](../openspec/changes/archive/2026-12-15-enhance-memory-recall/tasks.md#mem-03e-实施与验证记录)。MEM-04 独立集评估中，D8 召回和回答质量门禁均为 FAILED。G4 已接受交付限制。[Memory V2 最终交付](archive/memory-v2-delivery.md)

## P2 长期记忆

MEM-05A 在六道固定样本上得到 Macro Precision 54.17% 和 Macro Recall 90.00%。全局规则和子串匹配会引入无关记忆，关键词未覆盖同义表达时也会漏召回。[离线召回样本与报告](../evaluation/mem-05a/README.md)

MEM-05B 使用冻结证据完成 6 个配对、12 次 Chat。AI 辅助盲评解盲后，无记忆组略优 2 组，基本相当 4 组，有记忆组略优 0 组。相对无记忆组，有记忆组输入 Token 增加 22.60%，总 Token 增加 20.09%。这次小样本未观察到明显回答质量收益，每组每题仅运行一次，无法由此判断统计显著性或真实检索链路表现。[在线执行与盲评结论](../evaluation/mem-05b/online-report.md)

### MEM-05C 工程验收

| 测试套件 | 总数 | 通过 | 失败 | 错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| Java Surefire | 497 | 494 | 0 | 0 | 3 |
| Java Failsafe | 51 | 51 | 0 | 0 | 0 |
| JavaScript | 215 | 215 | 0 | 0 | 0 |
| 合计 | 763 | 760 | 0 | 0 | 3 |

Surefire 的两项分块评估需要本地样本清单，一项历史 LIVE 复算需要本地历史归档，三个条件均未满足。真实供应商测试入口不在默认套件中。默认 `mvn clean verify` 使用 Docker Desktop 验证 Testcontainers 启动路径，以及 Flyway V9、V10 新建与升级。Spotless、前端格式和 Git diff 检查均通过。真实后端的记忆管理、刷新恢复和跨账号隔离也通过浏览器验收。

### 真实在线问答 E2E

2026-11-26，用户通过 IntelliJ IDEA 启动项目，使用 qwen-plus，以同一账号、同一知识库和同一道 MySQL 二级索引问题，在两个独立新会话中分别关闭和开启 Memory。两轮均通过结构化输出解析和引用校验。

| 指标 | Memory OFF | Memory ON |
| --- | ---: | ---: |
| memoryEnabled | false | true |
| enabledCount | 0 | 3 |
| candidateCount | 0 | 3 |
| selectedCount | 0 | 3 |
| injectedCount | 0 | 3 |
| budgetTrimmedCount | 0 | 0 |
| Memory 估算 Token | 0 | 320 |
| Memory Recall 耗时 ms | 2 | 9 |
| Prompt | rag-answer-v1 | rag-answer-v3 |
| 检索策略 | HYBRID_RRF | HYBRID_RRF |
| 检索降级 | false | false |
| Query Rewrite | SKIPPED | SKIPPED |
| Retrieval 耗时 ms | 7614 | 301 |
| Generation 耗时 ms | 4555 | 7020 |
| RAG Overall 耗时 ms | 12208 | 7326 |
| 选中证据数 | 3 | 3 |
| 引用数量 | 2 | 2 |
| 最终状态 | ANSWERED | ANSWERED |

数据库人工检查确认两条助手消息分别落在两个会话，状态均为 ANSWERED。关闭组的 `memory_trace` 为 `injectedCount=0`、`memories=[]`。开启组包含 LEARNING_GOAL、ANSWER_PREFERENCE、BACKGROUND 各一条，记忆 ID 为字符串，Trace 无记忆正文，注入条数与生成日志一致。

用户在浏览器确认实时 Trace 展开后的类型和数量正确，刷新后历史 Trace 恢复，切换两个会话时 Trace 对应各自回答，引用可打开对应的知识证据。本表耗时均为单次观测，仅用于工程验收。表中记忆 Token 是本地估算，MEM-05B 单独记录供应商 Token 和质量盲评。

### 已知局限

- 问答正文的 Markdown 渲染体验仍可改进。
- 部分日志重复输出 `requestId`。
- 关键词召回会误命中，并可能漏掉语义相关的同义表达。
- 小样本 A/B 未观察到明显回答质量收益。

## P3 实验与产品验收

P3 已完成基线、检索、上下文和改写的对照实验。生产继续使用现行单字段 BM25、标准 RRF 和可配置的融合后重排。多字段 BM25-C 保留为后续候选，暂缓生产迁移。加权 RRF、父子分段和 Query Expansion 均未进入生产。 [P3 实施记录](archive/p3/p3-implementation.md) · [RET-06 结项](../evaluation/p3-ret-06c/README.md)

MYSQL-02 的召回与证据覆盖、MYSQL-10 的退化归因、BM25-C 重排端到端质量、独立泛化和人工语义复核仍有限制。缺失历史原始归档的项目保留现有冻结材料和可复算范围。FINAL-02 工程冒烟通过，剩余人工项目经用户确认跳过并保留未验证状态。 [FINAL-02 验收记录](archive/p3/final-02-product-acceptance.md)
