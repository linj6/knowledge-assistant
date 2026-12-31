# P6 TR-07 训练统计、任务结束与报告生成验收

2026-12-31，用户确认 TR-07R3 通过，授权 TR-07C 阶段归档、Task 7.1 收尾、提交及功能分支推送。**TR-07 工程验收 PASS，Report Gold OFFLINE PASS。** 四项阻塞性 P2 均已关闭，最终复审无新增 Findings。

## 基线与批准范围

仓库 `linj6/knowledge-assistant`，分支 `feature/p6-knowledge-training`，基线 `be3b8e985f0a8a476b45a2d627559cc3dcaf4158`。依据 [Design](../../openspec/changes/add-knowledge-training/design.md) 与 [Tasks](../../openspec/changes/add-knowledge-training/tasks.md) 验收 `add-knowledge-training` 的 Task 7.1，承接 AC-15/16/18、REL-14/15、INV-10。

TR-07A 只读规划确认 TR-04 已有完成候选和答题处置，TR-05/M2 已有纠正、成果重建与失效治理，TR-06/M3 已有上下文和来源校验。原首报只支持提前结束，受理仅推进业务版本，缺少正常完成复核、固定统计、生产 Reporting 节点及撤权后的安全统计路径。现行契约可覆盖这些缺口，无实质性设计冲突。

规划审查通过后，用户授权 TR-07B 连续实施 B.1 确定性统计、完成范围与成果版本，B.2 生产报告、协议、D3、降级、恢复及 LOCAL 权限，B.3 定向测试、生产链路、4 条 Report Gold 和自检。沿用现有八表、版本化 JSONB、Worker、模型网关、预算账本、Checkpoint 和 Recovery。各轮审查只读，FIX1 获准整改四项 P2，FIX2 限 F02 剩余阻塞和补证。TR-07C 前正式进度保持 9/15。

## 候选与审查历程

按 Git 相对路径的 UTF-8 字节升序，逐项拼接路径、NUL 和文件原始字节的 SHA-256 二进制摘要，再计算汇总 SHA-256。工程范围含生产 Java、Mapper、Prompt、测试、Gold 数据及清单。排除既存规划稿 `docs/tr-05a.2-planning-review.md` 和收尾文档。

| 阶段 | 工程候选 SHA-256 | 结论 |
| --- | --- | --- |
| TR-07B / TR-07R | `c384f68ead1c7a4ff3985ca0bf177c06f9cd24f441163b5f55fd758752cb6eaf` | 9 项修改、7 项新增。B 完成实施自检。R 按 FULL 影响分析深度审查，工程 FAIL，四项 P2 阻塞，Gold 离线通过。 |
| TR-07-FIX1 / TR-07R2 | `36293b26039b1bd6beaca43a60df208bf92c89ae42850708013a82cabbf68853` | 10 项修改、7 项新增。FIX1 整改并补证。R2 关闭 F01、F03、F04，F02 仍 OPEN，工程 FAIL，Gold 离线通过，无新增 Finding。 |
| TR-07-FIX2 / TR-07R3 / TR-07C | `8328b8fae279613eeda7f603fe563c27dbfae0af2cdd8844b478eb36acc614f9` | 10 项修改、7 项新增。FIX2 补齐协议身份。R3 专项复审关闭 F02，沿用 R2 三项关闭结论，工程 PASS，Gold 离线通过。C 复算 17 文件一致。 |

前两轮指纹来自历史交接与复审记录。FIX1 工作区已被 FIX2 接续修改，TR-07C 仅复算最终候选。

## 已验收的生产能力

- **确定性统计。** `TrainingStatisticsService` 按稳定点身份和当前模块归属汇总点、模块和专题。移动保留成果，移除排除，缺失掌握记录按未开始、未评估处理。处理进度、有效覆盖率、目标达成率分别以完成或跳过点数、有有效评价点数、达到目标等级点数除以固定范围总点数，保留分子、分母及五级分布。
- **答题与纠正。** 正式考察按受理执行身份去重。有效评价、无效内容评价、待评估、合法放弃及纠正失效分别计量。合资格辅助回答可计有效，独立正向证据另计。纠正持久化后按有效修订重建成果，排除失效评价及派生结果。
- **结束事务。** NORMAL 重新校验 K5 候选、计划与成果版本、逐点处理状态、待处理事实和完成资格。EARLY_FINISH 关闭合法待答轮次，保留已受理答卷及待评估义务。结束受理在同一事务固定原因和范围、推进成果版本一次、绑定权威统计快照并创建 REPORTING 执行。首报、Task COMPLETED 与 Execution SUCCESS 同事务交付，报告交付本身沿用已固定的成果版本。
- **生产报告。** `TrainingReportingNode` 经 Worker、`TrainingContextBuilder`、模型网关及双层预算执行 `training-report-v1`。Java 持有统计，模型只生成定性分析。结构及引用校验通过后交付 FULL。瞬时失败有限重试，非法结构有限修复。首报在许可的模型故障、预算耗尽或已证明独立的纯统计场景交付确定性 DEGRADED。
- **D3。** REGENERATE_REPORT 要求成果版本一致，SUPPLEMENT_REPORT 要求当前报告为 DEGRADED 且版本一致，二者复核并复用原统计。UPDATE_REPORT 要求旧报告过时，按当前有效成果重算。替换校验旧报告及来源成果版本，失败保留旧报告和过时标记。并行纠正使旧生成结果失去写回资格，Task 保持 COMPLETED。
- **LOCAL。** 权威统计先于输入过滤计算。撤权后保留安全统计，隐藏受限名称、正文和不可分离派生内容，历史统计结构无法确认安全时隐藏。仅服务端已证明独立的纯统计首报可解除 LOCAL 执行依赖，来源模式保持 LOCAL。实际注入、发送、交付及读取均受来源约束。
- **可靠性。** 任务锁、唯一活跃执行、代次、取消、期限、版本及预算守卫覆盖降级和正常交付。Retry 继承原期限、范围及账本。RESTART_FIRST_REPORT 重验原链、固定范围和剩余额度，建立独立预算链并保留累计消费约束。事务故障回滚后可按同一范围重试。

## Finding 整改与关闭依据

### F01 引用身份 · R2 CLOSED

R 的内存验证中，带空白的 `P1 ` 和 ` R1` 经去空格校验后仍以原值存储，精确回查失败。FIX1 在 `TrainingReportCandidate` 按原始 pointKey、revisionId 精确匹配。R2 核对前后空白、未知身份、跨点引用拒绝，以及有限修复后持久化引用与实际有效评价修订一致的生产断言。

### F02 协议、请求身份及快照 · R3 CLOSED

R 复现首报缺版本和统计但保留 statisticsOnly 时误入旧版补算，未知版本 99 及两点明细对应 total=99、coverage=2 的矛盾快照也能通过。提交只比对快照副本，D3 可能继续复用错误数据。FIX1 统一执行、Retry、Restart 和提交的范围校验，按固定计划和有效成果核验完整统计及 D3 复用。R2 确认未知版本、部分缺失、明细与汇总矛盾及版本变化均被拒绝。

R2 在内存中对生产受理的 GENERAL / EARLY_FINISH 首报同时删除 `reportProtocolVersion`、`reportStatistics`、`statisticsOnly`，保留原请求和指纹。剩余结果恰好符合旧结构，现行请求与历史编码相同，scope 错误接受并补算。该剩余边界维持 F02 OPEN。

FIX2 将 `reportProtocolVersion=1` 写入新报告及 Restart 的持久化 REPORT 请求并纳入 `v1:` 指纹。重复受理按相应编码核对完整规范化输入和指纹。Retry 保留原编码，逐级核验父执行、请求、固定范围及预算链，由根请求确定协议。Restart 先校验原链，再以现行协议创建独立链。身份无法证明时拒绝补算。

- 旧版仅支持 EARLY_FINISH，受理时只推进业务版本。独立 PostgreSQL 夹具按基线旧编码、原始指纹和三字段续步构造。只有历史请求身份、固定计划、位置和原成果版本均匹配才允许补算。直接恢复、Retry、Restart 均保留原成果版本 7，身份或版本不匹配时拒绝。
- 现行协议缺任一必需字段均拒绝。三字段同时丢失时，直接恢复、Retry、期限耗尽后的 Restart 及提交均返回 INELIGIBLE。直接提交回滚后无报告，执行暂为 RUNNING，任务为 FINISHING。R3 核对生产 Worker 另起事务写入 FAILED，任务保持 FINISHING，事务故障后同范围重试成功。
- R3 核对独立指纹计算、同键重放复用、异内容冲突、并发 Restart 去重、多级父链损坏拒绝、合法现行执行和 D3 统计复核。原阻塞及验证缺口全部关闭。

### F03 降级权限 · R2 CLOSED

R 确认 LOCAL 输入已发送、知识库仍可访问但依赖文档被删除时，模型失败分支跳过文档复核，固定安全正文仍可能错误交付并完成任务。FIX1 让已准备受限输入的 FULL 和 DEGRADED 均在提交前复核来源。R2 核对文档、版本和片段共享锁持有至提交，PostgreSQL 与本地 HTTP Stub 覆盖撤权叠加截断拒绝交付、来源有效时合法降级和独立纯统计成功。异常、修复失败及预算降级共用守卫。

### F04 薄弱点 · R2 CLOSED

R 确认每点仅选代表性评价时，较早评价留下的 OPEN 或 UNVERIFIED 薄弱点可能遗漏，纠正重算也缺模块及专题汇总。FIX1 从当前有效掌握投影保留稳定身份及 OPEN、UNVERIFIED、RESOLVED 三态，按当前计划汇总。R2 核对跨评价保留、移动和移除、纠正后 UPDATE_REPORT 重算及 LOCAL 撤权隐藏派生内容的断言。

## 验证记录

各轮沿用定向 Surefire 结果、测试断言和生产调用链。PostgreSQL 与本地 HTTP Stub 覆盖交付、非法引用、纠正竞争、撤权、回滚、预算耗尽、取消、换代、重试和重启。下列数字按阶段记录，跨批次重叠用例不累计。

- **TR-07B / R。** 基础 12 项通过。生产批次 6 项中正常完成受理报 INELIGIBLE，Gold 批次 4 项中独立正向计数断言失败。修正候选及旧快照 JSON 整数类型比较和 Gold 夹具空重答 ID。竞争 3 项、故障注入 4 项通过。最终批次 31 通过、1 项旧续步兼容错误，修复后 `reportingRestoresLegacyContinuationButRejectsMissingCurrentSnapshot` 两个参数场景通过。R 复用去重后 32 项通过，含 22 项 PostgreSQL。R 另以只读内存调用复现 F01、F02，以生产分支和数据流确认 F03、F04。
- **FIX1 / R2。** 单元批次 10 项通过。首批 PostgreSQL 18 项中两项夹具错误，纠正竞争等待因 NODE_FAILED 超时，错误目标等级 EXCELLENT 触发数据库约束。修正后路径批次 28 项通过，最终批次 41 项通过。保留前批未受后续修改影响的 ActionMatrix、Context、ReportCandidate 8 项，去重后 49 项通过，含 35 项 PostgreSQL。R2 复用上述证据并补充只读内存复现。
- **FIX2 / R3。** 新增 7 个场景，定向批次 28 项通过，含 26 项 PostgreSQL、请求身份和 Gold 各 1 项，0 失败、0 错误、0 跳过。R3 复用 FIX1 和 FIX2 证据，核对 `TrainingPersistenceTests#reporting*`、`TrainingRequestIdentityTests`、`TrainingGoldTests` 和生产调用链。实施阶段 Spotless 与 Git 空白检查通过。
- **Gold。** [Report Gold](../../evaluation/p6/dataset/report.jsonl) 4/4 离线通过，覆盖正常完成、提前结束与模型失败降级、纠正后重算、LOCAL 撤权。FIX1 补强点级统计、模块归属、处置计数、薄弱点和精确引用断言。TR-07C 核对 Planning 8、Question 12、Intent 20、Assessment 30、Decision 20、Mastery 12、Grounding 10、Report 4，8 份 JSONL 共 116 个唯一 ID，全部原始字节 SHA-256 与[清单](../../evaluation/p6/README.md)一致。

## 收尾与阶段边界

Task 7.1 正式关闭，进度 10/15。G1～G3 APPROVED，G4 NOT STARTED，`assistant.training.dynamic-enabled=false`。TR-07C 复用既有工程及离线证据，仅追加本归档、索引及 Tasks 状态。原始 L1/L2 逐条追溯 **UNVERIFIED**。

Task 8.1 承接公开接口、训练工作台、复制及 Markdown 导出。Task 8.2 承接 M4 FULL Review 和集中回归。TR-09 承接真实模型语义质量、性能成本、最终样本冻结及真实使用验收。TR-08 可在独立授权后启动。
