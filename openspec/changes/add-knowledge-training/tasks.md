# Tasks

## 1. M1 · TR-01 领域模型与数据持久化

- [x] 1.1 G3 及实施授权后，落实八表、版本化 JSONB、归属、稳定 key 和历史关系，覆盖创建输入 round-trip、辅助事件及答题快照、正式考察计数、降级授权和内容来源依赖。验证 Flyway 新库和升级、索引及约束。承接 INV-02、03、12。

## 2. M1 · TR-02 状态机与可靠执行

- [x] 2.1 依赖 TR-01。核定预算和守卫，完成三层状态机、持久队列、提交后投递、扫描、取消、固定 deadline + run_version + 有限恢复、Checkpoint。验证幂等、并发、重启、各层预算和轮次追加、确认提交后故障、队列拒绝及迟到写回。承接 REL-01～06、08～13、16，INV-01、04、07～09、11。

### TR-02B.3 实施交接（2026-12-16）

- 授权仅覆盖 2.1 的 TR-02B.3。基线分支 `feature/p6-knowledge-training`，HEAD `cd68a9df3845ef6e84d333fa93b0b6e0393f648e`。保留已验收的 B.1/B.2 未提交候选。G1/G2/G3 APPROVED，G4 NOT STARTED。
- B.3 落实独立 Worker、受保护的 Checkpoint 事务、三类确定性成果提交、固定代次恢复、Redis 取消通知、数据库取消收敛、暂停恢复和续步重试。继续使用八个 Mapper、八个 XML 和六个 Repository，沿用现有迁移和运行事实。
- 候选由 HEAD 相对的 42 个变更及新增工程文件标识，排除 OpenSpec 交接。按 Git 路径排序，依次拼接 UTF-8 路径、NUL 与文件原始字节的 SHA-256 二进制值，汇总 SHA-256 为 `5804aa3721fa1c7ec343b76ba3261f1da1f6e49974841fe908764e84e34501ff`。
- `mvn -DskipFrontend -Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests test` 通过 31 项。最后的恢复差量用同一 Maven test 入口复跑 `pauseWaitsForCancellationAndResumesTheAcceptedAnswer`、`rejectedDispatchRemainsPendingAndScanReoffersIt` 和 `recoversExpiredGenerationOnceAndPreservesLogicalDeadline`，通过 3 项。两次通过运行均为 0 失败、0 错误、0 跳过。使用真实 PostgreSQL，完整定向运行还使用真实 Redis。Spotless、Git 空白检查、OpenSpec Strict Validate 通过。
- 本轮仅做 Apply 自检及定向测试。此前 B.1/B.2 其他回归使用已验收证据。真实模型、全量 Maven verify、前端及 B.4 预算和 LOCAL 竞争联验待对应授权与阶段执行。
- B.4 承接调用前预占与结算、未知消耗、逻辑链预算继承、正式考察位点限额与追加，以及 KnowledgeBase 行锁和来源资格。正式 Worker 装配仍以这些前置条件为门禁。
- TR-02B.3 COMPLETE。READY FOR TR-02B.4 YES。TR-02B.4 APPLY AUTHORIZED NO。正式任务 2.1 未完成，进度 1/15。

### TR-02B.4.1 实施交接（2026-12-16）

- 本轮授权仅覆盖预算核心、预占结算、未知消耗及预算继承。分支 `feature/p6-knowledge-training`，HEAD `cd68a9df3845ef6e84d333fa93b0b6e0393f648e`。保留 B.1～B.3 未提交候选以及此前的 LOCAL 删除查询和 Design 增量。任务 2.1 待完成，进度 1/15，G4 NOT STARTED。
- Task.budget 保存分资源累计额度和用量，Execution.budget 保存逻辑链额度、累计用量及调用状态。剩余值由持久化事实计算。调用记录保存实际输入输出 Token 及费用诊断状态，费用无硬门禁。旧占位预算不可用于调用预占。
- 预占复用 B.3 的 Task → Execution 锁序和 Worker 资格校验，提交后才进入调用 Stub。自动恢复保留账本。旧代次未决调用在后继首次成功预占或维护收尾时保守转为未知。主动重试继承原链和期限，原调用保留原身份，Task 不重复计量。
- HEAD 相对候选共 46 个工程文件，排除 OpenSpec。沿用 B.3 的排序与文件原始字节汇总规则，SHA-256 为 `ff19209b6ce65c14d336e78179f68a936456a6f4b5937e1c20b23c8a8ae916f7`。
- `mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests" test` 最终通过 35 项，0 失败、0 错误、0 跳过，含 4 项新增预算用例。使用真实 PostgreSQL 17.6、Redis 7.4.11 及确定性 Stub。中间回归发现旧 Task 没有未决调用时被预算收尾阻挡，修正后通过同一命令复验。首轮 3 项预算验证包含在最终统计内。Spotless、Git 空白检查及 OpenSpec Strict Validate 通过。
- B.4.2 承接正式考察、明确追加和 LOCAL 全路径行锁协调。B.4.3 承接正式 Worker 接线、Design 剩余同步与整体联验。当前生产 Worker 仍未启用。B.4.2 APPLY AUTHORIZED NO。
- TR-02B.4.1 COMPLETE。READY FOR TR-02B.4.2 YES。

### TR-02B.4.2 实施交接（2026-12-16）

- 授权仅覆盖正式考察额度、明确追加及 LOCAL 行锁协调。分支 `feature/p6-knowledge-training`，HEAD `cd68a9df3845ef6e84d333fa93b0b6e0393f648e`。保留既有候选、删除侧查询和 Design 增量。任务 2.1 待完成，进度 1/15，G4 NOT STARTED。
- 正式答题在 Task 锁内按稳定 point_key 检查历史答题事实与 8 次基础额度。自由文本保留原输入，确定性识别为正式答案后才在受保护的续步事务计量。出题准备和 Questioning 预占复用同一资格规则。
- 追加复用 Task 资源账本与 Mastery 追加字段。同步受理复用 Execution 请求身份，在同一事务写入 SUCCESS 回执，不投递 Worker。资源追加只改 Task 的 added，考察追加不调整资源账本。
- LOCAL 前置锁接入创建、受理、领取、恢复、重试、调用预占及成果提交。专用依赖更新保留历史来源、事件及预算事实。依赖更新返回新执行快照，后续受保护调用和写回应使用该快照。
- HEAD 相对候选共 51 个工程文件，排除 OpenSpec，按 B.3 同一规则计算的 SHA-256 为 `17adc1e588f530216bd2566c1dfc3779980c265ca8651164adb910ac17eb10ec`。
- `mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests,KnowledgeBasePersistenceTests,StudyTaskPersistenceTests,ImportPersistenceTests#manualRetryCompetesWithRetriesAndDeletes" test` 通过 45 项。本轮新增 6 项，使用真实 PostgreSQL 和独立连接锁竞争，取消回归使用真实 Redis。出题前守卫及稳定键追加 SQL 差量复验 `mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#formalAssessmentLimit*+confirmationSurvives*+assessmentCheckpointSurvives*+pauseWaitsForCancellation*+budgetCommitsBeforeSend*" test` 通过 5 项，已包含在上述 45 个独立用例中。两个通过运行均为 0 失败、0 错误、0 跳过。Spotless、Git 空白检查及 OpenSpec Strict Validate 通过。
- B.4.3 承接正式 Worker 装配、Design 剩余同步及整体联验。B.4.3 APPLY AUTHORIZED NO。
- TR-02B.4.2 COMPLETE。READY FOR TR-02B.4.3 YES。

### TR-02B.4.3 实施交接（2026-12-16）

- 本轮授权仅覆盖任务 2.1 的正式执行装配、接线修复、Design 同步与定向联验。基线分支 `feature/p6-knowledge-training`，HEAD `cd68a9df3845ef6e84d333fa93b0b6e0393f648e`。开工前核对的 51 个工程文件及原始字节汇总 SHA-256 与 B.4.2 交接一致。
- Worker 正式容器支持显式 Node 接入。没有合适的 action/current_step 处理器时不领取或换代，维护扫描仍处理过期与取消。正式节点通过受保护上下文执行预算调用、依赖更新及 Checkpoint。生产环境未注册真实训练节点或确定性 Stub。
- LOCAL 依赖修订号隔离往返变化前的旧快照，普通结果与事件补丁不能覆盖。同步追加回执仍不参加续步。确认首题、报告及主动重试的新增执行按数据库约束区分 Task 和 owner 冲突。
- Design 同步 TR-02 D1～D4、E1～E3、已批准配置、请求身份、状态与固定期限守卫，以及启用边界。保留原始 L1/L2 证据缺失项。Main Specs、V1～V22 和 G4 状态保持。
- 最终候选包含 51 个工程文件，排除 OpenSpec，沿用 B.3 汇总规则的 SHA-256 为 `fb23bde6e0eb7e3fbbe27d8856a8d9c1ffab817c2dbcdf3ac11c0170e3741aab`。
- `mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests,AuthMigrationTests,StudyTaskPersistenceTests,MybatisCompatibilityTests,KnowledgeBasePersistenceTests,ImportPersistenceTests#manualRetryCompetesWithRetriesAndDeletes" test` 在最终候选通过 52 项，0 失败、0 错误、0 跳过。各类依次为 42、1、3、2、2、1、1 项，含 2 项新的正式装配验证。使用真实 PostgreSQL 和 Redis，训练节点使用确定性 Stub。未复跑前端、真实模型、完整 Maven verify 或 M1 FULL Review。
- Spotless、Git 空白检查、候选范围自检及 OpenSpec Strict Validate 通过。任务 2.1 实施和定向验收完成，进度 2/15。TR-02B.4.3 COMPLETE，TR-02B.4 COMPLETE，READY FOR TR-02C YES，TR-02C REVIEW AUTHORIZED NO。等待人工授权在新会话开始独立审查。

### TR-02C-FIX 整改交接（2026-12-17）

- 人工授权仅覆盖 TR-02C 的 F1、F2、F3 及定向验证。分支 `feature/p6-knowledge-training`，HEAD `cd68a9df3845ef6e84d333fa93b0b6e0393f648e`。整改前 51 个工程文件的原始字节汇总 SHA-256 与 B.4.3 交接一致，为 `fb23bde6e0eb7e3fbbe27d8856a8d9c1ffab817c2dbcdf3ac11c0170e3741aab`。任务 2.1 保留勾选，进度 2/15，G4 NOT STARTED。
- F1 增加显式 `RESTART_FIRST_REPORT`。在 FINISHING 保留固定报告范围、成果版本、Task 累计消费和旧终态。已终止的首次报告链期限或逻辑报告调用额度耗尽后，校验来源、活跃限制和 Task 剩余额度，再受理独立链。报告、COMPLETED 和 SUCCESS 继续原子提交。已补充 Design 4.4 的实施细则，沿用 training-assessment 的固定统计及单独重试契约。
- F2 在 Task 锁内给新重试统一校验最新真实续步，较新请求即使不可重试也会取代旧请求，额度追加回执不参加选取。原幂等重放优先。
- F3 为 PENDING 和过期 RUNNING 恢复补扫增加按创建时间和 ID 推进的有界游标。扫描快照可跳过不支持的节点，领取仍在事务中复检。到期失败及取消清理由独立候选查询维持。
- 修改 `TrainingReportCheckpoint.java`、`TrainingBudget.java`、`TrainingRetry.java`、`TrainingPendingScan.java`、`TrainingPendingQueue.java`、`TrainingMaintenanceScan.java`、`TrainingDispatch.java`、`TrainingExecutionRepository.java`、`TrainingExecutionMapper.java`、同名 XML、`TrainingPersistenceTests.java`、`design.md`、`tasks.md`。既有 Migration、Main Specs 和 Delta Specs 无整改差异。
- 新增真实 PostgreSQL 回归，覆盖首次报告失败或取消后期限耗尽、报告链资源耗尽、同版本旧自由文本前驱、33 条不支持记录下的真实线程池拒绝和跨批次领取或恢复，以及零 Node 时的终态维护。保留既有报告、重试、取消、预算、LOCAL 源及 Worker 装配测试。
- 整改后完整候选仍为 51 个工程文件，工作区包含 26 个已跟踪修改及 27 个未跟踪文件，暂存区为空。按 B.3 的原始字节规则计算，排除 Design 和 Tasks 后的候选 SHA-256 为 `609d275d5bc2646459d9509d62212d487f80b69b6f84b87e80432460f1bf2726`。
- 定向用例首轮记录 4 通过、1 夹具错误。补齐 F3 夹具后，`mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#expiredFirstReportCanBeExplicitlyRegenerated+retryNeverFallsBackToSupersededFreeText+pendingAndRecoveryScansCrossUnsupportedBatches+terminalMaintenanceConvergesWithoutRegisteredNode" test` 的 Surefire 结果为 6 通过、0 失败、0 错误、0 跳过。未在整改前候选执行失败复现。
- 最终候选执行 `mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests,MybatisCompatibilityTests" test`，52 通过、0 失败、0 错误、0 跳过。依次为 49、1、2 项，使用真实 PostgreSQL、Redis 和确定性 Stub。Auth Migration、Study Persistence、Knowledge Base Persistence、Import 定向竞争共 7 项只沿用 B.4.3 历史证据。
- Spotless Check、全部候选 Git 空白检查、OpenSpec Strict Validate 通过。跳过前端，未执行真实模型、Maven clean、全量 verify 或 M1 FULL Review。前端 EPERM、clean 文件占用仍为既知限制。完整 DEGRADED 报告由 TR-07 交付。
- F1 FIXED。F2 FIXED。F3 FIXED。READY FOR TR-02C RE-REVIEW YES。独立复审待执行。GIT COMMIT AUTHORIZED NO。

### TR-02C-FIX-02 整改交接（2026-12-17）

- 人工授权仅覆盖 F3 的补扫投递拒绝活性及定向验证。F1、F2 沿用独立复审 CLOSED。分支 `feature/p6-knowledge-training`，HEAD `cd68a9df3845ef6e84d333fa93b0b6e0393f648e`。整改前 51 个工程文件，原始字节汇总 SHA-256 为 `609d275d5bc2646459d9509d62212d487f80b69b6f84b87e80432460f1bf2726`。任务 2.1 保留勾选，进度 2/15，G4 NOT STARTED。
- `TrainingDispatch` 区分投递成功、已调度、不支持、不可用、线程池实际拒绝和其他投递异常。PENDING 和遗留恢复扫描遇到实际拒绝时保留排他游标的前一条位置并结束本轮补投，下一轮从数据库重查。受理后投递、事务内领取资格、代次及固定期限沿用既有路径。过期和取消维护在补投之前独立执行。
- 修改 `TrainingDispatch.java`、`TrainingPendingScan.java`、`TrainingMaintenanceScan.java`、`TrainingPersistenceTests.java` 和本交接记录。
- 在修改生产代码前执行 `mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#scanRetriesItsOwnRejectedOfferBeforeWrapping" test`。真实 PostgreSQL 与有界线程池确认两次扫描投递均触发 `RejectedExecutionException`。2 项预期失败、0 错误、0 跳过。补扫下一轮 PENDING 的代次仍为 0，预期为 1。RUNNING 的代次仍为 1，预期为 2。日志为 `target/tr02c-fix-02-before.log`。
- 定向复验执行 `mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#scanRetriesItsOwnRejectedOfferBeforeWrapping+pendingAndRecoveryScansCrossUnsupportedBatches+terminalMaintenanceConvergesWithoutRegisteredNode+productionWorkerWithoutNodeLeavesPendingUnclaimedAndStillExpiresIt+productionWorkerUsesBudgetedCallsAndOnlyClaimsSupportedSteps+rejectedDispatchRemainsPendingAndScanReoffersIt" test`。7 通过、0 失败、0 错误、0 跳过。两条新用例在线程池满载时扫描并核对拒绝日志，释放容量后手动触发下一周期，在游标回绕前取得合法代次。用例也验证满载下的过期及取消维护、旧代次写回隔离和后续候选继续推进。日志为 `target/tr02c-fix-02-targeted.log`。
- 整改后仍为 51 个工程文件，包含已跟踪修改及未跟踪工程文件。工作区共 26 个已跟踪修改及 27 个未跟踪文件，暂存区为空。排除 Design 和 Tasks 后的候选 SHA-256 为 `db54558119b519796887316e6000b18ae33e2c7a943db48321bf1e823087831a`。
- 最终候选执行 `mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests" test`，52 通过、0 失败、0 错误、0 跳过，其中 Training Persistence 51 项、Request Identity 1 项。使用真实 PostgreSQL 和 Redis。定向结果不重复计入。MyBatis Compatibility 2 项及 B.4.3 的 7 项迁移、兼容性和删除竞争证据沿用。日志为 `target/tr02c-fix-02-regression.log`。
- Spotless Check、Git 空白检查、OpenSpec Strict Validate 及候选复核通过。手动触发扫描周期验证重投，使用与默认 5 秒、30 秒节奏相容的剩余时间。跳过前端、真实模型、全量 verify 和 M1 FULL Review。
- F1 CLOSED，F2 CLOSED，F3 FIXED。READY FOR TR-02C SECOND RE-REVIEW YES。独立复审待执行。GIT COMMIT AUTHORIZED NO。

### TR-02D 阶段交付（2026-12-17）

- 交付 V22 用户级活跃 Execution 唯一约束、Task／Turn／Execution 三层及跨层状态守卫、版本化请求指纹与幂等短事务受理。PostgreSQL 持久化 PENDING 队列由独立有界线程池和扫描补偿处理，提供 Worker、Checkpoint / Resume、固定累计期限与运行代次，以及自动恢复、主动重试、取消和暂停。
- 交付 Task 与 Execution 分层预算预占、释放、结算、未知消耗及跨代次和重试继承。按稳定知识点计量正式考察次数，支持明确的幂等追加。LOCAL 运行依赖、知识库前置行锁和删除协调已接入。正式 Worker 基础装配仅领取或换代已注册节点支持的步骤。
- 实施完成六个批次：B.1 状态机与数据库基础，B.2 幂等与异步调度，B.3 Worker 与可靠执行，B.4.1 预算核心，B.4.2 考察额度及 LOCAL，B.4.3 完整接线及整体联验。首次独立 STANDARD Review 确认 P1 一项、P2 两项、P0 和 P3 为零。两轮整改及独立复审后，F1、F2、F3 均 CLOSED，新增 Confirmed Findings 为零，最终 TR-02C PASS。
- F1 允许原首次报告链的固定期限或适用调用额度耗尽后，用户显式发起 `RESTART_FIRST_REPORT`。保留固定报告范围、成果版本、Task 累计资源及未知占额，旧逻辑链期限和终态保持。F2 统一普通恢复、显式重试和显式恢复的最新真实续步守卫，排除同步额度回执，禁止回退到已被取代的旧交互。F3 通过有界游标跨过不支持的记录，线程池拒绝时保留被拒绝候选之前的游标，下轮重查。拒绝不消耗执行代次或恢复次数，过期及取消维护独立执行。
- 最终候选执行 `mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests" test`，51 项持久化测试和 1 项请求身份测试通过，0 失败、0 错误、0 跳过。使用真实 PostgreSQL、Redis 和确定性 Stub。核验后沿用 MyBatis Compatibility 2、Auth Migration 3、Study Persistence 2、Knowledge Base Persistence 1、Import 定向竞争 1。有效证据共 61 项，其中最终候选运行 52 项、历史沿用 9 项。F3 修复前两项真实预期失败，修复后七项定向复验通过，定向结果不重复计入完整回归。第二次独立复审核验源码、日志、Surefire 和候选标识，未再次运行 Maven 测试。
- 生产容器尚无真实 Training 业务 Node，未实现步骤不会被领取或换代。Training HTTP API 尚未开放，真实模型、性能成本及 TR-07 完整 DEGRADED 报告仍待后续交付。测试人工调用生产扫描方法，生产定时器运行时机尚未实测。持续满载或剩余期限不足时可合法超时。Windows 前端 EPERM 和 clean 文件占用仍为已知限制。本阶段跳过前端构建，全量 Maven verify、集中回归和 M1 FULL Review 留至任务 3.2。
- 交付基线为 `cd68a9df3845ef6e84d333fa93b0b6e0393f648e`，功能分支为 `feature/p6-knowledge-training`。独立复审通过的 51 个工程文件按原算法计算的 SHA-256 为 `db54558119b519796887316e6000b18ae33e2c7a943db48321bf1e823087831a`，Design 和 Tasks 不计入工程指纹。TR-02 阶段关闭，任务 2.1 保留勾选，进度 2/15，Change in-progress，G4 NOT STARTED。TR-03 的实施等待单独授权。

## 3. M1 · TR-03 训练计划与首次出题

- [ ] 3.1 依赖 TR-01/02。实现结构化计划、直接编辑、AI 调整、D1 确认、首次合法出题和取消资格。验证输入经创建、读取、重启、重新规划的 round-trip，以及草稿竞争、位置重定位、首题失败后恢复、免重新确认、无占位 Turn、重复恢复仅交付一道、换版后迟到写回和非法输出，准备 Planning/Question 样本。承接 AC-01～04、10、12。
- [ ] 3.2 M1 FULL Review 与集中回归，确认首次交互和恢复一致性。

## 4. M2 · TR-04 回答评估与动态训练

- [ ] 4.1 依赖 TR-03。完成意图、评估、动态决策、提示讲解、追问及历史质疑入口，验证独立与辅助作答、答案复述、讲解后新题、UNKNOWN、跳过及导航恢复，覆盖正式考察计数及其与有效评估的区别，使用结构校验和允许动作测试。准备 Intent、Assessment、Decision Gold。承接 AC-05～07 和 E2E-04。

## 5. M2 · TR-05 知识掌握与薄弱点管理

- [ ] 5.1 依赖 TR-04。实现有效成果计算、薄弱点、历史纠正和成果版本。验证 COMPLETED 纠正、无伪造答题、直接、间接及全部失效、跨点重建、替代、竞态、重复纠正、事务失败回滚及辅助作答的有效证据资格，准备 Mastery Gold。承接 AC-13/14、REL-15、INV-05/06、E2E-05。
- [ ] 5.2 M2 FULL Review 与集中回归，确认纠正后的有效依据、掌握与版本同事务。

## 6. M3 · TR-06 Context Engineering、LOCAL 与 Memory V2

- [ ] 6.1 依赖 TR-02～05。实现稳定历史、压缩、Evidence 复用和回查、删除协调及只读 Memory。验证权限和删除竞态、检索失败、显式降级跨点、换版、重启及撤销，压缩后删除或纠正引起的摘要失效、长历史预算及禁止虚假掌握。准备 Grounding Gold。承接 AC-08/09/11/20、REL-07、E2E-02/03/06。
- [ ] 6.2 M3 FULL Review 与集中回归，包括 Ingestion、Conversation、Study 删除兼容性与 Memory 回归。

## 7. M4 · TR-07 训练统计与报告

- [ ] 7.1 依赖 TR-05/06。实现确定性统计、完成报告及 D3 三路径；验证降级、重试、并行纠正拒绝旧报告、旧报告明确过时、纠正结果持久、不采用失效评估派生结果、统计一致及报告来源权限。准备 Report Gold。承接 AC-15/16/18、REL-14/15、INV-10。

## 8. M4 · TR-08 API 与训练工作台产品化

- [ ] 8.1 依赖 TR-03～07。实现任务列表、工作台、状态和版本、轮询、稳定历史、导出和诊断。验证 Session、CSRF、Result、Request ID、AbortSignal、安全 Markdown、跨用户越权、Feedback、Trace、历史、报告及导出的来源失权行为，COMPLETED 合法纠正及拒绝普通训练，完整产品链路。承接 AC-01～20、E2E-01～08。
- [ ] 8.2 M4 FULL Review 与集中回归，检查 API 到浏览器的状态表达、来源和纠正后报告。

## 9. M5 · TR-09 AI Evaluation 与真实使用验收

- [ ] 9.1 依赖 TR-03～08。冻结 Planning 8、Question 12、Intent 20、Assessment 30、Decision 20、Mastery 12、Grounding 10、Report 4，共 116 样本。离线校验结构、权限、状态、引用、统计及安全硬门禁均 100%。获单独授权后独立裁决 Intent ≥90%、Question ≥90%、Assessment ≥85%、Decision ≥85%、Mastery ≥85%、Grounding ≥90%，保留 Planning 与 Report 的质量评审和逐项证据。
- [ ] 9.2 记录 E2E 全部复现、分层用量及实际和估算费用。使用可比较输入、明确对照条件和结果记录完成三组 Context 专项：最近 N 条历史 vs 知识点相关历史、重复检索 vs Evidence 受控复用、原始历史 vs 原始历史与摘要组合。记录质量、Token、模型及检索调用次数和适用耗时，不另设提升阈值。新增确定性场景随对应任务验证，沿用既有 Gold 分组和 116 样本。真实调用须单独授权，用户亲自完成 MySQL、Spring、TCP 的实际训练和浏览器验收；Mock 或模拟答案不计。验收准备确定 TCP 模式及 LIVE 预算。

## 10. M5 · TR-10 最终工程验收与归档准备

- [ ] 10.1 依赖 TR-01～09。执行 M5 和最终 FULL Review、集中及全量回归，核对 P1～P5、规范一致性及 OpenSpec Validate。报告真实验收记录、未验证事项、已知限制及合并建议，提交人工 G4 审查。

## Workflow follow-up

- G4 及单独授权后执行 Main Spec 同步、归档后复核及 Git 收尾。

## 验收引用

下列冻结条目由各任务承担，完整链路由 TR-09、TR-10 复核。性能数值为目标。查询与模型响应分别统计，普通回答以 1～2 次 Chat 为目标，记录交互、知识点、任务的分层资源预算，并测量长历史裁剪及证据复用。

| 验收编号 | 功能 | 验收要求 |
| --- | --- | --- |
| AC-01 | 创建训练 | 支持 GENERAL、LOCAL 模式及可选训练目标 |
| AC-02 | 生成计划 | 生成结构化模块、知识点、考察目标 |
| AC-03 | 计划确认 | 支持调整、重新生成及用户确认 |
| AC-04 | 动态出题 | 根据知识点、训练目标和难度生成题目 |
| AC-05 | 回答评估 | 输出等级评价及结构化正确、错误和遗漏分析 |
| AC-06 | 交互意图 | 支持回答、提示、讲解、质疑、继续等操作 |
| AC-07 | 动态决策 | 支持追问、重练、难度调整及合法推进 |
| AC-08 | 知识证据 | LOCAL 按需检索、复用及证据回查 |
| AC-09 | 资料不足 | 支持显式 GENERAL 降级、跳过或暂停 |
| AC-10 | 训练进度 | 模块和知识点状态准确更新 |
| AC-11 | 暂停恢复 | 跨天、刷新页面及服务重启后恢复 |
| AC-12 | 位置切换 | 支持切换待训练知识点并保留原进度 |
| AC-13 | 掌握记录 | 根据有效训练证据动态更新 |
| AC-14 | 薄弱点 | 支持待强化、待验证、已解决状态 |
| AC-15 | 训练结束 | 支持正常完成和提前结束 |
| AC-16 | 训练报告 | 确定性统计、定性分析及记录回查 |
| AC-17 | 历史管理 | 查询、筛选、删除及复用计划重新训练 |
| AC-18 | 报告导出 | 支持复制与 Markdown 导出 |
| AC-19 | 执行详情 | 支持查看模型调用、证据、决策及资源消耗 |
| AC-20 | 长期记忆 | 遵守账号开关，按需只读召回 |

| 验收编号 | 异常场景 | 必须满足的行为 |
| --- | --- | --- |
| REL-01 | 重复提交请求 | 不重复提交有效评估 |
| REL-02 | 同任务并发回答 | 仅接受合法状态变更 |
| REL-03 | 不同任务并行 | 状态独立，不相互污染 |
| REL-04 | 模型超时 | 保留用户输入，可重试 |
| REL-05 | 模型限流 | 有限重试，不无限调用 |
| REL-06 | 非法模型输出 | 拦截结果，不错误推进 |
| REL-07 | 检索服务异常 | 不误判为资料不足 |
| REL-08 | 执行期间取消 | 不提交被取消的不完整结果 |
| REL-09 | 取消与成功竞态 | 只产生一个合法终态 |
| REL-10 | 服务异常退出 | 已提交训练成果不丢失 |
| REL-11 | 服务重启恢复 | 遗留执行能够收敛并恢复 |
| REL-12 | 旧页面提交 | 拒绝过期状态变更 |
| REL-13 | 交互预算耗尽 | 停止新增超预算执行 |
| REL-14 | 报告生成失败 | 保留训练成果，可单独重试 |
| REL-15 | 评估纠正 | 基于剩余有效依据重建并排除直接与间接影响，成果和过时标记原子生效 |
| REL-16 | 旧执行结果迟到 | 不覆盖最新训练状态 |

| 编号 | 场景 | 完整链路 |
| --- | --- | --- |
| E2E-01 | GENERAL 完整训练 | 创建 → 确认计划 → 动态出题 → 回答评估 → 完成训练 → 生成报告 |
| E2E-02 | LOCAL 证据训练 | 知识检索 → 证据复用 → 出题 → 有依据的评估 → Evidence 回查 |
| E2E-03 | 资料不足与显式降级 | 检测资料不足 → 用户授权 → GENERAL 降级 → 报告标记来源 |
| E2E-04 | 动态教学与掌握验证 | 回答错误 → 原理讲解 → 新题验证 → 更新知识掌握等级 |
| E2E-05 | 用户质疑与评估纠正 | 质疑原题 → 核查依据 → 修正评估 → 更新掌握记录 |
| E2E-06 | 长期任务恢复 | 训练中断 → 服务重启 → 恢复当前题目 → 继续训练 |
| E2E-07 | 训练位置切换 | 训练知识点 A → 切换至 B → 返回 A → 恢复原题目和进度 |
| E2E-08 | 提前结束与重新训练 | 部分训练 → 提前结束 → 生成报告 → 复用计划创建新任务 |

| 编号 | 模式与专题 | 原始建议训练规模 | 验证要求 |
| --- | --- | --- | --- |
| LIVE-01 | LOCAL：MySQL 事务、MVCC 与锁机制 | 3 个模块、6～10 个知识点、15～25 次正式考察 | 验证本地知识检索、证据复用、复杂场景出题、回答评估和薄弱点识别 |
| LIVE-02 | GENERAL：Spring Bean 生命周期与循环依赖 | 2～3 个模块、5～8 个知识点、10～20 次正式考察 | 验证模型知识训练、原理讲解、用户质疑、动态追问及掌握程度更新 |
| LIVE-03 | 通用场景：计算机网络 TCP 基础与可靠传输 | 1～2 个模块、3～5 个知识点、5～10 次正式考察 | 验证支持其他知识专题，不依赖 Java 后端专用业务逻辑 |

| 操作 | 原始目标 |
| --- | --- |
| 查询任务列表 | P95 ≤500ms |
| 加载训练状态 | P95 ≤1s |
| 接收并持久化用户回答 | P95 ≤1s |
| 恢复已有待回答题目 | P95 ≤1s |
| 生成训练计划 | 30～90 秒内为目标 |
| GENERAL 普通回答评估 | 5～15 秒内为目标 |
| LOCAL 普通回答评估 | 8～20 秒内为目标 |
| 复杂讲解或证据核查 | 30 秒内为目标 |
| 最终训练报告生成 | 30～90 秒内为目标 |
