# M4-FIX-02 · 产品化定向整改

2027-01-01 · add-knowledge-training · Task 8.1、8.2 · 人工授权限 M4-R2-F01、F02 整改与自检。依据 [R2A](m4-r2a.md)、[R2B](m4-r2b.md)、[R2C](m4-r2c.md)、[评价与报告](../../openspec/changes/add-knowledge-training/specs/training-assessment/spec.md)、[执行诊断](../../openspec/changes/add-knowledge-training/specs/training-execution/spec.md)及 Design §8.6～8.9。

## 候选

分支 `feature/p6-knowledge-training`，HEAD `d15e336d699c0939604f6869d5c1f5b1a892889a`。开工时逐项核对 `target/m4r2-manifest.txt`，47 个文件均一致，原始字节汇总为 `4981f823719f08702d404b86aed9d98d87b36e603dbc723cee7fea647187dc97`。

**新候选 SHA-256** `e00f21b6f4559773dc9318340397c445af60620b3eee9533a4754930b01ccc3b`

相对 HEAD 共 48 个工程文件，32 个已跟踪修改、16 个未跟踪新增。相对 R2 变动 7 个文件，其中 TrainingExecutionMapper.java 首次纳入候选，其他 41 个摘要一致。清单 `target/m4fix02-manifest.txt`。沿用 R2 口径，排除 Tasks 交接、既存规划稿及 docs/reviews，按 UTF-8 Git 相对路径字节升序拼接路径、NUL、文件 SHA-256 二进制摘要，再计算 SHA-256。

## F01 · FIXED

TrainingReportingNode 降级内容只有摘要。TrainingQueryService.report 按实际字段投影，原页面对缺失数组读取 length。修改 `frontend/src/training.ts` 的 Report 质量和可选分析字段及 `frontend/src/views/training/TrainingReport.vue` 的标题条件。仅展示实际存在的分析条目，保留摘要、降级原因、固定统计、导出和服务端返回的维护动作。D3、报告版本、统计计算与持久化沿用原实现。

## F02 · FIXED

原历史映射按 Execution.result.events 的交互序号关联。评价由 Turn 修订独立合并，正式答题执行可能没有独立事件。新增 TrainingExecutionMapper.java、TrainingExecutionMapper.xml 和 TrainingExecutionRepository.java 中的 findHistoryExecutions 查询入口，按 owner 与 task 读取交互候选及有明确评价交付标记的执行。原上下文、资格及复核候选查询保持原范围。

TrainingQueryService.events 按轮次和修订匹配 assessedTurnId、assessmentRevisionId，续步继承结果时检查 decisionContinuation.sourceExecutionId。复核替代使用 challengeReview.turnId 与 replacementRevisionId。纯失效保留原评价交付身份，缺少匹配事实时保持空值。Trace 的 LOCAL 引用沿用授权历史投影，避免重复收集评价引用。复用 TrainingHistory.vue 现有执行详情入口。

第七个变更文件为 TrainingPersistenceTests.java，补充降级投影、D3 固定统计、分页、答题与续步恢复、复核及失权断言。

## 定向验证

日志在 `target/`，前缀 `m4fix02-`。后端使用隔离 PostgreSQL 和确定性 HTTP 桩，按 TrainingPersistenceTests 方法定向运行 Maven test。

- `tests.log` 首轮 36 项，33 项通过，3 项因 explicitGeneralAssessmentRecoveryPreservesOriginalLocalFacts 夹具漏注册 TrainingQueryService 报错。修正注册位置，增加 LOCAL 引用和撤权断言。已通过的范围包括 reportingDegradesRepairsAndPreservesStatisticsAcrossD3Updates、historicalReviewCommitsOnlyCompleteOutcomes、realFormalAssemblyClosesDynamicAndRecoveryPaths、productHttpCompletesTrainingAndRejectsStaleCommands、降级、首题来源、报告撤权与纠正。
- `local.log` 复测 explicitGeneralAssessmentRecoveryPreservesOriginalLocalFacts、formalLocalAssessmentUsesActualSourceGuard、reportingLocalRevocationPreservesOnlySafeStatistics，共 21 项通过，零失败、错误及跳过。含前轮 3 个报错用例。两轮覆盖有重叠，分别记录。
- 前端 npm run typecheck、npm run build、Spotless 检查及 git diff --check 通过。Git 提示两个已有工作区文件的换行转换。
- Chrome 使用本次生产构建、真实 Spring Boot、Session、CSRF、隔离 PostgreSQL m4r2、独立 Redis 会话命名空间及本地模型桩。动态训练仅进程级启用。应用与桩已停止。驱动 `browser.mjs` 及同前缀场景脚本。
- `replace.log` 首次打开、刷新和直接进入 DEGRADED 页面均显示摘要、统计、标识及补充入口。导出请求成功。补充失败保留原报告，后续补充成功显示完整分析，固定统计及成果版本一致。报告更新后和刷新后打开原评价 Trace，复核替代后分别打开旧评价和新修订的 Trace。原执行 2138948660134965250，复核执行 2138948762018803713，刷新后仍指向复核执行。
- `retry2.log` 评估重试成功后、提前结束后、纠正失效后，历史卡片均打开实际交付执行 2138948201030643714。首次 `retry.log` 中桩连续两次返回非法评估，第二次重试成功。`degrade.log` 的同会话切换账号等待超时，改用独立 Chrome 会话，`foreign.log` 验证他人历史及 Trace 均返回 404。

## 证据适用性与交接

复用 R2B 集中回归中未受影响的迁移、执行调度、认证基础设施和其他模块证据，以及 R2A 已关闭的原 Finding。R2 的 Maven verify PASS 适用于原候选。上述定向证据覆盖改动后的历史查询、报告展示与诊断入口。Gold、评估协议及运行入口未变，沿用 R2 Evaluation OFFLINE PASS，8 份 JSONL、116 个唯一 ID。原始 L1/L2 逐条追溯和首次 LOCAL 规划历史异常根因仍为 UNVERIFIED。

本轮未重复完整 verify、OFFLINE 或独立审查。OpenSpec 10/15，G1～G3 APPROVED，G4 NOT STARTED，默认 dynamic-enabled=false。暂存区为空，未提交或推送。M4-R3 独立复审应核对新候选、两项阻塞及相关证据，正式验收待后续授权。

M4-FIX-02 IMPLEMENTATION COMPLETE · F01 FIXED · F02 FIXED · TARGETED VERIFICATION PASS · READY FOR M4-R3 YES
