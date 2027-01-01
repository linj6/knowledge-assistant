# M4-R1-DIAG · 候选与失败归因

2026-12-31 · linj6/knowledge-assistant · `feature/p6-knowledge-training` · `add-knowledge-training`

本轮核对 TR-08B 工作区候选、两轮回归、失败复现及 HTTP 错误映射。依据 [开发规范](../spec-development.md)、[审查规范](../code-review.md)、[TR-08B 交接](../../openspec/changes/add-knowledge-training/tasks.md) 第 1342～1348 行及 [Design](../../openspec/changes/add-knowledge-training/design.md) §8、§12。仅写入本报告和 target 临时验证材料。Task 8.1、8.2 待验收，进度 10/15，G1～G3 APPROVED，G4 NOT STARTED，默认 `dynamic-enabled=false`。

## 候选一致性 · PASS

Base 与 HEAD 均为 `d15e336d699c0939604f6869d5c1f5b1a892889a`。暂存区为空，无删除。Git 状态与 HEAD 差异加未跟踪清单交叉核对，排除 Tasks 交接和既存 `docs/tr-05a.2-planning-review.md` 后为 31 修改、16 新增。完整路径、状态和逐文件 SHA-256 见 `target/m4r1-manifest.txt`。本报告属于本轮新增审查记录，工程指纹排除该路径。

按 Tasks 第 15 行 B.3 规则，将排序后的 Git 相对路径原文（UTF-8、正斜杠）加 NUL 和文件原始字节的 32 字节 SHA-256 依次拼接，再求 SHA-256。两种排序均使用相同的 47 份原始内容。

| 排序键 | 复算结果 |
| --- | --- |
| 忽略 ASCII 大小写，路径原文参与摘要 | TR-08B `4e292d531068706ba009075f36e19153057317955656bc9666c6ce6f8b660014` |
| UTF-8 路径字节升序 | M4 `cece2d4cd300f60600c310eaa6a8baf0f43802c9533ec7d89b360ac83dfd38b7` |

差异仅在 `frontend/src` 下的 `main.ts` 与 `Markdown.vue`，以及 `views/training/training.css` 与七个 `Training*.vue` 的相对顺序。36 份 CRLF、11 份 LF，无混合换行或 UTF-8 BOM。统一 LF 或 CRLF 均无法复现交接值。逐文件摘要与 M4 清单完全一致。后续建议固定 UTF-8 字节排序并同时保留清单。

## 原始回归与定向归因

首轮 `target/m4r1-verify.log` 第 53198～53306 行，1,296 项，2 失败、3 错误、12 跳过。第二轮 `target/m4r1-verify2.log` 第 52315～52539 行，1,296 项，1 失败、5 错误、12 跳过。两轮均止于 Surefire。第二轮原始 XML 和文本已在定向复测前复制到 `target/m4r1-diag-original/`。首轮独立 XML 已被第二轮覆盖，按首轮日志核对。以下行号均指 [TrainingPersistenceTests](../../src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java)，另有说明的除外。

| 场景 | 触发条件、归因及处理 |
| --- | --- |
| 两轮 failure · pauseWaitsForCancellationAndResumesTheAcceptedAnswer，5910 | 暂停后执行仍为 CANCEL_REQUESTED。TrainingCancellation.resumeLocked 第 98～100 行拒绝恢复，TR-08B 将原 IllegalStateException 改为 TrainingAdmission.Rejected(INELIGIBLE)，测试沿用旧类型。**断言过期**。保留拒绝守卫，断言具体原因、暂停状态与原答不变，再验证取消收敛及幂等恢复。 |
| 两轮 error ×2 · assistanceDeliveryAndQualificationFreezeUseCommittedInteractionOrder，203，HINT / COMPLETE_ANSWER | TrainingAdmission.persist 第 516～517 行先记 FREE_TEXT 输入，TrainingExecutionRepository 第 204～219 行及 TrainingExecutionMapper.xml 第 124～142 行写入 events。夹具新增 CHECK 禁止整个 events 键，PostgreSQL 校验已有行时即失败，未执行第 205 行交付。**夹具冲突**。只对目标执行新增 ASSISTANCE 事件注入失败，核对输入保留、辅助交付回滚、资格与交互序号。原第 218 行固定序号也须按实际事件顺序复核。 |
| 第二轮 error · navigationChecksHistoricalScopeAndSourcesBeforeReusingTargets，SAME，13430 → 16351 | 等待时查询 findExecution，MyBatisSystemException 包装 CannotGetJdbcConnection，底层 BindException。**连接环境**。独立复测通过。 |
| 第二轮 error · explicitGeneralAssessmentRecoveryPreservesOriginalLocalFacts，DURING，11874 | 撤销授权后夹具更新截止时间，获取 JDBC 连接失败，底层同为 BindException。**连接环境**。独立复测通过。两例使用第 122 行 DriverManagerDataSource，具体端口占用来源 UNVERIFIED。 |
| 第二轮 error · localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence，9752 | 切换到文档 B 后，draftB 期待 SUCCESS，实际 FAILED / NODE_FAILED，Awaitility 超时。TrainingWorker 第 247～253 行将节点运行时异常归为 NODE_FAILED。日志末次检索结束后缺少该执行的原始异常。**根因 UNVERIFIED**。独立复测通过。若再次出现，采集对应执行的节点、异常类型及脱敏原因，核对来源和预算。 |
| 仅首轮 error · assessmentWorkerExitPreservesAnswerAndConvergesThroughRecovery，DEADLINE，7291 | 夹具两次取 clock_timestamp()，第二次可能晚于第一次，违反 V21 第 162 行 run_deadline_at ≤ deadline_at。**夹具时序**。第二轮及定向复测通过。建议一次取值同时赋给两个字段，保留原约束。 |
| 仅首轮 failure · ConfigurationTests.required，51 | 首轮验证环境将模型密钥设为空字符串，断言要求 null。**环境配置**。第二轮移除变量后通过。 |

第二轮第 11806～11883 行的 KnowledgeAssistantApplicationTests 使用独立容器，随后 HikariPool-18 对该端口持续重连失败。该池与训练用例的直接 JDBC 连接不同。建议核查测试上下文、调度器及容器生命周期，监测连接占用。现有证据不足以把两项 BindException 或 LOCAL 节点失败归因于该池。

最小复测使用隔离 PostgreSQL、项目现有模型及检索桩。Surefire 离线定向 test 仅选中 LOCAL 规划，1/1 通过（`target/m4r1-diag.log`）。参数筛选尝试选中 0 项（`target/m4r1-diag2.log`），随后以 JUnit Platform 6.0.3 按原始调用 ID 执行 SAME、DURING、DEADLINE，3/3 通过（`target/M4Diag.java`、`target/m4r1-diag3.log`）。未改测试或生产代码。两轮重复失败已由源码及原始异常确认，留待整改后复测。

## M4-F01 · P2 阻塞 · 训练业务拒绝被映射成 HTTP 500

**位置及触发**　[TrainingApiErrors](../../src/main/java/com/lnjecit/knowledge/assistant/training/controller/TrainingApiErrors.java#L12) 第 12～38 行与 [ApiExceptionHandler](../../src/main/java/com/lnjecit/knowledge/assistant/infrastructure/web/ApiExceptionHandler.java#L15) 第 15～38 行均未指定优先级。真实应用中全局 Exception 兜底先匹配。已登录的第二账号读取其他账号工作台时，TrainingTaskController 第 71、144 行提取主体并调用 TrainingQueryService 第 307、96 行，TrainingLocalAccess 按 owner 和 task 查不到记录，抛出 NoSuchElementException。同账号跨任务 Trace 由 TrainingQueryService 第 840 行的归属检查拒绝。旧版暂停由 TrainingCancellation 第 117～118 行抛出 STALE_STATE，已完成任务的普通答题由 TrainingCommands 第 100～106 行拒绝。

**证据与影响**　`target/m4r1-browser.log` 第 71～78 行和 `target/m4r1-boot.log` 第 95～111 行的同次请求显示 500 与 API_INTERNAL_ERROR。`target/m4r1-probe.log` 第 6～13、21 行及 `target/m4r1-race.log` 的旧版本新请求均返回 500/50000。预期缺失资源 404，版本冲突 409/40920，操作不合资格 409/40926。已测请求被拒绝，未观察到越权数据交付。前端 http.ts 保留 HTTP 状态和请求 ID，training.ts 第 359～369 行对带幂等键的 500 进入提交未确认状态，TrainingStatus.vue 提示重发，阻断正常冲突处理。违反 Task 8.1 的公开错误契约及 REL-12 的产品反馈要求。

**最小整改**　给训练专用 Advice 显式设置高于全局兜底的优先级，保留控制器作用域及未知异常兜底。用实际应用上下文验证两类 Advice 同时装配时的 404、409、503、请求 ID 与前端反馈。现有第 13756～13796 行 MockMvc 手工注册顺序让专用处理器先匹配，无法覆盖此次生产装配结果。

## 证据复用与剩余门禁

- **可复用**　TR-08B 的 `tr08-final.log` 30 项和 `tr08-effects.log` 28 项按各自场景使用，重叠项不累加。M4 的 typecheck、build、TrainingGoldTests 及 8 份 JSONL 摘要、116 个唯一 ID 有效。真实 Chrome 的 GENERAL 创建、确认、首题、暂停恢复、答题、提前结束、导出以及 HTTP 并发复训和答卷重放可复用。浏览器 Stub 仅支持其交互场景。TR-01～07 历史验收限未受影响的契约及夹具。
- **须复验**　M4-F01、暂停断言和辅助交付夹具整改后复测，核实 LOCAL 节点及连接稳定性。补齐 Failsafe 和正式集中 verify。现存 Failsafe 属于早期候选。12 项跳过涉及历史评估、分块、记忆及专题学习实验，按第二轮日志保留跳过状态。
- **待补联验**　E2E-01 正常结束、02～05 LOCAL 检索与引用、显式降级、动态教学、纠正重建，06 服务重启、07 位置往返、08 浏览器复训。补验失权后的 Evidence、Feedback、Trace、历史、报告、复制和导出，以及异常恢复、旧响应、默认关闭与动态开启的公开入口。
- **UNVERIFIED**　完整差异及受影响调用链的审查闭合、AC-01～20、REL-01～16、E2E-01～08、UI-T01～20 的逐项证据及原始 L1/L2 追溯。本轮未重启 FULL Review、未运行完整 verify、真实模型、外部 MCP 或 TR-09。

## 结论

- CANDIDATE CONSISTENCY: PASS
- FAILURE DIAGNOSIS: INCOMPLETE
- CONFIRMED FINDINGS: 1
- UNRESOLVED ISSUES: 1
- READY FOR M4-FIX-01: YES

未解决问题按首次 LOCAL NODE_FAILED 根因计 1 项。已归因的测试问题、连接环境及未完成验收分别记录。建议 M4-FIX-01 限定于 M4-F01、相关断言和夹具及定向复测，另行授权。M4 工程验收仍为 FAIL，Evaluation OFFLINE 为 PASS。
