# MEM-04B Embedding 实验执行计划

数据冻结标识为 `8fe6811f26d86a79326ccee0bab8c4c146ed5cd98135a9739e2229fdde59e1b5`。执行前重算 [冻结文件](review.md) 的组合哈希。历史组读取 MEM-05A 的 9 条原始记忆和冻结题目的三类 Gold，6 题单独报告。历史样本以当前 Git 基线的 LF 内容摘要 `df2be4f6f74dfc8a5d7a3cf8db0d43ac6ed1d36228266c587b2c40fcfe48cbaf` 核验。历史 README 记录的首次实验摘要不同，历史文件及原始报告照原样保留，离线回放逐题复现其 S0 ID 和顺序。

## 策略及阶段证据

| 策略 | 实现 |
| --- | --- |
| S0 | 按 V1 原问题小写字面匹配，英文逗号拆分关键词并去空白。匹配主题优先、全局随后，组内按时间及 ID 倒序。用 V1 的 10 条、1000 估算 Token 总预算。 |
| S1 | 只用当前问题，按 800 Unicode 码点截断。 |
| S2 | 固定追加至多两条非空且不重复的用户历史，由近到远，在 800 码点内追加完整问题。 |
| S3 | 调用正式 `MemoryQueryBuilder`，仅在条件满足时纳入历史。 |
| S4 | 针对 M14 屏蔽 224 的有效向量，复用 S3 的查询及其余向量。由生产召回使用 CSV 关键词降级。 |

V2 回放用固定内存仓储提供冻结快照和向量资格，以本地 pgvector 的 `1 - (embedding <=> query)` 计算相似度，阈值包含等号，按相似度、时间及 ID 降序。生产 `MemoryRecallService` 执行候选合并、关键词降级、预算选择与最终核对。预算前集合通过无裁剪的生产召回取得，ID 顺序为该回放的注入排序；选择阶段用生产默认预算取得核对后的 ID。快照无并发变更。定向 DatabaseIT 独立验证真实 Mapper 的账号隔离、过滤、阈值和排序。S1/S2 用预先构造的查询向量替换查询 Embedding，保留原问题用于关键词匹配。

注入阶段从生产 `AnswerGenerator` 的 `MemoryTrace` 读取预算裁剪后的实际 ID。离线及 Embedding 实验统一使用空 Evidence、冻结用户历史和固定助手占位文本，Chat 响应来自本地桩。该证据只覆盖固定上下文下的 Prompt 构造及注入。MEM-04C 使用实际冻结 Evidence/History 检查代表场景的注入、回答质量、引用和用量。

三个阶段分别输出逐题候选或注入 ID、主题 ID、计数、估算 Token、分场景汇总和整体汇总。主题 Precision 以 REQUIRED 与 OPTIONAL 命中之和除以返回数，Required Recall 以 REQUIRED 命中除以 REQUIRED 总数。零分母为未定义。业务 F1 在两项均定义时取调和平均，双零记 0。Macro 按各指标的有定义题目等权计算，Micro 先合计计数，并单报完全漏召回、预期空主题的通过数及总数。无关注入比例基于实际注入的全部记忆，含全局和主题。保留 M26 反向对照、M05/M09 与 M22/M30 的集内重复权重及专项分布限制。报告分场景增益与退化，结果适用范围为当前构造样本。

## 请求预算

| 阶段 | 新记忆输入条目 | 记忆批次和请求 | 去重后单条 Query 请求 | 合计请求 |
| --- | ---: | --- | ---: | ---: |
| 调参 12 题 | 24 | 10 + 10 + 4，共 3 次 | 15 | 18 |
| 独立验收 18 题 | 0 | 复用调参语料向量 | 18 | 18 |
| 历史 6 题 | 7 | 单批 7 条，共 1 次 | 6 | 7 |
| S4 M14 | 0 | 复用 | 0 | 0 |
| 合计 | 31 | 4 次 | 39 | 43 |

调参 36 个策略槽按最终 UTF-8 输入字节去重。S1 产生 12 条，S2 增加 3 条，S3 落在前两者的并集内。独立集主对照执行 S0 与正式 S3，S4 对 M14 补做迁移降级。历史组执行 S0/S3。预计发送 70 个 Embedding 输入条目。100 次上限按请求计，成功执行后计划余 57 次，本轮离线阶段实耗 0 次，现余 100 次。Chat、Rerank、LLM Judge 均为 0。

使用项目 DashScope 兼容端点、`text-embedding-v4`、1024 维、FLOAT、30 秒超时、SDK 零重试。复用生产客户端和 `SharedEmbeddingService` 的数量、索引、维度、有限值和非零校验。账本记录每次模型尝试的输入 SHA-256、时间、响应耗时与可取得的 Usage。用 Maven 输出中的生产 Embedding HTTP 传输日志核对 HTTP 调度和响应状态，区分调用尝试、HTTP 调度及供应商收到并计费的请求。实际 Token 以供应商 Usage 为准，缺失时标记未取得。费用按当次供应商适用计费口径核算，并分别记录估算和实付核对状态。

向量、报告、账本和运行输出放在同一 `target/` 实验目录。缓存按精确输入字节 SHA-256 索引，限定同一冻结数据、实验目录及模型配置。调参七个阈值复用同一批向量，独立验收阶段只复用共享记忆向量及精确相同输入，历史按自己的语料运行，S4 复用 M14 输入。结果记录里只保留输入标识及必要指标，凭据经环境变量读取。向量、账本及控制台输出留在本地。

## 执行和冻结

先关闭一切与本实验无关的模型任务。以下 LIVE 命令须在用户授权相应阶段及上限后执行。授权范围包括将上表所列冻结虚构主题正文与关键词、题干及策略限定的近期用户问题发送到配置的 Embedding 端点。凭据从已有的 `DASHSCOPE_API_KEY` 环境变量读取。要求本地已有项目 pin 的 pgvector Docker 镜像。

离线打印请求计划：

```powershell
mvn '-Dtest=MemoryV2EmbeddingExperimentTests#printsRequestPlan' test
```

LIVE 调参，最多 18 次：

```powershell
mvn '-Dtest=MemoryV2EmbeddingExperimentTests#runsExplicitlyAuthorizedPhase' '-Dmemory.eval.phase=tuning' '-Dmemory.eval.live-authorized=tuning' '-Dmemory.eval.output=target/mem-04b-live' test | Tee-Object -FilePath target/mem-04b-tuning.log
```

仅依据调参报告比较 S1～S3 的预算前主题指标及 0.50、0.55、0.60、0.65、0.70、0.75、0.80 七个阈值。记录性能取舍、选择理由和首次结果。S3 是当前正式策略，独立验收入口只接受 S3。若 S1/S2 的结果支持改变正式策略，先报告证据并取得独立实施授权。正式策略和相似度阈值确定后，写入 `target/mem-04b-live/freeze.json`，包含 `datasetSha256`、`tuningReportSha256`、`strategy`（当前只允许 S3）及数值型 `threshold`。调参报告摘要以原始字节计算，冻结后先登记选择理由，再进入独立集。独立集结果用于验收，不回流至调参或 Gold。

LIVE 独立验收含 S4，最多 18 次。核对 D8 的全部主题候选门槛、注入无关比例、正确空主题比例、同义及多轮增益和切题退化。历史组单跑，最多 7 次：

```powershell
mvn '-Dtest=MemoryV2EmbeddingExperimentTests#runsExplicitlyAuthorizedPhase' '-Dmemory.eval.phase=acceptance' '-Dmemory.eval.live-authorized=acceptance' '-Dmemory.eval.output=target/mem-04b-live' test | Tee-Object -FilePath target/mem-04b-acceptance.log
mvn '-Dtest=MemoryV2EmbeddingExperimentTests#runsExplicitlyAuthorizedPhase' '-Dmemory.eval.phase=historical' '-Dmemory.eval.live-authorized=historical' '-Dmemory.eval.output=target/mem-04b-live' test | Tee-Object -FilePath target/mem-04b-historical.log
```

每阶段只在同一实验目录按顺序执行一次。输入或冻结摘要不符、模型配置不符、pgvector 不可用、超预算、HTTP 或响应校验失败时中止。保留首次报告及请求账本，确认已发请求、可能计费和剩余预算后再决定是否需要另行授权恢复。验收未达标保留首次结果，按 D8 提交人工决定。
