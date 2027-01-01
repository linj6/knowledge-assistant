# M4-R2C · 工程验收裁决

2027-01-01 · add-knowledge-training · feature/p6-knowledge-training · HEAD `d15e336d699c0939604f6869d5c1f5b1a892889a` · 47 文件 SHA-256 `4981f823719f08702d404b86aed9d98d87b36e603dbc723cee7fea647187dc97`。

| 门禁 | 结果 |
| --- | --- |
| CANDIDATE CONSISTENCY | PASS |
| ORIGINAL FINDING | CLOSED |
| M4-R2 ENGINEERING ACCEPTANCE | FAIL |
| EVALUATION OFFLINE | PASS |
| NEW BLOCKING FINDINGS | 2 |
| REQUIRED VERIFICATION GAPS | 0 |
| READY FOR M4-CLOSEOUT | NO |

[独立复审](m4-r2a.md)确认 M4-F01 关闭。新增 M4-R2-F01 降级报告渲染失败和 M4-R2-F02 历史评价缺少执行详情入口，均为 P2 阻塞。[集中验证](m4-r2b.md)中 Maven verify 成功。两项均有复现及明确失败证据，按 Finding 计数。当前候选必需工程验证缺口为 0。修复后仍需独立复审和受影响场景复验。

## 验收覆盖

依据 [Tasks 验收引用](../../openspec/changes/add-knowledge-training/tasks.md)、[Design](../../openspec/changes/add-knowledge-training/design.md) §8.10、§12 及三个 Delta。下列文件名省略 `target/m4r2-` 前缀与 `.log` 后缀。测试方法名指 TrainingPersistenceTests，另列类名时按对应类。工程验证使用确定性输入。

| 编号 | 核对结果与依据 |
| --- | --- |
| AC-01、02、03、04 | GENERAL/LOCAL 创建、结构化计划、编辑与重生成、确认出题。normal、plan、local4，legacyCreateDefaultsReplayAndPlanAfterRestart、generalEditedPlanAndProductionReplanningDeliverOnlyRequiredQuestions。 |
| AC-05、06、07 | 结构化评估、讲解、质疑、继续、新题及追问。follow、restart3、correct2，TrainingAssessmentCandidateTests、TrainingDecisionTests、deliveredHintAndReanswerRetainQualification。 |
| AC-08、09 | local4、stub3、fallback、revoke，证据复用及回查、授权、实际来源、撤权。productLocalInsufficiencyRequiresExplicitPointAuthorizationAndSurvivesRefresh、generalAuthorizationDoesNotTransferToAnotherPointWithTheSameTitle。 |
| AC-10、11、12 | 进度、暂停恢复、刷新、重启和切换。normal、nav、restart2、recover2、R1 Chrome（m4r1-browser.log），pauseWaitsForCancellationAndResumesTheAcceptedAnswer、formalDynamicExecutionSurvivesContainerRestart。 |
| AC-13、14 | restart3、correct2、update，TrainingWeaknessTests、historicalReplacementReusesWeaknessIdentity、historicalReviewProtectsUnrelatedContinuationAndRechecksDependencies。 |
| AC-15、17 | normal、fallback、R1 Chrome、productReportExportReuseAndDeleteKeepIndependentFacts。列表筛选按账号、状态、来源及主题；完成和提前结束、复训和删除。 |
| AC-16、18 | 正常报告、纠正后更新及复制导出通过，降级报告页面失败，F01。 |
| AC-19 | Trace 接口、引用和消费可读。后续操作后历史评价入口缺失，F02。 |
| AC-20 | firstLocalQuestionProtectsMemoryQueryAndDistinguishesStorageFailures、TrainingContextTests、应用日志 memoryEnabled=false，核对只读召回、账号开关及来源范围。 |
| REL-01、02、03 | productHttpCompletesTrainingAndRejectsStaleCommands、competingAdmissionsClassifyRequestTaskAndOwnerConflicts、serializesActiveExecutionsAcrossTasksOfSameOwner、R1 同键并发重放。 |
| REL-04、05、06、07 | timeout、limit、timeout2、limit2、follow、local、local3、fallback。超时和限流保留原答，非法追问拦截，检索故障与资料不足分开。 |
| REL-08、09、10、11 | cancel、recover、recover2、restart2，commitsWorkerStepAndCancellationFencesLateResults、assessmentWorkerExitPreservesAnswerAndConvergesThroughRecovery、formalDynamicExecutionSurvivesContainerRestart。 |
| REL-12、13 | FIX-01 HTTP 和 Chrome、conflict2、budgetGuardsBothLayersUnderContentionAndRejectsMalformedProtocol、formalAssessmentLimitSurvivesRetriesAndAllowsAnExplicitAddition。 |
| REL-14 | 统计保留且 API 可补充，UI 阻塞，F01。 |
| REL-15、16 | correct2、update，historicalReviewCommitsOnlyCompleteOutcomes、historicalReviewProtectsUnrelatedContinuationAndRechecksDependencies、reportingCorrectionMakesOldReportStaleAndBlocksLateDelivery、questioningCancellationTimeoutAndLogicalBudgetExhaustionFenceOldGeneration。 |
| E2E-01、02、03、04 | normal、local4、fallback、restart2 + restart3。正常完成、LOCAL 引用、显式降级、讲解与独立新题验证。 |
| E2E-05、06、07、08 | correct2 + update、restart2 + recover2、nav、R1 提前结束及 normal 复训。 |
| UI-T01、02、03、04、05、06 | normal、local4、plan。创建及确认，直接编辑及 AI 调整，异步评估。 |
| UI-T07、08、09、10 | follow、nav。自然语言讲解无评价，追问失败后局部重试，浏览及切换。 |
| UI-T11、12、13、14 | R1 Chrome 暂停恢复及刷新，client 浏览器桩断连重发和旧响应，当前 API 重放校验。 |
| UI-T15、16、17、18 | conflict2、R1 Chrome 未答 Trace、local4、revoke、normal、fallback。 |
| UI-T19 | 降级报告无法展示补充入口，F01。 |
| UI-T20 | normal、revoke、client 浏览器桩。复制和 Markdown 导出复用已有结果，模型桩记录无额外调用。 |

## 边界与后续

- 原始 L1/L2 逐条追溯 UNVERIFIED。首次 LOCAL 规划 NODE_FAILED 根因 UNVERIFIED，保留历史记录。本轮同一用例和完整 LOCAL 链路通过，历史根因未知单列为限制。
- TR-09 承接样本冻结、独立语义裁决、真实训练及浏览器人工验收、性能成本与上下文对照。TR-10 承接 M5、最终 FULL Review、集中回归、规范一致性及 G4 准备。
- 授权限独立审查、验证及记录。OpenSpec 10/15，8.1、8.2 待验收，G1～G3 APPROVED，G4 NOT STARTED，生产默认 `dynamic-enabled=false`。本轮新增三份审查记录，暂存区为空，未提交或推送。下一步为单独授权修复两项阻塞问题，再按影响范围验证并复审。
