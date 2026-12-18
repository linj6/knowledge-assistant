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

- [x] 3.1 依赖 TR-01/02。实现结构化计划、直接编辑、AI 调整、D1 确认、首次合法出题和取消资格。验证输入经创建、读取、重启、重新规划的 round-trip，以及草稿竞争、位置重定位、首题失败后恢复、免重新确认、无占位 Turn、重复恢复仅交付一道、换版后迟到写回和非法输出，准备 Planning/Question 样本。承接 AC-01～04、10、12。
- [ ] 3.2 M1 FULL Review 与集中回归，确认首次交互和恢复一致性。

### TR-03B.1 · GENERAL Planning 交接

- 授权只覆盖任务 3.1 的 B.1。基线 `feature/p6-knowledge-training`、`8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。实施沿用已批准 Design §10，Design 保持开工时新增 117 行的候选。3.1 未勾选，进度 2/15，G4 NOT STARTED。
- 正式入口 `TrainingAdmission.createGeneral` 限 GENERAL。创建字段规范化后参与指纹、Task 和初始执行输入，同键重放及活跃限制沿用原事务。底层 LOCAL 受理与删除协调保留。正式 Planning Node 只支持 GENERAL 的 `GENERATE_PLAN / GENERATE_PLAN`，Worker 领取和换代使用同一来源门控。主动重试从创建执行读回持久输入，不使用重试命令冒充业务输入。
- 模型经 ExecutionContext.call → TrainingBudgetedCall → TrainingCallBudget 预占、结算。复用 ModelConfiguration 的 Spring AI ChatModel 和取消链。受保护请求使用作用于实际 HTTP 的剩余 permit 时限，禁用重定向和底层隐式重试，并在网络边界限定一次尝试。调用已知用量据实结算，明确未发送释放，其他未知消费保守占额。瞬时重试和结构修复各一次，继续依原逻辑链的持久调用记录校验。
- Planning v1 严格解析及校验通过后，由统一 Checkpoint 写 version=1、revision=0 的 DRAFT 计划树、稳定键、顺序、PLAN_REVIEW、成功结果和交互事件。状态推进使用只允许当前合法 Planning Execution 的检查，最终 CAS 失败连同事件及序号一起回滚。首次确认和 Turn 交付留给后续批次。
- 最终定向命令 `mvn.cmd -B -DskipFrontend spotless:apply "-Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests,TrainingPlanCandidateTests,TrainingModelTransportTests,ModelCapabilityTests,ModelCancellationTests,StudyChatBudgetTests" test`。97 通过、0 失败、0 错误、0 跳过，其中 TrainingPersistenceTests 52 项。 使用真实 PostgreSQL 17.6 和适用的 Redis Testcontainers 及本地确定性 HTTP Stub。早期并行 Maven 写同一 target 导致测试编译中断，随后串行重跑。开发联验发现通用 Task 状态转换拒绝持有 RUNNING 执行时推进，已改用受 Checkpoint 约束的专用 CAS 并复验。
- Spotless apply/check、完整候选范围检查、Git 空白检查、OpenSpec Strict Validate 及状态核对均已执行。未运行真实模型、前端构建、Maven clean 或全量 verify，既有 Windows 前端 EPERM 和 clean 文件占用限制未复验。未进行 TR-03C/M1 审查或 Git 提交。
- 完整工程候选 18 个文件。按 Git 路径排序，将 UTF-8 路径、NUL、各文件原始字节的 SHA-256 二进制值依次拼接后计算汇总 SHA-256，为 `96331798c3f11a827f7027631bf3f6935e766aabb4a23bfc2923100820f7c1c8`。以下清单包含相对 HEAD 的已跟踪和未跟踪工程文件。Design 与本 Tasks 记录属于正式 Artifact，临时 Maven 日志与 Surefire 输出均排除。

- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`

- 下一批次为 TR-03B.1 LOCAL，承接通用检索控制、实际 Embedding/Rerank 计量和最小 LOCAL Planning 上下文。单独授权后实施。B.2 承接原链耗尽后的 REGENERATE_PLAN、草稿及首次确认。

### TR-03B.1 LOCAL · 受保护检索与 LOCAL Planning 交接

- 授权限于任务 3.1 的 B.1 LOCAL。基线为 `feature/p6-knowledge-training`、`8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。开工时核对上一批 18 个工程文件及汇总 SHA-256 `96331798c3f11a827f7027631bf3f6935e766aabb4a23bfc2923100820f7c1c8`。保留 B.1 交接和已批准 Design §10，3.1 未勾选，进度 2/15，G4 NOT STARTED。
- 共用 `AiCallControl.Scope` 仅覆盖同步检索请求并恢复调用者作用域，Retrieval、Embedding、Rerank 无 Training 反向依赖。普通 RAG 和 Study 继续使用原入口、原策略、诊断及超时路径。Planning 使用现有 RetrievalService，默认 HYBRID_RRF，支持配置的 HYBRID_RERANK。向量和 BM25 均为必需通道，Rerank 失败只在选用且实际执行该阶段时影响结果。
- Training 在整轮检索和实际 Embedding/Rerank 发送边界分别经 `ExecutionContext.call` 预占，逻辑检索与底层发送各有独立身份和结算。数据库预占事务提交后执行外部调用。底层时限取自身 permit 与外层剩余时限的较小值。Embedding/Rerank 使用现有单次网络尝试保护和传输取消。PostgreSQL 查询使用短事务内实际 statement_timeout，Elasticsearch 使用受限请求配置和可取消的异步等待。已知实际调用记账，明确未发送释放，发送结果未知保守占额。
- LOCAL 使用持久化专题、目标和补充要求，主查询成功但为空时可按专题补查一次。来源、依赖和发布版本在检索、实际模型注入和成果提交边界复核。资料不足、策略失败、预算不足、取消、固定期限和来源失权分别收敛，LOCAL 禁止自动降级。单次实际注入最多 8 片，每片最多 1200 码点，逐片检查完整 Planning Token 预算。
- 正式 Planning Node 启用 GENERAL/LOCAL 的 `GENERATE_PLAN / GENERATE_PLAN`。成功时与初始 DRAFT、PLAN_REVIEW、交互事件和 SUCCESS 同事务保存 `Execution.result.planningEvidence` v1。历史证据含快照哈希和实际注入 ID、知识库、文档、索引版本、Chunk 及所用正文，与 `requiresLocalAccess` 及其修订独立。提交前锁定并复核实际证据，禁止失效成果写回。后续 Evidence 回查和派生内容治理由 TR-06 承接。
- 影响范围回归命令 `mvn.cmd -B -DskipFrontend spotless:apply "-Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests,TrainingPlanCandidateTests,TrainingModelTransportTests,ProtectedRetrievalControlTests,ModelCancellationTests,EmbeddingHttpStubTests,EmbeddingFailureLoggingTests,QueryEmbeddingTests,RerankTests,RerankServiceTests,RetrievalServiceTests,KeywordProtocolTests,KeywordRetrievalTests,RetrievalDefaultStrategyTests,StudyKnowledgeToolsTests,StudyChatBudgetTests" test`。230 通过、0 失败、0 错误、0 跳过，其中 TrainingPersistenceTests 53 项。 PostgreSQL 17.6 验证真实向量查询、预算和原子写回，Redis 验证既有取消行为。本地 HTTP Stub 执行实际 Elasticsearch、Embedding、Rerank、Chat 协议及三层计量，覆盖必需通道失败、资料不足、重排未知占额和模型期间来源失效。GENERAL、RAG、Study 兼容性按命令中的定向测试重跑。开发联验修正了 LOCAL JSON 数值节点比较和测试装配的 Elasticsearch 开关，将模型证据收敛为短引用和必要正文、在超出空上下文输入预算时提前拒绝之后，使用 `mvn.cmd -B -DskipFrontend spotless:apply "-Dtest=TrainingPersistenceTests#localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+generalPlanningUsesProductionWorkerAndPersistsBudgetBeforeEveryHttpSend,ProtectedRetrievalControlTests" test` 对最终候选复验。5 通过、0 失败、0 错误、0 跳过，重复验证不累计到 230。上一批 97 项为历史基线，不重复并入本轮数量。
- Spotless、完整工程候选范围、Git 空白、OpenSpec Strict Validate 和实施状态已核对。未运行真实模型、真实线上 Elasticsearch、前端、Maven clean 或全量 verify。未执行 TR-03C 或创建 Git 提交。本轮只增加必要 LOCAL 检索与 Planning 接线，B.2 仍需另行授权。
- 相对 HEAD 的完整工程候选共 34 个文件，含 B.1 与本轮变更。按 Git 路径排序，拼接 UTF-8 路径、NUL 和文件原始字节的二进制 SHA-256 后计算汇总值 `5d21b7648a9af859207740396096126f522062e7ba7d49217a362834a3aad82e`。以下清单排除 Design、Tasks 和临时日志。

- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/AiCallControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/SharedEmbeddingService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/DeadlineElasticsearchTransport.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/EsIndexRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordChunkRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/rerank/RerankService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingBudget.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingLocalContext.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/ProtectedRetrievalControlTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`

### TR-03B.2 · 初始计划管理交接

- 人工批准修正 Design §10.5 并继续实施任务 3.1 的 B.2。基线 `feature/p6-knowledge-training`、`8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`，开工核对 34 个工程文件及 SHA-256 `5d21b7648a9af859207740396096126f522062e7ba7d49217a362834a3aad82e`。3.1 未勾选，2/15，G4 NOT STARTED。
- 聚合读取按归属、明确版本及适用 LOCAL 来源资格，使用独立只读 REPEATABLE READ 事务。一致返回计划、排序成员、草稿修订和 Task 业务版本。编辑、拒绝、生成受理及确认使用 Task 锁。编辑 CAS 与子项变更同事务，先腾出排序值，移动点后清理旧模块。显式保留当前有效身份时保留适用物理行，新增或替换由 Java 分配身份。AI 引用只允许当前基准身份且不得重复，考察目标变更按新身份处理。已确认快照不可编辑。
- 持久显式拒绝回执保留版本及修订，Task 继续 PLAN_REVIEW，可取消。REGENERATE_PLAN 支持首次链耗尽、基于当前 DRAFT 替代及基于仍有效的拒绝事实重新生成。拒绝事实跨后续执行失败或取消有效，原链仍可继续时优先原链重试，显式新链保存 sourceExecutionId 且不重置 Task 消耗或旧执行事实。新候选成功才原子替代旧候选。新草稿版本递增且修订为零。
- 无基准使用 Planning v1，有基准使用 Replanning v1 及批准的预算。沿用 GENERAL 和 LOCAL 受保护链，LOCAL 在复用基准前及提交边界复核证据。初始确认在同一短事务校验候选、版本、来源和额度，选择首个合法点并确认计划、切换 TRAINING、保存事件和 CONFIRM_PLAN / GENERATING_FIRST_QUESTION PENDING。正式 Questioning 仍未接入，生产 Worker 不领取该步骤，也不创建占位 Turn。
- 最终定向回归命令 `mvn.cmd -B -DskipFrontend spotless:apply "-Dtest=TrainingPersistenceTests,TrainingPlanCandidateTests,TrainingRequestIdentityTests,TrainingModelTransportTests,ProtectedRetrievalControlTests" test`。78 通过、0 失败、0 错误、0 跳过，其中 TrainingPersistenceTests 56 项。真实 PostgreSQL 17.6、必要 Redis、确定性本地模型及检索 HTTP Stub 覆盖初始链耗尽、拒绝后持续可生成、原链防绕过、编辑和拒绝冲突、稳定身份和排序移动、LOCAL 证据及确认与取消竞争。早期回归发现重试门槛误拦历史 GENERATE_PLAN 受理，已限缩到新增 REGENERATE_PLAN，保留原账本消费守卫。B.1 LOCAL 此前 230 项回归和 5 项复验仅作为历史证据，未计入本轮结果。
- Spotless、Git 范围及空白检查、OpenSpec Strict Validate 已执行。无真实模型、前端、Maven clean、全量 verify、独立审查或 Git 提交。B.3 承接训练中 REPLAN、换版确认和跨版本当前题绑定，需另行授权。
- 工程候选共 49 个文件，沿用 UTF-8 Git 路径、NUL 和各文件原始字节 SHA-256 二进制值的排序拼接规则。汇总 SHA-256 为 `62d45447b5ba2f2396dd69aee1ad53815d1e8dbf12d2cf71d043df4b416c1cc5`。清单包括相对 HEAD 的全部工程改动，排除正式 Artifact 与临时测试日志。

- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/AiCallControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/SharedEmbeddingService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/DeadlineElasticsearchTransport.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/EsIndexRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordChunkRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/rerank/RerankService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingExecutionMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingKnowledgePointMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingModuleMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingPlanMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingExecutionRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingBudget.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingLocalContext.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPendingQueue.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetry.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/mapper/training/TrainingExecutionMapper.xml`
- `src/main/resources/mapper/training/TrainingKnowledgePointMapper.xml`
- `src/main/resources/mapper/training/TrainingModuleMapper.xml`
- `src/main/resources/mapper/training/TrainingPlanMapper.xml`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/main/resources/prompts/training-replanning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/ProtectedRetrievalControlTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`

### TR-03B.3 · 训练中 Replanning 与跨版本确认交接

- 实施授权仅覆盖任务 3.1 的 TR-03B.3。分支 `feature/p6-knowledge-training`，HEAD `8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。开工时的 49 个工程文件及 SHA-256 `62d45447b5ba2f2396dd69aee1ad53815d1e8dbf12d2cf71d043df4b416c1cc5` 与 B.2 交接一致。任务 3.1 未勾选，OpenSpec 进度 2/15，G4 NOT STARTED。
- `REPLAN / GENERATING_PLAN_CANDIDATE` 复用 B.2 聚合、CAS、身份协议和 GENERAL／LOCAL 受保护调用。受理及 Checkpoint 核对生效版本和候选基准，成功仅替代候选草稿，失败保留既有草稿和生效计划。
- `CONFIRM_PLAN_REVISION` 在同一事务验证草稿修订、活跃执行和未处理答卷，按稳定身份定位。语义延续的待答题由同步成功回执绑定原 Turn。移除或语义替换时，关闭原待答题并选择合法待训练点，找不到目标则保持原计划。换版所需出题续步随计划和位置原子提交。历史 Turn 外键、Mastery 和正式考察计数继续沿用原事实。
- 共享解析用于当前题查询、正式答题、自由文本、领取、恢复、评估及续步。连续换版继承有效绑定。位置或指针变化同事务持久记录被替代回执。换版成功回执参与最新业务事实选择，旧链不可越过。同步回执可持久重放。
- 本轮初次定向回归通过 78 项。扩展定向回归覆盖 36 项，其中 35 通过，1 项因新增跨版本评估用例缺少必需的评估修订数组而报错。补齐夹具、增加换版回执完整重放和真实 Turn 写回后的失效断言后，复跑 `TrainingPersistenceTests#revision*`，真实 PostgreSQL 17.6 的 7 项全部通过，0 失败、0 错误、0 跳过。涉及 REPLAN 成功和失败保护、连续换版、旧版本与旧续步、答题恢复和评估、绑定防复活、无合法重定位目标、竞争和事务回滚。相关 LOCAL 检索、模型传输、请求身份和旧代次回归通过。日志见 `target/b3-final.log` 和 `target/b3-confirmation-rerun.log`。
- Spotless、Git 空白及候选范围检查和 OpenSpec Strict Validate 已通过。正式 Questioning Node 和显式首题重启属于 B.4。未执行真实模型、Maven clean、全量 verify 或 Git 变更操作。TR-03B.3 COMPLETE。READY FOR TR-03B.4 YES。TR-03B.4 APPLY AUTHORIZED NO。
- 完整工程候选共 59 个文件，含未跟踪文件。按 Git 路径排序，将 UTF-8 路径、NUL 和各文件原始字节 SHA-256 二进制值依次拼接后计算汇总 SHA-256，为 `6c0890588292c6b524e74534b52f11d82b219a6a16ce677356ce274a8749ad05`。正式 Artifact 和临时测试日志不计入工程指纹。

- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/AiCallControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/SharedEmbeddingService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/DeadlineElasticsearchTransport.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/EsIndexRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordChunkRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/rerank/RerankService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingExecutionMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingKnowledgePointMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingModuleMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingPlanMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTurnMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingExecutionRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTurnRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentAllowance.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingBudget.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingFreeTextAnswer.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingLocalContext.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPendingQueue.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPositionChange.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingReportCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetry.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/mapper/training/TrainingExecutionMapper.xml`
- `src/main/resources/mapper/training/TrainingKnowledgePointMapper.xml`
- `src/main/resources/mapper/training/TrainingModuleMapper.xml`
- `src/main/resources/mapper/training/TrainingPlanMapper.xml`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/mapper/training/TrainingTurnMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/main/resources/prompts/training-replanning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/ProtectedRetrievalControlTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`

### TR-03B.4 · Questioning 与显式首题重启交接

- 实施授权仅覆盖任务 3.1 的 TR-03B.4。分支 `feature/p6-knowledge-training`，HEAD `8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。开工核对的 59 个工程文件及 SHA-256 `6c0890588292c6b524e74534b52f11d82b219a6a16ce677356ce274a8749ad05` 与 B.3 一致，保留此前未提交候选。任务 3.1 未勾选，进度 2/15，G4 NOT STARTED。
- Questioning v1 严格结构解析、固定 Prompt 和一次受限结构修复接入生产 Worker，支持初始确认、需要新题的换版确认及 RESTART_FIRST_QUESTION。GENERAL 使用通用知识，LOCAL 复用受保护检索、底层预占和实际注入 Evidence，在读取、注入及提交边界复核来源。未知引用及来源资格错误直接拒绝。完整请求本地估算上限 8,000 Token，输出上限 1,536，沿用固定期限、传输超时、实际与未知用量结算及有限重试。
- 真实 WAITING_ANSWER Turn、稳定轮次及交互序号、当前位置、位置变更事实、deliveredTurnId 和 SUCCESS 共用 Checkpoint 事务。保留换版确认已有位置事实，提交新题时追加位置事实。保留题沿用原 Turn，生成题目不增加正式考察次数。当前题公开投影仅含题干、公开属性及授权来源标识，内部评估要点、误区和参考解释留在持久内部协议。
- 原链重试继承期限、账本及恢复限制。显式重启校验最新未交付续步、实际当前题、业务版本、点及 Task 预算、来源和原链的期限或适用预算耗尽。新链记录 sourceExecutionId，独立逻辑预算，保留 Task 累计消耗与历史事实。受理持久幂等，后台没有自动新链路径。
- 首轮定向命令 `mvn.cmd -B -DskipFrontend "-Dtest=TrainingPersistenceTests#questioningDeliversFirstQuestionAfterRetryAndRestartsOnlyExhaustedRevision+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+confirmationSurvivesFailureAndRetryDeliversOneQuestion+revision*+commitsWorkerStepAndCancellationFencesLateResults+productionWorker*+checkpointCasFailureRollsBackVersionAndEventSequence+budgetInheritsAttemptsPendingAndUnknownAcrossRecoveryAndRetry" test`，14 通过、1 失败、0 错误、0 跳过。失败源于新增断言依赖 JSONB 文本空白格式，改用 JSON 字段比较。日志 `target/b4-integration.log`。
- 第二轮 `mvn.cmd -B -DskipFrontend "-Dtest=TrainingPersistenceTests#questioning*+formalAssessmentLimitSurvivesRetriesAndAllowsAnExplicitAddition+redisCancelsOnlyTheMatchingWorkerGeneration+generalPlanningUsesProductionWorkerAndPersistsBudgetBeforeEveryHttpSend,TrainingQuestionCandidateTests,TrainingModelTransportTests,ProtectedRetrievalControlTests,TrainingRequestIdentityTests,MybatisCompatibilityTests" test`，32 通过、0 失败、0 错误、0 跳过。日志 `target/b4-final.log`。
- 最终候选复验 `mvn.cmd -B -DskipFrontend "-Dtest=TrainingPersistenceTests#questioning*+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+confirmationSurvivesFailureAndRetryDeliversOneQuestion+revisionKeepsHistoricalQuestionAcrossTwoVersionsAndAcceptsItsAnswer+revisionClosesRemovedQuestionAndAtomicallyQueuesQuestionAtNewLocation+checkpointCasFailureRollsBackVersionAndEventSequence,TrainingQuestionCandidateTests,TrainingModelTransportTests,ProtectedRetrievalControlTests" test`，31 通过、0 失败、0 错误、0 跳过（持久化 7、协议 18、模型传输 3、保护检索 3）。真实 PostgreSQL 17.6、第二轮适用 Redis Testcontainers 与本地 HTTP Stub 验证原子写回、并发重放、旧代次保护、超时、取消、预算耗尽、来源撤权、GENERAL/LOCAL 和参考答案隔离。日志 `target/b4-final-candidate.log`，重复用例不累计。Spotless 定向格式化和 Maven validate 阶段全量格式检查通过，Git 空白、候选范围及 OpenSpec Strict Validate 通过。
- 真实供应商 Token、出题及引用的语义质量尚未验证。B.5 承接完整装配、Planning/Question 样本及整体定向联验。未执行真实模型、全量 Maven verify、独立 Review、Git commit/push/merge/reset/clean。已批准 Design、Main Specs、Delta Specs 及 Migration 保持本轮原样。TR-03B.4 COMPLETE。READY FOR TR-03B.5 YES。TR-03B.5 APPLY AUTHORIZED NO。
- 完整工程候选共 64 个文件，保留 B.3 全部路径并新增 5 个。按已有规则排序拼接 UTF-8 Git 路径、NUL 与各文件原始字节 SHA-256 二进制值，汇总 SHA-256 为 `7dd031d338162189e263ae3fc6888c8a8db6e650d3dcd27347a277a57701aaa6`。正式 Artifact 和临时测试日志排除，暂存区为空。

- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/AiCallControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/SharedEmbeddingService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/DeadlineElasticsearchTransport.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/EsIndexRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordChunkRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/rerank/RerankService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingExecutionMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingKnowledgePointMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingModuleMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingPlanMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTurnMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingExecutionRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTurnRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentAllowance.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingBudget.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingFreeTextAnswer.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingLocalContext.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPendingQueue.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPositionChange.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestioningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingReportCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetry.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/mapper/training/TrainingExecutionMapper.xml`
- `src/main/resources/mapper/training/TrainingKnowledgePointMapper.xml`
- `src/main/resources/mapper/training/TrainingModuleMapper.xml`
- `src/main/resources/mapper/training/TrainingPlanMapper.xml`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/mapper/training/TrainingTurnMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/main/resources/prompts/training-questioning-repair-v1.txt`
- `src/main/resources/prompts/training-questioning-v1.txt`
- `src/main/resources/prompts/training-replanning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/ProtectedRetrievalControlTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidateTests.java`


### TR-03B.5 · 完整链路联验与实施收敛交接

- 本轮授权仅覆盖任务 3.1 的 TR-03B.5。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。开工核对 B.4 的 64 个工程文件清单与原始字节汇总 SHA-256 `7dd031d338162189e263ae3fc6888c8a8db6e650d3dcd27347a277a57701aaa6` 完全一致，暂存区为空，保留全部原有未提交候选。按人工授权保持任务 3.1 未勾选、OpenSpec 进度 2/15、G4 NOT STARTED。
- GENERAL 实际业务链路补验 `generalEditedPlanAndProductionReplanningDeliverOnlyRequiredQuestions`。创建输入、Planning、读取和直接编辑、重建 Spring 装配、确认、真实 WAITING_ANSWER、三次生产 REPLAN 与确认换版全部串联。输入及编辑后的难度从持久事实恢复，连续两次移动稳定点保留原题，目标语义替换分配新稳定身份、关闭原题并交付第二道真实题。仅 6 次 Chat（4 次规划、2 次出题），旧 Turn 快照及位置绑定保持合法。
- LOCAL 复用并扩充 `localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence`，真实 PostgreSQL 向量检索、本地 Elasticsearch/BM25、Embedding、Rerank 和 Chat HTTP Stub。HYBRID_RERANK 覆盖独立预占、实际注入及证据关联、重生成、未知引用、来源失权、必需通道故障与资料不足分类以及首题恢复。默认 HYBRID_RRF 贯通 Planning、确认和 LOCAL WAITING_ANSWER，核实向量及 BM25 必需通道、实际 Evidence、RETRIEVAL/EMBEDDING/CHAT 各计 2 次、RERANK 计 0，BM25 故障仍独立拒绝。
- 换版与恢复复用 `revision*`、`questioning*`、`rejectedDraftRetainsExplicitRegenerationAcrossAnExhaustedFailure` 等真实持久化验证。补强 `revisionKeepsHistoricalQuestionAcrossTwoVersionsAndAcceptsItsAnswer`，已有真实评估 Checkpoint 与 Mastery 后继续保留题及移除点两次换版，核实历史 ASSESSED Turn、原 Mastery 行、正式考察数均保持，旧绑定被替代后不复活。原有测试覆盖并发编辑与确认、无合法目标时回滚、三个 REGENERATE_PLAN 路径、拒绝事实跨失败、原链重试及显式首题重启、无需再确认且无占位 Turn、只交付一道、取消、期限、预算、来源权限、旧计划/续步/代次拒绝。
- 可靠执行使用 `TrainingPersistenceTests` 全类以及请求身份、计划和题目协议、受保护模型传输、检索控制和 MyBatis 兼容测试，核对请求幂等、任务及账号活跃唯一、固定期限、预算继承、实际传输次数及超时、Checkpoint 原子性、最新业务事实及跨版本当前题解析、内部参考答案隔离。共享模型、Embedding、Rerank、关键词、检索、RAG 默认策略与 Study 工具及预算回归通过。使用真实 PostgreSQL 17.6、适用的 Redis Testcontainers 和本地确定性 HTTP Stub。
- 样本准备完成。新增 `evaluation/p6/dataset/planning.jsonl` 8 条（含 2 条 Replanning）与 `evaluation/p6/dataset/questioning.jsonl` 12 条，覆盖 MySQL、Spring、TCP、GENERAL/LOCAL、D1～D4、稳定身份与语义替换，记录固定 Prompt 版本、结构化输入、必需知识点、误区、引用资格及可接受变化。LOCAL 资料为人工构造的短片段，供离线候选使用。通过 Python JSONL 逐行解析及数量、唯一 ID、枚举、Replanning UUID、证据范围和 Gold 字段约束检查。两文件 SHA-256 分别为 `c0d6a77264887cd3b61168f8761a0a5585cee3ce1f21bd18b2a2b2e66aa4` 与 `53e8e9e56527622047ea5f06ad06d81b1dade21ee56568d23ad1abc276af7c41`。待 TR-09 审核并冻结正式 116 样本，未执行语义裁决。
- 本轮集中定向回归实际命令 `mvn.cmd -B -DskipFrontend spotless:apply "-Dtest=TrainingPersistenceTests,TrainingRequestIdentityTests,TrainingPlanCandidateTests,TrainingQuestionCandidateTests,TrainingModelTransportTests,ProtectedRetrievalControlTests,ModelCapabilityTests,ModelCancellationTests,EmbeddingHttpStubTests,EmbeddingFailureLoggingTests,QueryEmbeddingTests,RerankTests,RerankServiceTests,RetrievalServiceTests,KeywordProtocolTests,KeywordRetrievalTests,RetrievalDefaultStrategyTests,StudyKnowledgeToolsTests,StudyChatBudgetTests,MybatisCompatibilityTests" test`。273 通过、0 失败、0 错误、0 跳过，其中 TrainingPersistenceTests 66 项。日志 `target/b5-regression.log`。Spotless 仅实际改写本轮变更测试文件。
- 补强最终三项联验后，首次定向 Spotless 路径筛选未匹配文件，后续 Maven validate 拦截格式问题，未开始测试（`target/b5-format.log`、`target/b5-final-candidate.log`）。修正为 `mvn.cmd -B -DskipFrontend "-DspotlessFiles=.*TrainingPersistenceTests.java" spotless:apply`，仅格式化 1 个测试文件（`target/b5-format-final.log`）。最终复验命令 `mvn.cmd -B -DskipFrontend "-Dtest=TrainingPersistenceTests#generalEditedPlanAndProductionReplanningDeliverOnlyRequiredQuestions+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+revisionKeepsHistoricalQuestionAcrossTwoVersionsAndAcceptsItsAnswer" test`，3 通过、0 失败、0 错误、0 跳过，Maven validate 全量 Spotless 550 个 Java 文件和 POM 通过。日志 `target/b5-final-candidate-rerun.log`。三项已包含在集中回归，按最终候选证据更新这三项，仍为 273 项独立通过。其余已执行用例及全部生产源码与集中回归候选一致。
- 历史证据核对。B.1 的 97 项、B.1 LOCAL 的 230 项及最终 5 项、B.2 的 78 项、B.3 的 78 项及扩展 36 项（35 通过、1 夹具错误，修正后 7 项通过）、B.4 的 32 项和最终 31 项作为历史实施及影响范围证据。后续批次修改了训练聚合/状态/位置、可靠执行和模型检索共享路径，本轮集中复跑这些历史记录涉及的测试类，且对最后新增联验复验。历史结果不累计到 273，也不沿用为变更后的唯一通过证据。此前冻结评估输入和历史正文均保留。
- 正式任务 3.1 交付覆盖自检完成。Design §10.1～10.6、任务 3.1 及相应 Delta Specs 中本阶段适用的 AC-01～04、10、12 已有实施与定向验证证据，样本准备完成。本轮发现的是跨批次正式装配、默认 RRF 和换版后已有成果保护的验证缺口，已补验，未发现需要修改生产实现、持久化协议或已批准设计的缺陷。未覆盖真实供应商 Token、模型语义质量、真实线上 Elasticsearch、真实使用成本及性能、正式 HTTP/浏览器全训练链路，后续按已批准任务及另行授权处理。未执行 Maven clean、全量 Maven verify、真实模型、TR-04 或后续实施、TR-03C 或 M1 FULL Review、Git commit/push/merge/reset/clean。Migration、Main Specs、Delta Specs 和已批准 Design 未修改。
- 工程收敛完成。Spotless、Git 完整候选及已跟踪/未跟踪文件空白检查、OpenSpec Strict Validate 通过。完整工程候选共 66 个文件，较 B.4 增加两份样本，既有测试文件补充联验，保留所有原有工程路径。沿用排序拼接 UTF-8 Git 路径、NUL 和各文件原始字节 SHA-256 二进制值的算法，汇总 SHA-256 `259d54d677f00068ece14a6c6ad493cde76abb4213ce283c17254726c05fcec1`，正式 Artifact 和临时日志排除。暂存区为空且提交基线保持。任务 3.1 待 TR-03C 独立审查及 TR-03D 收尾，3.2 仍未开始。TR-03B.5 COMPLETE。READY FOR TR-03C YES。TR-03C REVIEW AUTHORIZED NO。

- `evaluation/p6/dataset/planning.jsonl`
- `evaluation/p6/dataset/questioning.jsonl`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/AiCallControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/SharedEmbeddingService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/DeadlineElasticsearchTransport.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/EsIndexRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordChunkRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/rerank/RerankService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingExecutionMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingKnowledgePointMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingModuleMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingPlanMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTurnMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingExecutionRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTurnRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentAllowance.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingBudget.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingFreeTextAnswer.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingLocalContext.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPendingQueue.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPositionChange.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestioningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingReportCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetry.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/mapper/training/TrainingExecutionMapper.xml`
- `src/main/resources/mapper/training/TrainingKnowledgePointMapper.xml`
- `src/main/resources/mapper/training/TrainingModuleMapper.xml`
- `src/main/resources/mapper/training/TrainingPlanMapper.xml`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/mapper/training/TrainingTurnMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/main/resources/prompts/training-questioning-repair-v1.txt`
- `src/main/resources/prompts/training-questioning-v1.txt`
- `src/main/resources/prompts/training-replanning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/ProtectedRetrievalControlTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidateTests.java`


### TR-03C-R1 · 规范同步与基础整改交接

- Change `add-knowledge-training`。人工确认 R0 D1～D5 推荐方案及补充约束，授权仅覆盖 R1 Design 同步、F4、F6、D5 实施及定向验证。分支 `feature/p6-knowledge-training`，HEAD `8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。开工核对 B.5 的 66 个工程文件及原始字节 SHA-256 `259d54d677f00068ece14a6c6ad493cde76abb4213ce283c17254726c05fcec1` 一致，暂存区为空。
- Design §10 同步批准的续步承接、稳定身份、LOCAL 派生依赖与来源资格、计划预算资格、独立检索策略，记录 F4/F6、PL-05/PL-07 及批次约束。八表、预算数值、Migration、Main Specs、Delta Specs 未变。仓库内无单独 R0 完整记录，R2/R3 具体分工及样本整改细节按本轮授权和现有样本推定，在下一批授权前核对。
- F4：`TrainingInput` 统一从原始持久请求及初始 Execution 验证两层指纹，规范化缺省 AUTO/GOOD 再比对 Task 快照；`TrainingAdmission` 和 Planning 使用该入口。旧请求、旧指纹保持。真实 PostgreSQL 的 `legacyCreateDefaultsReplayAndPlanAfterRestart` 覆盖旧指纹重放、异内容拒绝、重建 Spring 容器、原始输入及重新规划；最终复验同时覆盖原初始链失败、重启规划 A 路径、新草稿 B 路径及显式 AUTO/GOOD 与旧缺省请求幂等。
- F6：`TrainingModelGateway` 统一正常完成判定，Planning/Questioning 仅 stop 且无工具调用进入结构解析，保留合法结构错误的一次修复。补充异常结束（length、content_filter、tool_calls、空、未知、null、stop 携带工具调用）两节点 HTTP Stub 用例以及 Usage 结算。发现 Spring AI 对 null 结束原因在构造 ChatResponse 前失败，增加 Training 专用受控传输完整响应有界 Usage 回读（最多 1MiB、只保留有效数值），无法验证则原未知消耗规则。共享模型传输默认路径保持。
- D5：新增 `assistant.training.retrieval.strategy` 配置，默认 HYBRID_RRF，精确允许 HYBRID_RRF/HYBRID_RERANK，非法配置拒绝。合法领取或换代事务在既有原链预算 JSONB 固定策略，原链重试继承；旧记录已发生检索且无法证明策略时拒绝继续，消耗保留。LOCAL 检索及首题现行预算判断使用一致的原链策略事实，供 R3 统一预算资格复用。真实 PostgreSQL、Embedding/Rerank/Chat 与 Elasticsearch HTTP Stub 验证 RRF/RERANK、全局 VECTOR 隔离，配置变化后重试仍实际使用旧策略、换代继承、缺失策略历史拒绝、非法配置。RAG、Study、普通检索配置兼容回归。
- 验证日志：`target/r1-first.log` 首轮 3 通过；`target/r1-regression.log` 集中定向 215 项，214 通过、1 失败（null finish SDK 丢失 Usage）。修复后 `target/r1-regression-retry.log` 37 项通过、0 失败、0 错误、0 跳过，复跑受影响的真实持久化及共享传输、模型、Embedding 测试；其余集中通过的测试沿用仍适用证据。最终候选仅补充旧创建 A 路径测试，`target/r1-legacy-final.log` 1 项通过、0 失败、0 错误、0 跳过。按独立用例计 215 项通过证据（8 项真实 PostgreSQL TrainingPersistenceTests 及 207 项组件兼容），不重复累计复验；使用必要 Redis 和本地 HTTP Stub。未在原候选上运行全套新增用例来复现旧 F4/F6/D5（已通过源码定位），null finish 问题已实际复现并修复。
- Spotless apply/check、Git 跟踪及未跟踪空白、完整候选范围、OpenSpec Strict Validate 及状态核对。保留 B.5 的所有 66 个工程路径，新增 `TrainingRecovery.java`、`application.yml` 相对 HEAD 的变更。样本内容未修改；PL-05/PL-07 留后续批次。本轮未实施 F1/F2/F3/F5、未执行真实模型、全量 Maven verify、独立复审或任何 Git 提交、推送、合并、reset、clean。F4/F6 待独立复审关闭，整体 TR-03C 门禁 FAIL。任务 3.1 未勾选，OpenSpec 2/15，G4 NOT STARTED。
- R1 交接时 R2/R3 分工及样本细节待核对；2026-12-18 用户在 R2 授权中明确确认了 R0 的 D1～D5 推荐方案、补充约束及实际批次划分，见下方 R2 批准记录。真实语义等价无法完全确定，TR-08 承接身份裁决交互；LOCAL 权限检查至 HTTP 发送间存在批准的竞争窗口。TR-03C-R1 COMPLETE。READY FOR TR-03C-R2 YES。R1 当时 TR-03C-R2 APPLY AUTHORIZED NO，现由 R2 授权更新。
- 完整工程候选 68 个文件，按 B.3 排序拼接 UTF-8 Git 路径、NUL 和各文件原始字节 SHA-256 二进制值，汇总 SHA-256 `e76723eee0c18a3e9f5e7110c1039ad43feff297386acfdc3cc1bc33a5cda78d`。正式 Artifact 和临时测试日志排除。

- `evaluation/p6/dataset/planning.jsonl`
- `evaluation/p6/dataset/questioning.jsonl`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/AiCallControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/SharedEmbeddingService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/DeadlineElasticsearchTransport.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/EsIndexRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordChunkRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/rerank/RerankService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingExecutionMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingKnowledgePointMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingModuleMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingPlanMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTurnMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingExecutionRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTurnRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentAllowance.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingBudget.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingFreeTextAnswer.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingLocalContext.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPendingQueue.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPositionChange.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestioningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRecovery.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingReportCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetry.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/application.yml`
- `src/main/resources/mapper/training/TrainingExecutionMapper.xml`
- `src/main/resources/mapper/training/TrainingKnowledgePointMapper.xml`
- `src/main/resources/mapper/training/TrainingModuleMapper.xml`
- `src/main/resources/mapper/training/TrainingPlanMapper.xml`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/mapper/training/TrainingTurnMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/main/resources/prompts/training-questioning-repair-v1.txt`
- `src/main/resources/prompts/training-questioning-v1.txt`
- `src/main/resources/prompts/training-replanning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/ProtectedRetrievalControlTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidateTests.java`

### TR-03C-R2 · 核心业务不变量整改交接

- 批准记录（2026-12-18，来源为本轮用户明确授权）。R0 的 D1～D5 推荐方案及补充约束已人工批准。实际批次为 R1 Design 同步、F4、F6、D5；R2 先 F2（D2 稳定身份），再 F1（D1 续步活性）；R3 为 F3（D3 来源授权）、F5（D4 预算资格）、Evaluation 样本及集中回归。此记录消除 R1 交接中批次及样本内容的推定状态，也是本轮 Apply 授权的范围依据。
- Evaluation 人工确认 PL-05 补齐事务回滚、异常传播及 REQUIRED/REQUIRES_NEW 证据；PL-07 调整为 LOCAL Replanning；PL-08 保持 GENERAL 语义替换。批准后的 Planning 为 8 条（GENERAL 5、LOCAL 3），Question 12 条及总量 116 条保持。当前未整改文件为 GENERAL 6、LOCAL 2；PL-07 在 R3 转为 LOCAL 后达到批准分布。样本实施在 R3，须单独授权。
- Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。开工核对 R1 相对 HEAD 的完整 68 个工程文件及 SHA-256 `e76723eee0c18a3e9f5e7110c1039ad43feff297386acfdc3cc1bc33a5cda78d` 完全一致，暂存区为空。任务 3.1 未勾选，OpenSpec 2/15，G4 NOT STARTED。

- F2 FIXED，待独立复审关闭。新增 `TrainingPointIdentity` 统一直接编辑及 AI 候选，先核对合法基准引用及全历史确认快照，再按规范化标题与目标的唯一完全匹配强制延续，遗漏 key 恢复确定性匹配。未知、重复、冲突、跨任务引用及已移除历史点确定性重复拒绝。无法确定语义延续时使用 Java 分配的候选身份，在草稿创建/编辑 Execution 的 `identityReview` v1 保存待裁决候选、合法旧身份以及原始标题、目标、版本；连续编辑和容器重建后仍可解析。确认请求以最终 planVersion、draftRevision、stateVersion 及 `identityDecisions` 共同计算原幂等指纹，候选 key 对应 continuedKey（null 表示确认新目标）；必需裁决缺失、确定性项额外裁决、未知或重复归属、过期修订及同键异内容拒绝。人工裁决仅允许延续当前合法旧身份，真正替换使用新 key。确定性匹配和裁决结果生效在 Task 锁内与计划确认同事务；历史 Mastery、正式考察次数、完成状态和 Turn 按原稳定 key 保留。已确认的裁决不会在下一次确定性匹配中重新成为待裁决。前端交互由 TR-08 承接。
- F1 FIXED，待独立复审关闭。REPLAN、草稿编辑、拒绝及确认换版统一拒绝尚待处理的 ANSWERED，原答按原最新事实和执行链恢复。新增 `TrainingDraftContinuation`，草稿受理/同步回执保存 `firstQuestionContinuation` v1，绑定源 Execution、逻辑链、稳定点、计划版本、模块、位置及状态版本；生成失败、运行取消、成功及连续编辑/拒绝保留仍合法事实。Retry、自动 Resume、ResumeAndRetry、Restart 均从全局最新真实业务事实解析原续步，并复核原链终态、来源、位置、未交付和唯一后继。仍可继续的原链在同稳定点确认换版时以 retry_of_execution_id 承接原预算、已固定检索策略、期限、恢复次数和已知/未知消费；新版本所需额度不合格时整笔拒绝。真实新题交付、实际位置或目标替代后，旧承接不可复活。既有评估续步及 TR-02 最新事实、唯一后继和预算规则保留。
- 实际验证。开工尝试 `target/r2-reproduction.log`、`target/r2-reproduction-retry.log` 两次原缺陷复现，新增测试受理返回类型误用导致 testCompile 失败，未形成原候选动态失败证据；原缺陷通过源码定位，旧测试中同内容换新 key 的夹具也已校正为实质目标替换及显式裁决。随后真实 PostgreSQL 的 `target/r2-f2-first.log` 1 通过、1 错误（既有实质替换测试缺裁决）；补齐后 `target/r2-focused.log` 8/8 通过。 `target/r2-continuation.log` 7/7 通过，覆盖原答/评估后续步、暂停、最新事实及承接。 `target/r2-final-core.log` 5 通过、1 失败（既有未确认草稿改名后仍断言旧 key，改为待裁决及持久候选身份）。修正后 `target/r2-targeted-final.log` 42/42 通过（9 项真实 PostgreSQL、33 项 Planning/Question 结构及校验组件）。 `target/r2-final-regression.log` 9/9 真实 PostgreSQL 通过。最终工程候选 `target/r2-candidate-final.log` 15/15 真实 PostgreSQL 通过、0 失败、0 错误、0 跳过，含 HTTP Stub 的遗漏 key 与目标替换、裁决与已裁决后续匹配、未确认草稿原身份跨重启恢复、重复/未知/跨任务/历史已移除身份及完成点拒绝、F1 REPLAN 成功/失败/运行取消、连续草稿编辑及拒绝、暂停自动及显式恢复、重启、换版原链期限/预算/恢复次数、实际替代禁止复活、ANSWERED 原答恢复、回滚/竞争、TR-02 最新真实续步、既有 LOCAL 和历史创建兼容。最终候选额外执行 `target/r2-tr02-final.log`，4/4 真实 PostgreSQL 通过（实际 Redis 7.4.11 跨 Spring 实例取消信号及代次保护、原评估续步、暂停后原答恢复、首题失败与唯一后继）。最终候选两组共 19 项通过、0 失败、0 错误、0 跳过，实际使用 PostgreSQL、Redis、本地 HTTP Stub；前序仍适用证据不重复计为独立用例。
- 工程检查。Spotless apply/check、Git 跟踪及未跟踪空白检查、完整候选范围、OpenSpec Strict Validate 及 2/15 状态核对通过。两个 Evaluation 样本文件的原始 SHA-256 分别仍为 `c0d6a77264887cd3b61168f8761a0a5585cee3ce1f21bd18b2a2b2e66aa4`、`53e8e9e56527622047ea5f06ad06d81b1dade21ee56568d23ad1abc276af7c41`。Migration、Main Specs、Delta Specs、R1 Design 及八表均保留；本轮没有调用真实模型、执行全量 Maven verify、独立复审、Git 提交、推送或合并。
- 已知限制与剩余门禁。自然语言等价性由人工裁决，无法保证语义判断的客观正确性；自动身份延续限确定性规范化匹配，其他语义变更保守待裁决。TR-08 实现身份裁决工作台。原候选新测试的动态复现证据缺失，整改后专项及关键回归结果见上述实际日志。F3、F5、PL-05/PL-07（PL-08 保持 GENERAL 语义替换）及集中回归全部留 R3；既有 F4/F6 及 D5 留后续独立复审。任务 3.1 未勾选，OpenSpec 2/15，G4 NOT STARTED，TR-03C 整体门禁 FAIL。TR-03C-R2 COMPLETE。READY FOR TR-03C-R3 YES。TR-03C-R3 APPLY AUTHORIZED NO。
- 完整工程候选 70 个文件，保留 R1 全部 68 个路径，新增 `TrainingDraftContinuation.java`、`TrainingPointIdentity.java`。沿用 B.3 规则，按 Git 路径排序拼接 UTF-8 路径、NUL 和各文件原始字节 SHA-256 二进制值，汇总 SHA-256 为 `336ceae212f25a07353c830d49f5c3ea6c3b8d0d1435dee9ccfbac2b41571c58`。正式 Artifact 与临时日志排除，暂存区为空。

- `evaluation/p6/dataset/planning.jsonl`
- `evaluation/p6/dataset/questioning.jsonl`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/AiCallControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/SharedEmbeddingService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/DeadlineElasticsearchTransport.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/EsIndexRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordChunkRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/rerank/RerankService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingExecutionMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingKnowledgePointMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingModuleMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingPlanMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTurnMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingExecutionRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTurnRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentAllowance.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingBudget.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingFreeTextAnswer.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingLocalContext.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPendingQueue.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPointIdentity.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPositionChange.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestioningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRecovery.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingReportCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetry.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/application.yml`
- `src/main/resources/mapper/training/TrainingExecutionMapper.xml`
- `src/main/resources/mapper/training/TrainingKnowledgePointMapper.xml`
- `src/main/resources/mapper/training/TrainingModuleMapper.xml`
- `src/main/resources/mapper/training/TrainingPlanMapper.xml`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/mapper/training/TrainingTurnMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/main/resources/prompts/training-questioning-repair-v1.txt`
- `src/main/resources/prompts/training-questioning-v1.txt`
- `src/main/resources/prompts/training-replanning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/ProtectedRetrievalControlTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidateTests.java`

### TR-03C-R3 · 来源授权、预算资格及整改联验交接

- 授权记录（2026-12-18，来源为本轮用户明确授权）。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。本轮仅 F3 → F5 → Evaluation → 集中定向回归及必要复测。开工核对 R2 完整 70 个工程路径、原始字节汇总 SHA-256 `336ceae212f25a07353c830d49f5c3ea6c3b8d0d1435dee9ccfbac2b41571c58`、暂存区为空及 OpenSpec 2/15，均一致。R1/R2 所有工程路径保留。以人工批准 Design §10、Delta Specs、R1/R2 交接及本轮批准记录实施；任务 3.1 未勾选、G4 NOT STARTED。
- F3 FIXED，待独立复审关闭。`TrainingPlanService` 统一核对实际输入基准草稿版本及修订，REPLAN 同时校验生效计划业务资格；`TrainingLocalContext` 在检索取得快照及底层调用、Chat 发送前的短事务中检查运行代次、来源及基准，外部调用在事务外。`TrainingPlanCheckpoint` 在候选成果短事务重验适用基准和实际资料，计划来源 Execution 的版本化 `planningEvidence` 分别保存本轮 `actualEvidence` 与 `derivedDependencies`，按知识库、文档、发布版本、Chunk 及内容去重形成保守并集。旧记录缺少派生依赖时沿原持久基准回溯，直接编辑仍按版本读取原来源，A/C 使用创建输入及本轮资料。Questioning 的 Turn Evidence 同样区分实际注入和派生依赖，读取、换版确认、保留历史题、再次注入及 Checkpoint 复核适用来源。资格事务结束后至真实 HTTP 发送间保留批准竞争窗口；已失权的调用成果不可提交。
- F3 专项使用真实 PostgreSQL、Embedding/Rerank/Chat 与 Elasticsearch HTTP Stub。A、B 为不同发布文档，切换召回后断言本轮实际 Chunk B 与历史 A，连续候选继承 A；旧来源格式回溯、直接编辑、确认保留原题、活跃与历史读取均验证。草稿独有 B 失权拒绝 REPLAN 和确认；C 显式拒绝旧 B 草稿后只用新 A 资料且派生列表为空，失权旧版回读拒绝。三处竞争分别验证实际 Chat HTTP 次数及成果：资格前撤权发送 0 次、资格后真实传输前撤权允许竞争窗口内发送 1 次、HTTP 处理期间撤权已发送 1 次，三个场景均拒绝新增成果。前两个竞争场景实际召回 A，B 只在基准草稿来源依赖中；HTTP Stub 检查发送正文不含 B。确认后历史待答题仍保留身份。
- F5 FIXED，待独立复审关闭。Planning/Replanning 的实际基础请求由同一构造入口提供，创建、A/B/C、REPLAN、原链显式/恢复式重试及 Node 使用实际输入估算，GENERAL 包含完整基础请求及输出预留，LOCAL 包含最小非空 Evidence 下界以及必需检索、Embedding 和有效策略适用的 Rerank 额度。实际完整请求仍由既有 TrainingBudgetedCall 预占并结算。Task 与原链分别检查；节点硬上限独立，越过节点硬上限的请求不能据此制造原链 Token 耗尽。新链耗尽判断仅读取原创建输入及原持久基准、调整内容、原链账本与固定期限；Task 单独不足时拒绝借新链，追加 Task 额度后仍走原链。保持原链累计已知/未知消耗、固定期限、恢复次数、唯一后继及 D5 固定策略。R2 同稳定点换版及首题续步保护继续适用。
- F5 专项覆盖 Chat 四次耗尽后显式 A 合法新链、Task Chat 耗尽下拒绝重试和新链、追加额度后原链延续，Token 临界值（含输出预留、严格下界、B/C/REPLAN 临界额度）、LOCAL 必需检索/Embedding/Rerank 资格、RRF 不需要 Rerank、已发生检索而策略缺失拒绝。真实 HTTP Stub 回报已知用量令原链恰剩原基础请求额度，原链可选修复因更大请求被拒绝且无额外 HTTP，较长新调整不能制造耗尽资格，原持久输入仍可重试并成功，保留期限及 predecessor。另补节点硬上限不制造原链 Token 耗尽测试。
- Evaluation 实施批准的 PL-05 事务回滚、异常传播及 REQUIRED 共享事务与 rollback-only、REQUIRES_NEW 独立事务证据及 Gold；PL-07 为 LOCAL Replanning，补充累计 ACK、重复 ACK、快速/超时重传证据和身份保持/新增目标的 Gold；PL-08 保持 GENERAL 语义替换。Planning 8 条（GENERAL 5、LOCAL 3）、Question 12 条、当前 20 条唯一 ID，正式总量规划 116 条维持。离线解析 JSONL 样本形状、唯一 ID、Prompt 版本、LOCAL Evidence 非空及引用 ID、草稿 UUID、Gold 必需字段，逐项核对 PL-05/07/08 Evidence 与 Gold；Question 文件原始 SHA-256 `53e8e9e56527622047ea5f06ad06d81b1dade21ee56568d23ad1abc276af7c41` 与 R2 一致，Planning 新 SHA-256 `8b255406b4f01cde219d6d8bed30c9d759efd3788d221cc3cb767a42991ba873`。未跑真实模型，结构及人工内容核对不构成语义质量裁决。
- 六项整改实施覆盖及待复审状态：F1 R2 草稿续步承接及实际替代守卫；F2 R2 稳定身份、历史及人工裁决；F3 R3 来源授权；F4 R1 历史创建输入兼容；F5 R3 预算资格；F6 R1 模型异常 finish/tool/Usage 处理；D5 R1 独立检索策略及持久化，R3 接入统一资格。全部实施完成、待独立复审关闭。R2 原缺陷复现两次 testCompile 失败的历史缺口仍保留；本轮针对原触发条件实际执行 `draftOmittedPointKeyMustPreserveExactIdentity`（省略旧 key 仍延续）、`manualIdentityAdjudicationIsRevisionBoundAndCannotOverrideExactMatches`、`historicalRemovedIdentityAndCompletedPointCannotBeRecreatedUsingFreshKeys`、`unresolvedUnconfirmedDraftIdentityRetainsOriginalContentAcrossRestart`、`unansweredAssessmentBlocksDraftRejection`、`firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume`、`restartFirstQuestionResolvesOnlyTheLatestValidDraftContinuation` 与相关真实 HTTP/并发测试，验证原答恢复、唯一后继、连续草稿操作、实际替代不复活以及换版保留预算及身份；覆盖原触发条件及关键断言。F3/F5 原候选通过源码定位缺陷，本轮未形成整改前动态失败证据，保留该缺口由独立复审裁决，没有回退或破坏 R2 候选。
- 实际集中回归。首轮 `target/r3-regression.log` 执行 307 项，304 通过、2 错误、1 跳过；旧 TR-02 测试仍要求已耗尽 GENERATE_PLAN 原链及缺失历史策略的旧链先进入队列，与本轮 D4/D5 受理资格冲突，按批准契约修正断言并继续验证旧账本与代次隔离。`target/r3-first.log` 3/3、`target/r3-retest.log` 7/7 通过，属于中间定向证据。补齐相关专项后 `target/r3-final-regression.log` 执行相同集中命令，307 项中 306 通过、0 失败、0 错误、1 跳过（StudySynthesisTests 的 `study.replay.v3` 属性未启用）。含 TrainingPersistenceTests 33 项真实 PostgreSQL、Redis 取消及扫描恢复、GENERAL/LOCAL 完整链路、TR-02 三个已闭 Findings 及不变量、受影响的共享模型、Retrieval、RAG、Study、规划和题目结构。随后补充节点硬上限边界、实际 A 召回时历史 B 撤权的更精确竞争断言及显式类型整理。最终工程候选定向复测 `target/r3-final-edge.log` 10/10 通过（7 项真实 PostgreSQL、3 项预算组件）；补齐原始 R2 直接编辑遗漏 key、换版竞争、TR-02 扫描、首题、来源和预算过量结算、Checkpoint CAS 回滚的 `target/r3-gap.log` 9/9 真实 PostgreSQL 通过。最终候选实际复测共 19 项通过、0 失败、0 错误、0 跳过；此前集中回归有 9 项已在最终候选复测，集中回归其余证据按最终边界改动影响范围沿用，不重复相加。未在最后节点硬上限小改动后再次执行全部集中列表，已针对受影响资格、链路和共享预算守卫复测。

集中及最终复测命令（保留可执行日志对应关系）：

```powershell
mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#generalPlanningUsesProductionWorkerAndPersistsBudgetBeforeEveryHttpSend+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+rejectedDraftRetainsExplicitRegenerationAcrossAnExhaustedFailure+firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume+manualIdentityAdjudicationIsRevisionBoundAndCannotOverrideExactMatches+historicalRemovedIdentityAndCompletedPointCannotBeRecreatedUsingFreshKeys+unresolvedUnconfirmedDraftIdentityRetainsOriginalContentAcrossRestart+unansweredAssessmentBlocksDraftRejection+legacyCreateDefaultsReplayAndPlanAfterRestart+planningAndQuestioningRejectAbnormalFinishAndSettleUsage+trainingStrategyIsPinnedAcrossRecoveryAndRejectsInvalidConfiguration+generalEditedPlanAndProductionReplanningDeliverOnlyRequiredQuestions+questioningDeliversFirstQuestionAfterRetryAndRestartsOnlyExhaustedRevision+revisionKeepsHistoricalQuestionAcrossTwoVersionsAndAcceptsItsAnswer+revisionRollsBackActivationAndQuestionClosureIfReceiptInsertFails+revisionAndFormalAnswerCannotBothWinTheSameVersion+restartFirstQuestionResolvesOnlyTheLatestValidDraftContinuation+budgetInheritsAttemptsPendingAndUnknownAcrossRecoveryAndRetry+budgetGuardsBothLayersUnderContentionAndRejectsMalformedProtocol+redisCancelsOnlyTheMatchingWorkerGeneration+pauseWaitsForCancellationAndResumesTheAcceptedAnswer+assessmentCheckpointSurvivesFollowUpFailureAndRetry+firstReportCanBeExplicitlyRegeneratedAfterOriginalChainEnds+retryNeverFallsBackToSupersededFreeText+pendingAndRecoveryScansCrossUnsupportedBatches+scanRetriesItsOwnRejectedOfferBeforeWrapping+localCreationAndDeletionUseTheSamePostgresLock+localDependencyChangesPreserveHistoryAndFenceThePriorSnapshot+recoversExpiredGenerationOnceAndPreservesLogicalDeadline,TrainingPlanningBudgetTests,TrainingPlanCandidateTests,TrainingQuestionCandidateTests,TrainingRequestIdentityTests,TrainingModelTransportTests,ProtectedRetrievalControlTests,ModelCancellationTests,EmbeddingHttpStubTests,RetrievalServiceTests,RrfFusionTests,RerankServiceTests,QueryEmbeddingTests,KeywordRetrievalTests,KeywordProtocolTests,RetrievalDefaultStrategyTests,RagReliabilityTests,RagTraceTests,StudyChatBudgetTests,StudyPlannerTests,StudyTaskPersistenceTests,StudySynthesisTests" test
mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#generalPlanningUsesProductionWorkerAndPersistsBudgetBeforeEveryHttpSend+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+rejectedDraftRetainsExplicitRegenerationAcrossAnExhaustedFailure+budgetInheritsAttemptsPendingAndUnknownAcrossRecoveryAndRetry+trainingStrategyIsPinnedAcrossRecoveryAndRejectsInvalidConfiguration+legacyCreateDefaultsReplayAndPlanAfterRestart+firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume,TrainingPlanningBudgetTests" test
mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#draftOmittedPointKeyMustPreserveExactIdentity+editingAndRejectingOneRevisionCannotBothCommitAndCrossModuleMovesKeepRows+revisionCompetesWithDraftEditOrPause+terminalMaintenanceConvergesWithoutRegisteredNode+confirmationSurvivesFailureAndRetryDeliversOneQuestion+localClaimRecoveryRetryAndCancellationRespectSourceLifetime+budgetRecordsCancelledUsageAndBlocksCallsAfterActualOverrun+checkpointCasFailureRollsBackVersionAndEventSequence" test
```

- 工程检查：Spotless apply/check（`target/r3-final-edge-spotless.log`、`target/r3-final-edge-check.log`），Git HEAD、暂存区、完整候选路径、跟踪与未跟踪文件空白检查，OpenSpec Strict Validate；原八表、Migration、Main Specs、Delta Specs 与 R1 已批准 Design 保留开工状态。无真实模型、Maven clean、全量 Maven verify、独立复审、Git 提交、推送或合并。已知限制：资格事务与 HTTP 之间竞争窗口为已批准边界；计划级并集采取保守依赖，历史资料失权可能使整个派生计划不可读；自然语言身份裁决及真实模型的质量、用量估算校准留适用后续验收。独立复审重点为 F3 来源授权/派生并集与三个竞争时点的 HTTP/成果断言、F5 原持久输入及节点/Task/链额度分层、R2 原缺陷动态证据缺口与最终测试的对应关系、全部六项 Findings 和 D5 的 CLOSED 裁决。任务 3.1 保持未勾选，OpenSpec 2/15，G4 NOT STARTED，TR-03C 整体门禁 FAIL。
- TR-03C-R3 COMPLETE。READY FOR TR-03C-REVIEW YES。TR-03C-REVIEW AUTHORIZED NO。等待独立复审授权。
- 完整工程候选 71 个文件，保留 R2 全部 70 个路径并新增 `TrainingPlanningBudgetTests.java`。沿 B.3 算法，对 Git 路径排序后拼接 UTF-8 路径、NUL 及各文件原始字节 SHA-256 二进制值，汇总 SHA-256 `26d2356ec9483445b4fa2679b82981665bd5d29ff616f7b0cd1e5428e997ac6a`。正式 Artifact 和临时测试日志排除，暂存区为空。

- `evaluation/p6/dataset/planning.jsonl`
- `evaluation/p6/dataset/questioning.jsonl`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/AiCallControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/SharedEmbeddingService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/DeadlineElasticsearchTransport.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/EsIndexRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordChunkRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/rerank/RerankService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingExecutionMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingKnowledgePointMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingModuleMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingPlanMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTurnMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingExecutionRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTurnRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentAllowance.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingBudget.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingFreeTextAnswer.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingLocalContext.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPendingQueue.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPointIdentity.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPositionChange.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestioningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRecovery.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingReportCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetry.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/application.yml`
- `src/main/resources/mapper/training/TrainingExecutionMapper.xml`
- `src/main/resources/mapper/training/TrainingKnowledgePointMapper.xml`
- `src/main/resources/mapper/training/TrainingModuleMapper.xml`
- `src/main/resources/mapper/training/TrainingPlanMapper.xml`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/mapper/training/TrainingTurnMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/main/resources/prompts/training-questioning-repair-v1.txt`
- `src/main/resources/prompts/training-questioning-v1.txt`
- `src/main/resources/prompts/training-replanning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/ProtectedRetrievalControlTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningBudgetTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidateTests.java`

### TR-03C-R4 · F5 预算恢复组合缺陷专项整改交接

- 人工裁决及授权（2026-12-18，来源为本轮用户明确授权）：TR-03C-REVIEW FAIL，F1、F2、F3、F4、F6 CLOSED，F5 OPEN（一项 P2 阻塞缺陷），D5、Evaluation PASS。接受 Study 历史产物回放跳过及其余 Findings 原动态复现缺口裁决。本轮仅授权 F5 暂停恢复组合缺陷整改、必要定向回归及交接，未授权独立复审。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`，开工完整 R3 候选 71 个工程文件，汇总 SHA-256 `26d2356ec9483445b4fa2679b82981665bd5d29ff616f7b0cd1e5428e997ac6a` 一致，暂存区为空，任务 3.1 未勾选、OpenSpec 2/15、G4 NOT STARTED。
- 根因及整改前证据：独立复审真实 PostgreSQL 探针以 Task Chat 累计额度耗尽后的失败 REPLAN 为前提，原链仅结算 1 次 Chat，固定期限未届满；暂停并恢复、追加 Task 额度后原 Retry 返回 INELIGIBLE，相同调整却受理 PENDING 新链，retry_of_execution_id 为空、Chat 消耗 0、固定期限延长。原因是 `TrainingPlanService.replan` 对原链耗尽守卫仅在 expected_state_version 等于当前状态版本时触发，`TrainingRetry` 的普通重试也要求旧源版本与当前版本或单次恢复前版本精确相等，无法区分暂停恢复与真实业务事实替代。R4 首先建立等价可重复 PostgreSQL 用例 `replanBudgetSurvivesPauseAndAllowsOnlyTheOriginalChainAfterAllowance`，只增加测试、原生产候选保持，`target/r4-reproduction.log` 实际 1 项失败、0 错误、0 跳过（新增额度后原实现错误受理相同 REPLAN，断言期望拒绝，原日志行 3381）。与独立探针一致，完成整改前动态复现。
- F5 专项实现：仅修改 `TrainingPlanService.java`、`TrainingRetry.java` 和既有 `TrainingPersistenceTests.java`。复用原 REPLAN `planningBasis`、Task 行锁、最新业务事实选择及原链预算协议，统一校验 REPLAN 动作和续步、owner/task、TRAINING 合法位置、实际来源、无未处理 ANSWERED、生效确认计划版本、当前草稿版本与修订以及最新计划版本。当前 Task 状态机在保持同一全局最新业务事实的前提下，暂停/恢复成对推进状态版本，额度追加不推进状态版本；通过非负偶数版本差和上述持久基准联合识别仍适用原链。普通非 REPLAN 重试的状态版本守卫及已关闭 F1 首题承接规则保留，REPLAN 仍须通过全局最新 Execution、终态、唯一后继、当前请求版本 CAS、来源、节点与 Task/原链预算守卫。最新 REPLAN 原链仍适用时，独立新链只能在固定期限或必要原链额度真正耗尽后受理，耗尽判断使用原持久输入；Task 单独不足时仍拒绝新链，追加后可沿原链按最新 Task 状态版本合法受理。原 chainId、deadline_at、累计已知/未知消费、恢复次数及固定检索策略沿原协议继承，不改原请求、原业务版本和原终态。真实草稿拒绝/编辑等产生的新业务事实及已失效基准阻止旧链复活；代次、Checkpoint 与过期写入守卫保持。未引入新持久化字段、迁移或设计变更。已检查共享入口：普通 Resume 自动续步、ResumeAndRetry 和显式 Retry 使用同一守卫；GENERATE_PLAN、REGENERATE_PLAN A/B/C 所在的 PLANNING / PLAN_REVIEW 不支持暂停，现有精确状态版本资格不扩展；其他重试路径不放宽。
- 专项验证：GENERAL 用例以真实创建受理和已确认计划、当前草稿及 WAITING_ANSWER 夹具开始，原链预占/结算 1 次 Chat，使用真实换代取得 recovery_count=1；Task Chat 额度不足导致原链失败。验证显式 ResumeAndRetry 不足时事务回滚、普通 Resume 无活跃执行、再次暂停恢复、追加额度、拒绝过期请求版本及相同/不同调整的新链。两个不同请求 ID 的 Retry 与 REPLAN 并发竞争只产生一个合法后继，胜出请求重复重放同一 Execution，比较原预算 JSONB、Chat=1、固定期限、恢复次数、Task 累计 300，断言旧代次结算及 Checkpoint 均被拒绝。真实拒绝草稿后旧原链不可重试，新业务可创建新链，并验证合法 ResumeAndRetry 与同键重放。两个参数化场景实际消耗 4 次 Chat 或原链期限到期，经暂停恢复仍合法受理独立新链；Task 已知消费和旧终态保留，另验基准修订失效时旧链不可恢复。LOCAL 在既有真实 PostgreSQL、Embedding/Chat/Rerank 与 Elasticsearch HTTP Stub 场景补测：原 REPLAN 发送 1 次 Chat 后 Task Chat 额度耗尽、可选修复未发送；暂停恢复无续步与额外 Chat，追加后拒绝调整后的独立新链，原 Retry 继承完整预算/策略 HYBRID_RRF、期限与前驱，实际再发送 1 次 Chat 并成功，原链累计 Chat=2、Retrieval=2。首轮 `target/r4-specialized.log` 4/4 通过，最终补齐显式恢复、失效基准等断言后执行下述集中定向回归。
- 最终候选 `target/r4-final-regression.log` 24 项全部通过、0 失败、0 错误、0 跳过（TrainingPersistenceTests 21 项真实 PostgreSQL，TrainingPlanningBudgetTests 3 项组件测试）；使用真实 Redis 7.4.11 取消代次测试及本地 HTTP Stub，未调用真实供应商。覆盖 F5 原缺陷、真实原链耗尽/期限、LOCAL 策略及既有 A/B/C/REPLAN 额度与原输入防绕过；F1 首题承接、真实替代与原答未处理；F2 直接编辑遗漏 key、人工裁决及完整 GENERAL 换版链路；TR-02 最新真实事实、暂停原答恢复、预算继承、扫描恢复/代次及首次报告新链；D5 固定策略兼容。此前专项与最终结果相交，不重复累加测试数量。未机械重复 R3 全部 307 项，其他已关闭 Findings 和共享组件沿用人工接受的有效证据。

实际验证命令（日志对应）：

```powershell
mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#replanBudgetSurvivesPauseAndAllowsOnlyTheOriginalChainAfterAllowance" test
mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#replanBudgetSurvivesPauseAndAllowsOnlyTheOriginalChainAfterAllowance+replanAfterPauseAllowsNewChainOnlyWhenOriginalBudgetOrDeadlineEnds+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence" test
mvn.cmd -DskipFrontend "-Dtest=TrainingPersistenceTests#replanBudgetSurvivesPauseAndAllowsOnlyTheOriginalChainAfterAllowance+replanAfterPauseAllowsNewChainOnlyWhenOriginalBudgetOrDeadlineEnds+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume+restartFirstQuestionResolvesOnlyTheLatestValidDraftContinuation+unansweredAssessmentBlocksDraftRejection+manualIdentityAdjudicationIsRevisionBoundAndCannotOverrideExactMatches+draftOmittedPointKeyMustPreserveExactIdentity+generalEditedPlanAndProductionReplanningDeliverOnlyRequiredQuestions+rejectedDraftRetainsExplicitRegenerationAcrossAnExhaustedFailure+generalPlanningUsesProductionWorkerAndPersistsBudgetBeforeEveryHttpSend+budgetInheritsAttemptsPendingAndUnknownAcrossRecoveryAndRetry+retryNeverFallsBackToSupersededFreeText+pauseWaitsForCancellationAndResumesTheAcceptedAnswer+redisCancelsOnlyTheMatchingWorkerGeneration+trainingStrategyIsPinnedAcrossRecoveryAndRejectsInvalidConfiguration+firstReportCanBeExplicitlyRegeneratedAfterOriginalChainEnds,TrainingPlanningBudgetTests" test
mvn.cmd -DskipFrontend spotless:apply
mvn.cmd -DskipFrontend spotless:check
openspec validate add-knowledge-training --strict
```

- 工程检查：Spotless apply/check（`target/r4-final-spotless-apply.log`、`target/r4-final-spotless-check.log`）、Git 完整候选和空白检查、OpenSpec Strict Validate。Migration、Main Specs、Delta Specs、已批准 Design 及 Evaluation 样本均保留开工状态；Planning/Question 样本原始 SHA-256 仍分别为 `8b255406b4f01cde219d6d8bed30c9d759efd3788d221cc3cb767a42991ba873`、`53e8e9e56527622047ea5f06ad06d81b1dade21ee56568d23ad1abc276af7c41`。未调用真实模型、执行 Maven clean、全量 Maven verify、独立复审、Git 提交、推送或合并。已知限制：该续步资格判定依赖当前 Task 3.1 状态机和已批准的全局最新业务事实守卫，后续真实导航/位置变更仍按既定协议记录业务事实；原 R3 已批准来源竞争窗口、真实模型评估等限制保持。没有发现本轮授权范围内未解决的实现缺陷，F5 FIXED 待独立复审关闭。原 F1/F2/F3/F4/F6 CLOSED、D5/Evaluation PASS 沿用人工裁决，不重新开启。任务 3.1 未勾选，OpenSpec 2/15，G4 NOT STARTED，TR-03C 整体门禁 FAIL。
- TR-03C-R4 COMPLETE。READY FOR TR-03C-REVIEW-2 YES。TR-03C-REVIEW-2 AUTHORIZED NO。等待独立复审授权。
- 完整工程候选 71 个文件，全部 R3 路径保留。按 B.3 规则排序拼接 UTF-8 Git 路径、NUL 与文件原始字节 SHA-256 二进制值，汇总 SHA-256 `a8ede88e3f25e6d7352774539e41519e3ff6b05eb8c6b9b2dc616b4cb8efe6de`，正式 Artifact 与临时测试日志排除，暂存区为空。

- `evaluation/p6/dataset/planning.jsonl`
- `evaluation/p6/dataset/questioning.jsonl`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/AiCallControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/SharedEmbeddingService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/DeadlineElasticsearchTransport.java`
- `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/elasticsearch/EsIndexRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/RetrievalService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordChunkRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/keyword/KeywordSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/rerank/RerankService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorRetriever.java`
- `src/main/java/com/lnjecit/knowledge/assistant/retrieval/vector/VectorSearchRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingExecutionMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingKnowledgePointMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingModuleMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingPlanMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTaskMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/mapper/TrainingTurnMapper.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingExecutionRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTaskRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingTurnRepository.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentAllowance.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingBudget.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContinuation.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingFreeTextAnswer.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingInput.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingLocalContext.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPendingQueue.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPointIdentity.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPositionChange.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidate.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestioningNode.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRecovery.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingReportCheckpoint.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetry.java`
- `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingWorker.java`
- `src/main/resources/application.yml`
- `src/main/resources/mapper/training/TrainingExecutionMapper.xml`
- `src/main/resources/mapper/training/TrainingKnowledgePointMapper.xml`
- `src/main/resources/mapper/training/TrainingModuleMapper.xml`
- `src/main/resources/mapper/training/TrainingPlanMapper.xml`
- `src/main/resources/mapper/training/TrainingTaskMapper.xml`
- `src/main/resources/mapper/training/TrainingTurnMapper.xml`
- `src/main/resources/prompts/training-planning-repair-v1.txt`
- `src/main/resources/prompts/training-planning-v1.txt`
- `src/main/resources/prompts/training-questioning-repair-v1.txt`
- `src/main/resources/prompts/training-questioning-v1.txt`
- `src/main/resources/prompts/training-replanning-v1.txt`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/ProtectedRetrievalControlTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/TrainingModelTransportTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanCandidateTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanningBudgetTests.java`
- `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCandidateTests.java`

### TR-03D · 阶段验收及 Git 收尾

- 人工最终验收及授权（2026-12-18，来源为本轮用户明确接受 TR-03C-REVIEW-2 结论并授权 TR-03D）。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，父提交 `8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。开工核对完整工程候选 71 个路径及原始字节汇总 SHA-256 `a8ede88e3f25e6d7352774539e41519e3ff6b05eb8c6b9b2dc616b4cb8efe6de` 一致，完整路径清单见 R4 交接；暂存区为空，远端功能分支直接核验指向上述父提交。授权范围仅为本阶段验收记录、任务 3.1 关闭、本地提交及功能分支推送。
- TR-03A 已批准实施细则，TR-03B.1～B.5 完成结构化 GENERAL/LOCAL 计划生成、规范化创建输入及历史兼容、聚合读取、草稿 CAS、直接编辑、重生成 A/B/C、训练中 AI Replanning、稳定身份及人工裁决、首次确认及跨版本生效位置、保留和关闭历史待答题、首题生成和取消/失败/重启恢复、LOCAL 授权来源依赖及三层预算。确认与所需续步原子提交，首题不写占位 Turn，合法恢复无需重复确认且只交付一道真实题；已有评估及掌握事实保留。Planning/Question 样本准备完成。任务 3.1 的实施、阶段验收范围及 Design §10、适用 Delta Specs、AC-01～04/10/12 的必需覆盖满足交付条件。
- TR-03C 初次 STANDARD Review FAIL；R0 人工批准 D1～D5，R1 完成旧创建请求兼容（F4）、异常模型结束状态（F6）及独立固定检索策略 D5，R2 完成稳定身份（F2）和失败首题续步承接（F1），R3 完成 LOCAL 来源资格与保守依赖并集（F3）、统一规划预算及原链资格（F5）、Evaluation 样本整改和集中联验。独立 TR-03C-REVIEW 关闭 F1/F2/F3/F4/F6，D5、Evaluation PASS，新发现暂停恢复后 REPLAN 原链预算绕过 P2，F5 OPEN、整体 FAIL，真实 PostgreSQL 探针确认。R4 专项修复该缺陷，保留最新业务事实、持久基准、状态版本 CAS、唯一后继、固定期限及累计预算/策略；独立 TR-03C-REVIEW-2 核验整改前动态复现、最终候选以及必要影响回归，裁决 PASS、F5 CLOSED、无新增 Findings。人工接受上述最终复审结论。F1～F6 全部 CLOSED，D5、Evaluation PASS，TR-03C 最终门禁 PASS。
- 验收证据沿用各阶段已核验日志和交接。R3 集中定向回归 307 项中 306 通过、0 失败、0 错误、1 跳过，后续最终工程候选 19 项定向复测全部通过；R4 最终工程候选 24/24 项通过（21 项真实 PostgreSQL，3 项预算组件，使用必要的真实 Redis 7.4.11 及本地 HTTP Stub），其中包含前轮重复验证的场景，按各证据适用候选及实际范围沿用，不累加为独立用例总数。两轮独立复审核对代码、实际断言及验证产物；首轮独立探针实际确认 F5 剩余缺陷，R4 修复前等价测试失败、修复后同场景通过，其他已关闭 Findings 的 R2 测试编译失败和 R3 未运行旧候选动态复现的证据缺口已依据源码路径、最终关键触发断言及适用测试由人工接受裁决。StudySynthesisTests `revalidatesCompleteSavedV3OutlineWithoutInvokingAChatModel` 因 `study.replay.v3` 属性未启用而跳过，经独立复审及人工接受为非本阶段阻塞项。当前轮未重新执行 Maven 测试。
- Evaluation 验收保持 Planning 8 条（GENERAL 5、LOCAL 3）、Question 12 条、正式总量规划 116 条；PL-05 的事务传播、回滚及异常资料与 Gold 对齐，PL-07 为 LOCAL Replanning 且保留累计 ACK 身份与新增重传场景，PL-08 GENERAL 语义替换保持。两个样本文件 SHA-256 分别为 `8b255406b4f01cde219d6d8bed30c9d759efd3788d221cc3cb767a42991ba873`、`53e8e9e56527622047ea5f06ad06d81b1dade21ee56568d23ad1abc276af7c41`。样本结构和人工语义依据核对通过，真实模型语义质量等待后续授权评估。
- 完整收尾提交范围为已验收的 71 个工程文件、此前已批准的 `design.md` 及本 `tasks.md`，共 73 个路径。当前轮收尾增量仅为任务 3.1 勾选及本验收记录，工程候选原始内容和批准 Design 保持开工状态。核对完整跟踪/未跟踪差异及凭据格式、测试占位值、配置范围，提交范围内无新增真实凭据、本地配置、实验产物及无关文件；Git 空白检查及 OpenSpec Strict Validate 通过。授权提交信息 `feat(p6): 完成知识训练计划管理与首题生成`，提交后核验父提交、完整路径、工作区并推送 `feature/p6-knowledge-training`，本地与远端最终提交指向由本轮 Git 核验结果记录。Main Specs、Delta Specs、Migration 保持。
- 已知限制及后续验收：保留批准的来源资格事务至 HTTP 发送间竞争窗口、计划级保守派生依赖、自然语言身份由人工裁决及实际模型 Token 估算边界；后续导航与位置变更应沿已批准的最新业务事实守卫协议。真实供应商模型语义质量、线上 Elasticsearch、性能、成本及实际供应商消耗未验证，按 TR-09 与适用后续授权验收；正式交互评估、动态决策、历史、报告、HTTP/API 和浏览器产品化由后续任务实现与验收。任务 3.2 承接 M1 FULL Review、集中回归和完整 Maven verify，并验证首次交互和恢复一致性。本轮无真实模型调用、M1 FULL Review、Maven 回归、TR-04 实施、Main Spec 同步、归档或 main 合并授权。
- 阶段验收通过，任务 3.1 完成并勾选，OpenSpec 3/15，任务 3.2 未勾选，G4 NOT STARTED。TR-03 CLOSED。READY FOR M1 ACCEPTANCE YES。M1 ACCEPTANCE AUTHORIZED NO。TR-03D 的 Git 收尾结果以本轮提交与远端核验为准，完成后停止，等待 M1 整体验收授权。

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
