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
- [x] 3.2 M1 FULL Review 与集中回归，确认首次交互和恢复一致性。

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

### M1 ACCEPTANCE FAIL · M1-R1 整改交接（2026-12-19）

- 人工裁决及授权来源为本轮用户明确授权。M1 整体验收 FAIL，四项阻塞 Findings 获人工接受。本轮仅授权整改 M1-F01、M1-F02，Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `ee87962d3740fe04c8edffcf2536b7f709998fb7`，开工时工作区及暂存区干净、OpenSpec 3/15、任务 3.2 未勾选、G4 NOT STARTED。原验收本地日志 `target/m1-acceptance-verify.log` 记录 Surefire 921 项、0 失败、0 错误、12 跳过，之后 npm ci 因 esbuild.exe EPERM 中止；`target/m1-acceptance-failsafe.log` 记录 Failsafe 66 项、2 失败、0 错误、0 跳过，两项 DatabaseIT 断言期望 Flyway 21、实际 22。合计 987 项，973 通过、2 失败、12 跳过，均为原验收证据。
- 四项 Findings 状态：M1-F01（P1，原首题及 ANSWERED 答卷恢复资格被普通 FREE_TEXT 替代）；M1-F02（P2，模块稳定身份丢失且缺少人工裁决）；M1-F03、M1-F04 均为人工接受的未关闭阻塞项，本轮无整改授权，具体 Finding 正文以原 FULL Review 为准，本轮授权未提供其编号对应的详情。
- F01 整改前动态复现：`target/m1-r1-reproduction.log`，在原生产类上使用真实 PostgreSQL 执行 `freeTextCannotSupersedeUndeliveredFirstQuestion` 与 `unansweredAssessmentBlocksDraftRejection` 的失败/取消参数场景，4 项均触发期望拒绝却被实际受理的断言，4 失败、0 错误、0 跳过。整改在 `TrainingAdmission.checkNewCommand` 的 Task 锁内、幂等优先及状态版本/活跃守卫之后、创建 Execution 前检查未处理 ANSWERED；自由文本复用 `TrainingDraftContinuation.resolve` 检查当前实际绑定与全局最新有效首题续步（包含草稿操作承接以及已耗尽但仍需显式 Restart 的原链）。Retry、Restart、队列及 Checkpoint 资格和代次协议沿用已批准实现。保护范围为新受理，已有被历史非法事实破坏的链未做数据修复。
- 其他入口核对：REPLAN/直接编辑/拒绝草稿已有未处理答卷拒绝及首题续步承接，确认换版已有答卷守卫并按合法新版本或原续步处理；暂停/恢复及取消按既有恢复逻辑，追加额度回执由 `findLatest` 明确排除。显式提前结束依据 Design D4 和生命周期 Scenario 合法结束任务，允许形成结束事实。后续意图识别及导航按 Task 4.1 实施。未发现本轮普通新命令范围内另一个需要修改的同类入口。
- M1-F02 未完成，按人工授权的设计缺口停止相关实现。`TrainingDraftContent.materialize` 仅用 `existingModuleKey` 获取旧模块，省略 key 会分配新 UUID，原 FULL Review 已确认相同 Replanning 内容也丢失身份。现行 `TrainingPointIdentity.Review` 的 `pending` 和 `TrainingQuestionCheckpoint.IdentityDecision` 可承载候选 UUID 与续接 UUID，但同一持久化 `identityReview` v1 的 `origins` 为 `Origin(pointKey, planVersion, title, objective)`，读侧 `TrainingPlanService.IdentityOrigin` 同样仅表达知识点，`validateDraft`/`adjudicate` 只识别知识点，确认事务仅替换知识点。直接编辑未确认草稿时旧模块可能已被覆盖或删除，单靠当前快照、已确认版本和通用 UUID 裁决无法重建该原模块内容并校验合法续接范围。模块级历史来源、类型隔离和连续编辑中的待裁决原始身份需要可持久化且可投影的表示，任意把模块 UUID 写入 `pointKey` 或新建模块独立裁决协议均超出当前已实现协议。等待人工确认能否在同一 `identityReview` 及 `identityDecisions` 中补充模块原始身份表达、兼容既有 v1 草稿并同事务确认模块 key（现 `TrainingModuleMapper.update` 不更新 `module_key`）。依据 Design §2.1、§10.3，确定性匹配及歧义须统一保障，因此本轮保留 F02 生产代码，原缺陷和模块专项验收缺口仍存在；后续需要覆盖直接编辑及 AI Replanning、完整匹配、遗漏 Key、重排、新增、冲突、未知/重复/跨任务 Key、人工裁决与知识点成果/历史保护。沿用原 FULL Review 动态证据，本轮未重跑 F02 缺陷探针或模块专项测试。
- F01 验证：首次整改后 `target/m1-r1-regression-initial.log` 共 16 项、13 通过、3 错误（两个 Restart 场景的旧夹具初始难度非法，额度测试直接生成下一题而旧答卷仍待处理）。修正仅涉及测试夹具，逐次断言正式回答失败的考察计数及已接受状态，再模拟合法恢复评估后推进。最终 `target/m1-r1-final-regression.log` 为真实 PostgreSQL 16/16 通过、0 失败、0 错误、0 跳过，含本地 HTTP Stub，无真实模型调用。覆盖原首题失败/取消、非法 FREE_TEXT 无执行及业务序号/状态版本/预算副作用（比较 Task、Execution、Turn 完整行）、原 Retry 与新文本竞争、唯一后继及同键重放、耗尽后显式 Restart、实际交题、草稿拒绝后的承接、真实业务事实替代守卫、ANSWERED 评估失败/取消后的原评估恢复、WAITING_ANSWER 合法文本及过期同键重放、换版保留历史题、回答事务回滚、正式考察计数与追加额度、暂停恢复及迟到执行代次。最终执行命令如下，覆盖范围内 F01 与 Design §3.4、§10.1 及适用 Delta Specs 一致，待独立复审。

```powershell
mvn.cmd -DskipFrontend '-Dtest=TrainingPersistenceTests#freeTextCannotSupersedeUndeliveredFirstQuestion+unansweredAssessmentBlocksDraftRejection+confirmationSurvivesFailureAndRetryDeliversOneQuestion+restartFirstQuestionResolvesOnlyTheLatestValidDraftContinuation+firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume+retryNeverFallsBackToSupersededFreeText+answerReplayPreservesOriginalVersionAndInteraction+competingAdmissionsClassifyRequestTaskAndOwnerConflicts+pauseWaitsForCancellationAndResumesTheAcceptedAnswer+failedAnswerRollsBackPendingAndDoesNotDispatch+revisionKeepsHistoricalQuestionAcrossTwoVersionsAndAcceptsItsAnswer+formalAssessmentLimitSurvivesRetriesAndAllowsAnExplicitAddition+questioningCancellationTimeoutAndLogicalBudgetExhaustionFenceOldGeneration' test
```

- 工程检查：限定两个 Java 文件 Spotless apply（`target/m1-r1-spotless-admission.log`、`target/m1-r1-spotless-test.log`），最终 Maven validate 阶段 Spotless check 通过（553 个 Java 文件）；Git 空白检查、完整候选范围、OpenSpec Strict Validate。未运行真实模型、全量 Maven verify、前端构建、独立复审、Git commit/push/merge；未修改 Migration、Main Specs、Delta Specs、已批准 Design 或 Evaluation 样本，未实施 TR-04 及后续任务。原 M1 前端 EPERM 及 DatabaseIT 两项失败保留待后续授权处置。
- 完整候选为下列两个工程文件及本 `openspec/changes/add-knowledge-training/tasks.md`，无新增文件、无暂存。沿 TR-03 既有算法对工程文件按 Git 路径排序，拼接 UTF-8 路径、NUL、各文件原始字节 SHA-256 二进制值，工程候选汇总 SHA-256 `42482952e1900ef6cfbefaec3279a144ad2a673cefe92f609e710f39e655511d`。本交接文档及临时日志排除于工程指纹，含交接文档的完整候选指纹在本轮最终报告另行提供。

  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
  - `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`

- 状态：M1-F01 已整改待独立复审；M1-F02 未完成；M1-F03、M1-F04 OPEN。M1-R1 INCOMPLETE。M1 ACCEPTANCE FAIL。OpenSpec 3/15，任务 3.2 未勾选，G4 NOT STARTED。READY FOR M1-R2 NO。M1-R2 AUTHORIZED NO。等待人工裁决模块裁决持久化协议及后续授权。

### M1-R1-CONTINUE · D1.1～D1.6 模块稳定身份协议 V2

- M1-R1-CONTINUE 人工授权（2026-12-19）：D1.1～D1.6 冻结，正式 Design §11 同步，任务 3.2 仅继续实施 M1-F02，保留 F01 及已核验的 16/16 定向回归。TR-08 承接 MODULE/POINT 统一裁决正式 API、工作台、V1 需重新生成/编辑提示及版本冲突交互。OpenSpec 3/15，G4 NOT STARTED，M1 ACCEPTANCE FAIL。

- 开工核验分支 `feature/p6-knowledge-training`、HEAD `ee87962d3740fe04c8edffcf2536b7f709998fb7`、原 R1 三个路径及完整 SHA-256 `0ea73e1ba37e7fc83e1e0128b25c4842c2f19b1b0bd26272d23648fb023d7500`、两个工程文件 SHA-256 `42482952e1900ef6cfbefaec3279a144ad2a673cefe92f609e710f39e655511d` 均相符，暂存区为空。F01 `TrainingAdmission.java` 原始 SHA-256 `4ad9b73f844ba44392f9c9c861f50d9e0f6e17eb87c31f3be39f2c5165a7a940` 保持，原 16/16 证据和未关闭的 F03/F04 记录沿用，后续本轮集中回归再次覆盖 F01。
- F02 整改前复现：原 FULL Review 的 AI Replanning 动态证据沿用，并使用上轮 R1 已编译生产类、仅将现有 `draftOmittedPointKeyMustPreserveExactIdentity` 增加完全一致模块 UUID 断言的临时测试编译至 target，真实 PostgreSQL 执行结果 `target/m1-r1-v2-reproduction.log` 1 项、1 失败、0 错误、0 跳过，实际与期望模块 UUID 不同，符合原 Finding。最终保留该断言及真实 AI Replanning HTTP Stub 等价场景。
- 已实施：`TrainingIdentity` 取代 POINT 专属身份解析器，MODULE/POINT 共用原始身份、候选、待裁决、最终校验及裁决生命周期，分别维护合法 key、确定性规范化标题/目标和历史保护。模块优先级、目标深度、重排及点增删不参与模块身份比较。明确新增使用 Java UUID，未匹配旧模块的语义变化待人工裁决，合法延续或新建由同一确认事务处理。拒绝未知、重复、冲突、跨任务及已移除历史模块身份，裁决不可覆盖确定性规则。模块替换仍可保留跨模块点身份和当前题。`TrainingDraftContent` 共用物化逻辑，`TrainingPlanService` 显式双读/新写、绑定及来源复核、读侧投影；`TrainingQuestionCheckpoint.IdentityDecision` 增加可选类别（省略沿用 POINT），重复/跨类/过期/未知决定拒绝；`TrainingModuleMapper.update` 同事务更新草稿模块 key，`TrainingPlanRepository` 读取受归属约束的已确认模块历史。确认失败整体回滚。保留历史快照、Mastery、正式考察次数、位置、原题和 F01 首题/ANSWERED 保护。
- V2 实际契约与正式 Design §11 一致：`Execution.result.identityReview` 包含 `schemaVersion=2, taskId, planVersion, draftRevision, candidates[], origins[], pending[]`；前两数组元素 `kind,key,planVersion,title,objective`（MODULE 的 objective 为 description），pending 元素 `kind,candidateKey,possibleContinuations`；确认 `identityDecisions` 元素 `kind,candidateKey,continuedKey`，null 表示新身份，原省略 kind 的 POINT 指纹兼容，实际临时指纹探针 `target/m1-r1-v2-fingerprint.log` PASS（旧两字段结构与当前无 kind 的确认指纹完全一致，MODULE 类型参与指纹）。候选最终实际内容及草稿绑定复核，V1 只读转换旧 POINT origin/pending；当前草稿再编辑/生成写 V2，V1 直接确认用历史确认快照或实际生成回执绑定的已拒绝基准确定性恢复，未编辑初始独立计划及可核验 C 路径新计划可确认；无法恢复的模块身份标记 `identityRequiresRebuild` 并拒绝直接确认。旧 V1 历史回执和快照不回写。内部 `legacyFresh` 不写入 V2 JSONB。
- 验证：首轮 `target/m1-r1-v2-specialized.log` 真实 PostgreSQL 18/18 通过；增加冲突/重复模块引用、独立新增、重编辑及重启、真实数据库回执失败后混合裁决回滚等断言后，`target/m1-r1-v2-final-regression.log` 49/49 通过（33 项真实 PostgreSQL，16 项 PlanCandidate/RequestIdentity 组件），0 失败、0 错误、0 跳过。覆盖原 F01 16 项影响范围、模块/点独立匹配、AI/直接重排、合法/非法裁决、历史与完成点、旧草稿、预算、LOCAL 来源、CAS 和确认/答题竞态。之后补齐 V1 受保护已拒绝基准恢复及独立 C 路径，首次 `target/m1-r1-v2-legacy-initial.log` 16 项中 7 通过、9 错误，根因为 Jackson 3 对内部被忽略的 primitive boolean 仍要求非 null，导致 V2 读取失败；已修复为按冻结字段显式读写，内部标记不参与持久协议。最终 `target/m1-r1-v2-legacy-final.log` 真实 PostgreSQL **16/16** 通过、0 失败、0 错误、0 跳过，覆盖 V1 B/C、直接确定性恢复及无法恢复的拒绝、重编辑、重启、混合裁决回滚、AI Replanning、LOCAL 来源与重生成、F01 原首题及原答卷保护。集中及最终验证使用本地 HTTP Chat/Embedding/Rerank/检索 Stub、真实 PostgreSQL（必要代次验证复用原实现），无真实供应商请求；以上多组证据相交，不累加为独立用例数。未机械重复 987 项。
- 复现及回归命令（原缺陷临时编译使用上轮 R1 `target/classes`，其余为当前生产代码的 Maven 定向测试）。

```powershell
mvn.cmd -DskipFrontend '-Dtest=TrainingPersistenceTests#draftOmittedPointKeyMustPreserveExactIdentity' surefire:test
mvn.cmd -DskipFrontend '-Dtest=TrainingPersistenceTests#draftOmittedPointKeyMustPreserveExactIdentity+modulePointV2AdjudicationIsAtomicAndPreservesTrainingFacts+legacyModuleDraftRequiresRebuildOrRestoresDeterministicIdentity+moduleNewIdentityAndHistoricalReferenceProtection+unresolvedModuleOriginSurvivesReeditingAndRestart+generalEditedPlanAndProductionReplanningDeliverOnlyRequiredQuestions+editingAndRejectingOneRevisionCannotBothCommitAndCrossModuleMovesKeepRows+manualIdentityAdjudicationIsRevisionBoundAndCannotOverrideExactMatches+unresolvedUnconfirmedDraftIdentityRetainsOriginalContentAcrossRestart+historicalRemovedIdentityAndCompletedPointCannotBeRecreatedUsingFreshKeys+firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume+restartFirstQuestionResolvesOnlyTheLatestValidDraftContinuation+freeTextCannotSupersedeUndeliveredFirstQuestion+unansweredAssessmentBlocksDraftRejection+revisionCompetesWithDraftEditOrPause+revisionKeepsHistoricalQuestionAcrossTwoVersionsAndAcceptsItsAnswer+confirmationSurvivesFailureAndRetryDeliversOneQuestion+retryNeverFallsBackToSupersededFreeText+answerReplayPreservesOriginalVersionAndInteraction+competingAdmissionsClassifyRequestTaskAndOwnerConflicts+pauseWaitsForCancellationAndResumesTheAcceptedAnswer+failedAnswerRollsBackPendingAndDoesNotDispatch+formalAssessmentLimitSurvivesRetriesAndAllowsAnExplicitAddition+questioningCancellationTimeoutAndLogicalBudgetExhaustionFenceOldGeneration+rejectedDraftRetainsExplicitRegenerationAcrossAnExhaustedFailure+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+revisionRollsBackActivationAndQuestionClosureIfReceiptInsertFails+revisionAndFormalAnswerCannotBothWinTheSameVersion+revisionWithNoEligibleNewPointPreservesOriginalPlanAndQuestion,TrainingRequestIdentityTests,TrainingPlanCandidateTests' test
mvn.cmd -DskipFrontend '-Dtest=TrainingPersistenceTests#legacyRegeneratedModuleUsesProtectedBasisOrFreshPlan+legacyModuleDraftRequiresRebuildOrRestoresDeterministicIdentity+moduleNewIdentityAndHistoricalReferenceProtection+unresolvedModuleOriginSurvivesReeditingAndRestart+modulePointV2AdjudicationIsAtomicAndPreservesTrainingFacts+draftOmittedPointKeyMustPreserveExactIdentity+generalEditedPlanAndProductionReplanningDeliverOnlyRequiredQuestions+rejectedDraftRetainsExplicitRegenerationAcrossAnExhaustedFailure+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume+freeTextCannotSupersedeUndeliveredFirstQuestion+unansweredAssessmentBlocksDraftRejection+unresolvedUnconfirmedDraftIdentityRetainsOriginalContentAcrossRestart' test
```

- 工程检查：Spotless 定向 apply（`target/m1-r1-v2-legacy-spotless-apply.log`）及最终 Maven validate 阶段全仓 Spotless check 通过，Git 空白、完整候选范围及 OpenSpec Strict Validate 通过。未修改 Main Specs、Delta Specs、Migration、Evaluation 样本或前端；未调用真实模型、执行全量 Maven verify、Git commit/push/merge，未触及 M1-F03、M1-F04 及 TR-04 后续功能。M1 既有前端 EPERM 和 DatabaseIT 失败未复验。自然语言等价性仍由人工裁决；V1 当前草稿无法从已批准基准可靠恢复时明确拒绝确认并要求重建。TR-08 承接正式 API、统一身份裁决工作台、V1 重建提示、请求绑定及错误反馈。
- 完整候选 11 个路径（10 个现存文件和 1 个删除路径，原 `TrainingPointIdentity.java` 由统一 `TrainingIdentity.java` 替代），下列为全部路径。延用历史算法对 Git 路径排序后拼接 UTF-8 路径、NUL 和原始字节 SHA-256 二进制值；工程范围不含 Design、Tasks、临时日志，8 个现存工程文件汇总 SHA-256 `5aede32aa7ff975e43e5f2b798a552296de09223bb1f870458248e9298f9119f`。考虑删除的完整工程指纹采用相同算法，删除路径的内容摘要为 ASCII `DELETED` 后接 NUL 的 SHA-256，汇总 `b9a612933ab5bb30a2d6be8d54284c5f2c776344a3ca5542bf888bbd5f363d8d`。含交接文档的最终候选汇总由本轮最终报告另行提供。

  - `openspec/changes/add-knowledge-training/design.md`
  - `openspec/changes/add-knowledge-training/tasks.md`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingIdentity.java`（新增）
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPointIdentity.java`（删除，统一协议替代）
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
  - `src/main/resources/mapper/training/TrainingModuleMapper.xml`
  - `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`

- 最终状态（覆盖前一 M1-R1 暂停记录）：M1-R1 COMPLETE。M1-F01、M1-F02 已整改待独立复审，M1-F03、M1-F04 OPEN。READY FOR M1-R2 YES。M1-R2 AUTHORIZED NO。M1 ACCEPTANCE FAIL，OpenSpec 3/15，任务 3.2 未勾选，G4 NOT STARTED。等待人工裁决与后续授权。

### M1 ACCEPTANCE FAIL · M1-R2 整改交接（2026-12-19）

- 人工接受 M1-R1 后明确授权 M1-R2，仅整改 M1-F03、M1-F04。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `ee87962d3740fe04c8edffcf2536b7f709998fb7`。开工时暂存区为空；11 个候选路径（10 个现存、1 个删除）完整指纹 `e1260f6ecadc3b2db3de871579795b90e7b413d3e75cbbdf9929dbc23575b3fc`、工程指纹 `b9a612933ab5bb30a2d6be8d54284c5f2c776344a3ca5542bf888bbd5f363d8d` 均与授权一致。除本交接追加外，R1 全部候选逐路径原始字节摘要核对一致，含批准 Design §11、统一 `TrainingIdentity.java` 及 `TrainingPointIdentity.java` 删除标记。
- F03（P2）根因及整改前证据：原 FULL Review 的 1 秒客户端超时及 6 秒 permit 本机 HTTP Stub 已发现普通 Embedding、Rerank 均 TIMEOUT，受保护 Embedding 约 2.26 秒后才 TIMEOUT，受保护 Rerank 约 2.54 秒后成功。新增等价可重复测试初次在整改前生产类运行，`target/m1-r2-reproduction.log` 共 10 项，8 通过、2 失败、0 错误、0 跳过；4 秒延迟 Stub 下受保护 Embedding 等待约 4.02 秒后报 TIMEOUT，受保护 Rerank 返回成功，违反 3 秒宽容上界及 TIMEOUT 断言。普通调用、permit 较短和外层检索较短场景均通过。
- F03 整改依据 Design §4.5、§10.2。`ModelConfiguration` 将同一原客户端配置超时用于 SDK 与受保护拦截器，`DashScopeReranker` 将既有超时传给 `executeProtected`。`ModelCallCancellation.SingleRequest` 在原 permit 上收紧客户端期限，按剩余值设置 OkHttp 整次调用、连接、读取及写入超时，并为实际 Call 设置单调时钟绝对期限；读取响应体、SDK 解析及结果处理均受约束，期限后返回的结果拒绝成功。`TrainingRetrievalControl` 在来源资格复核后从 permit 扣除实际耗时，再与外层检索剩余期限取最小值，耗尽时明确未发送并释放预占。`TrainingCallBudget` 已按资源上限、当前代次及固定原逻辑期限发 permit，`TrainingBudgetedCall` 已扣除预占耗时；本轮复用两者，继续使用原取消注册、底层单次传输、禁止重试和重定向及结算协议。普通非受保护 SDK 及 JDK HTTP 路径按原配置执行；Chat 共用构建器同步使用同一配置值，保留原 Gateway 的有效请求期限及报告 Usage 捕获。无新增传输框架、产品决策或批准设计变更。
- F03 专项及影响回归：`target/m1-r2-regression.log`，`TrainingRetrievalTimeoutTests` 16/16 通过，真实本地 HTTP Stub 的两类资源均覆盖客户端短于 permit、permit 短于客户端、外层检索短于 permit、响应头及响应体延迟、普通调用、正常响应、实际 HTTP 取消和资格复核消耗原 permit。1 秒上限、4 秒延迟、3 秒容差上界，10 个慢响应参数场景测试用例耗时约 1.01～1.06 秒，迟到响应全部拒绝，每个实际发送场景仅一次 HTTP，成功结算 KNOWN、传输失败或取消 UNKNOWN、复核后 permit 耗尽 RELEASED（专项使用真实检索控制及模拟预占回调）。真实 PostgreSQL 回归 `localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence` 复核生产 Worker、Embedding/Rerank 发送前持久预占、实际成功及未知占额、策略继承和失权防护；`budgetCommitsBeforeSendAndSettlesActualUsageOnce`、`budgetInheritsAttemptsPendingAndUnknownAcrossRecoveryAndRetry`、`budgetRecordsCancelledUsageAndBlocksCallsAfterActualOverrun`、`recoversExpiredGenerationOnceAndPreservesLogicalDeadline` 复核取消结算、逻辑期限、原链及有限重试。`TrainingModelTransportTests` 复核禁止重定向和重复发送、实际取消及 permit，`ProtectedRetrievalControlTests` 和 `ModelCancellationTests` 复核共享控制及取消。`EmbeddingHttpStubTests`、`RerankTests`、`QueryEmbeddingTests`、`RerankServiceTests`、`RetrievalServiceTests`、`RetrievalDefaultStrategyTests`、`MemoryRecallServiceTests`、`StudyKnowledgeToolsTests` 覆盖普通调用、RAG、Study 和 Memory V2 的共享检索边界；Research MCP 配置及传输入口不使用 Training 的受保护作用域，共享普通模型调用路径适用上述回归，未执行 Research 独立端到端验收。
- F04（P2）根因及整改前证据：原 `target/m1-acceptance-failsafe.log` 中 DatabaseIT 的 `upgradesMemoryFromV19AndMapsEmbeddingSeparately`、`upgradesV8AndPersistsConversationsAndMessages` 迁移实际至 V22，但最终版本断言仍期望 21 并中断后续数据保护断言。本轮仅更新这两处最终版本期望为 22。核对其他 Flyway 最终版本断言，保留 `rollsBackV22WhenV21HasDuplicateActiveOwners` 对 V22 失败回滚后 V21 的有意断言、`target("21")` 中间状态及其他历史目标版本。Migration 与原全部数据保护断言一致。
- F04 专项：`mvn.cmd -DskipFrontend "-Dit.test=DatabaseIT#upgradesMemoryFromV19AndMapsEmbeddingSeparately+upgradesV8AndPersistsConversationsAndMessages" failsafe:integration-test failsafe:verify`，`target/m1-r2-flyway.log`，真实 Testcontainers PostgreSQL 17.6（pgvector 镜像），2/2 通过、0 失败、0 错误、0 跳过。日志确认 V19→V22、V8→V15→V22，原后续断言完整执行：Memory 原始行和历史 trace 保留、状态/版本初始化、账号开关、Embedding 独立读写和归属/修订守卫、约束及更新时间保护；Conversation、Message 历史行、归属、读取、旧 trace 行为、约束及后续持久化均通过。额外真实 PostgreSQL `migratesFreshDatabaseAndValidatesIndexes`、`upgradesV20AndPreservesDataAndChecksums`、`upgradesV21AndPreservesChecksums`、`rollsBackV22WhenV21HasDuplicateActiveOwners` 4/4 通过，覆盖新库、历史校验和、V22 成功与失败回滚。
- 本轮定向 Surefire 共 187 项（含上述 16 项专项及 9 项真实 PostgreSQL TrainingPersistenceTests），0 失败、0 错误、0 跳过；定向 Failsafe 2 项，0 失败、0 错误、0 跳过。最终候选合计 189 项通过。Spotless、Git 完整候选及空白检查、OpenSpec Strict Validate 通过。未重复 R1 全组回归及 M1 全量 987 项，未执行全量 Maven verify、真实模型、真实线上 Elasticsearch 或前端构建。沿用已批准来源资格至实际 HTTP 发送间竞争窗口。超时与取消用可重复本地 Stub 及真实数据库验证，真实供应商延迟、模型语义质量和性能目标仍待适用验收。最终工程验收前需保持 Java 21、Maven、Docker/Testcontainers 与所需镜像/服务可用，关闭模型在线授权；原全量验收 npm ci 受 `frontend/node_modules/@esbuild/win32-x64/esbuild.exe` 占用导致 EPERM，当前观察到该路径仍有 esbuild 进程，最终验收前需协调停止占用的前端服务并确认 npm ci 可正常运行。本轮没有停止已有用户进程。
- 最终候选共 17 个路径、16 个现存文件和 1 个删除文件，工程候选 15 个路径。沿用 R1 含删除标记算法，按 Git 路径排序，拼接 UTF-8 路径、NUL、原始文件字节 SHA-256 二进制值，删除路径摘要采用 ASCII `DELETED` 后接 NUL 的 SHA-256，再对拼接结果求 SHA-256。最终工程候选汇总 `08ede163e2dc957073191327c9891b90e8a5901241204c6fa22918ec48c46066`；写入本交接前包含原 tasks.md 的完整候选汇总 `ff2b0dee172f2d004a6b9dc9d49f88941a2107977956d9ffef7cf8f6622f6502`。由于本文件自身参与完整候选指纹，交接写入后的最终完整汇总在本轮最终报告提供。全部路径如下。

  - `openspec/changes/add-knowledge-training/design.md`
  - `openspec/changes/add-knowledge-training/tasks.md`
  - `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingIdentity.java`（R1 新增）
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPointIdentity.java`（R1 删除）
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
  - `src/main/resources/mapper/training/TrainingModuleMapper.xml`
  - `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/DatabaseIT.java`
  - `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`
  - `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalTimeoutTests.java`（R2 新增）

- 最终状态：M1-R2 COMPLETE。M1-F01、M1-F02 沿用 R1 已整改待独立复审；M1-F03、M1-F04 已整改待独立复审。READY FOR M1-REVIEW YES。M1-REVIEW AUTHORIZED NO。M1 ACCEPTANCE FAIL，OpenSpec 3/15，任务 3.2 未勾选，G4 NOT STARTED，四项 Findings 等待独立复审关闭。Design、Main Specs、Delta Specs、Migration 均保持开工状态，无 Git commit、push、merge 或 TR-04 实施。完成后停止，等待独立复审授权。

### M1 ACCEPTANCE FAIL · M1-R3 历史模块身份兼容整改交接（2026-12-19）

- 人工接受首次 M1 独立复审结论，M1-F01、M1-F03、M1-F04 CLOSED，M1-F02 OPEN。本轮仅授权 F02 剩余 P2 历史模块身份兼容问题。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `ee87962d3740fe04c8edffcf2536b7f709998fb7`。开工 17 个候选路径（16 个现存、1 个删除），完整 SHA-256 `39f3d69910d2dc2a1ba13dd59285140973a0f9e40278c4cd579e83fd704fd178`，工程 SHA-256 `08ede163e2dc957073191327c9891b90e8a5901241204c6fa22918ec48c46066`，与授权逐项一致。OpenSpec spec-driven，3/15，任务 3.2 未勾选，G4 NOT STARTED。
- 根因：旧版重新规划合法生成同内容不同模块 UUID，V1 已确认 A、V2 当前生效 B。共享 `TrainingIdentity.Resolver.exact()` 扫描全部确认历史，先遇到已移除 A 即拒绝，阻断 B 显式引用、遗漏 Key 的确定性恢复以及 V1 草稿直接确认。依据正式 Design §11.2、§11.3、§11.4、§11.5，仅对 MODULE 收集合法生效历史匹配；若存在唯一合法匹配则恢复该身份，已移除匹配且无生效匹配仍拒绝，多个合法匹配仍由原唯一性校验拒绝。显式引用、合法延续范围、重复/未知/跨任务 Key、确定性冲突和裁决事务沿用原规则。POINT 遇到任何已移除历史内容匹配仍立即拒绝，原匹配顺序及裁决语义保持。未迁移、合并或回写 A/B 历史 UUID。
- 整改前 `target/m1-r3-probe-before.log` 重跑独立 Java 探针，无重复历史的显式 B/遗漏 Key 均成功，重复历史下两者均 INVALID_PLAN。新增 `duplicateConfirmedModuleHistoryPreservesActiveIdentity` 真实 PostgreSQL 参数化用例，复用真实创建和 V2 确认产生的历史题绑定，以测试夹具模拟旧版确认时生成的 B（真实数据库确认快照，生产校验未放宽）。首次执行被 Spotless 拦截，格式化后首轮数据库用例 5 项错误，原因是夹具直接修改当前位置触发历史题复合外键；改为真实 V2 确认和持久题绑定后，原生产代码上的 `target/m1-r3-reproduction-corrected.log` 5 项均未通过（1 断言失败、4 错误、0 跳过），两次 EDIT 为 INVALID_PLAN、两次真实生产 Worker 的 REPLAN 为 INVALID_PLAN，V1 直接确认前读侧被错误标记需重建。整改后 `target/m1-r3-probe-after.log` 四场景全部保留 B。
- 最终专项 `target/m1-r3-final-regression.log`，真实 PostgreSQL 17.6 共 16/16 通过，0 失败、0 错误、0 跳过。新用例 6 项（EDIT 显式/遗漏、REPLAN 显式/遗漏、V1 确定性恢复、两个合法历史匹配的歧义拒绝），比较确认后的 B、历史 A/B 完整模块行、原点及 Mastery 完整行、历史 WAITING_ANSWER Turn 和题绑定、正式考察计数（此夹具为 0）；EDIT 同时覆盖显式 A、未知及跨类别 Key 拒绝。既有 `moduleNewIdentityAndHistoricalReferenceProtection` 验证仅匹配已移除模块、未知及跨任务引用，`editingAndRejectingOneRevisionCannotBothCommitAndCrossModuleMovesKeepRows` 验证显式冲突、重复引用、点移动及 CAS；`historicalRemovedIdentityAndCompletedPointCannotBeRecreatedUsingFreshKeys`、`manualIdentityAdjudicationIsRevisionBoundAndCannotOverrideExactMatches`、`unresolvedUnconfirmedDraftIdentityRetainsOriginalContentAcrossRestart` 回归 TR-03 POINT 历史保护及裁决；`modulePointV2AdjudicationIsAtomicAndPreservesTrainingFacts` 验证混合裁决、真实确认回滚、Mastery、正式考察计数 1 与历史题；`legacyModuleDraftRequiresRebuildOrRestoresDeterministicIdentity`、`legacyRegeneratedModuleUsesProtectedBasisOrFreshPlan` 回归 V1 合法恢复、需重建和 B/C 基准；`firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume` 验证首题续步。使用本地 HTTP Chat Stub，无真实供应商调用。最终命令：

```powershell
mvn.cmd -DskipFrontend spotless:apply '-Dtest=TrainingPersistenceTests#duplicateConfirmedModuleHistoryPreservesActiveIdentity+moduleNewIdentityAndHistoricalReferenceProtection+editingAndRejectingOneRevisionCannotBothCommitAndCrossModuleMovesKeepRows+historicalRemovedIdentityAndCompletedPointCannotBeRecreatedUsingFreshKeys+manualIdentityAdjudicationIsRevisionBoundAndCannotOverrideExactMatches+modulePointV2AdjudicationIsAtomicAndPreservesTrainingFacts+legacyModuleDraftRequiresRebuildOrRestoresDeterministicIdentity+legacyRegeneratedModuleUsesProtectedBasisOrFreshPlan+unresolvedUnconfirmedDraftIdentityRetainsOriginalContentAcrossRestart+firstQuestionContinuationSurvivesReplanningEditingRejectingAndResume' test
mvn.cmd -DskipFrontend spotless:check
openspec.cmd validate add-knowledge-training --strict
```

- Spotless、Git 空白检查、OpenSpec Strict Validate 通过。除 `TrainingIdentity.java`、`TrainingPersistenceTests.java` 和本交接外，按原始字节 SHA-256 复核其余 14 个候选路径（含删除标记）与 R2 授权基线一致。工程候选 15 路径 SHA-256 `0b0b8d509506c78086728599353e882840180bc8767441955ba6522dd9a3822e`；写入本交接前完整 SHA-256 `18bdf811302f8e84c48ade33a76fec52ecad03f8d577c399aee00f0c1f0f7e36`。完整候选沿用按 Git 路径排序，拼接 UTF-8 路径、NUL、原始文件字节 SHA-256 二进制值，删除路径摘要为 ASCII `DELETED` 后接 NUL 的 SHA-256，最终对拼接求 SHA-256 的算法。tasks.md 自身参与完整指纹，交接写入后的最终完整汇总见最终报告。完整 17 路径如下。

  - `openspec/changes/add-knowledge-training/design.md`
  - `openspec/changes/add-knowledge-training/tasks.md`
  - `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/DashScopeReranker.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelCallCancellation.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/infrastructure/ai/ModelConfiguration.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/repository/TrainingPlanRepository.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAdmission.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingDraftContent.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingIdentity.java`（R1 新增，R3 局部整改）
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPlanService.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingPointIdentity.java`（R1 删除）
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingQuestionCheckpoint.java`
  - `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalControl.java`
  - `src/main/resources/mapper/training/TrainingModuleMapper.xml`
  - `src/test/java/com/lnjecit/knowledge/assistant/infrastructure/DatabaseIT.java`
  - `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java`（R3 专项回归）
  - `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingRetrievalTimeoutTests.java`（R2 新增）

- 已知限制及剩余工程验证：仅对本轮身份兼容和直接影响范围重新测试，R1/R2 已验收证据继续适用；全量 Maven verify、前端构建、真实模型及供应商性能未执行。最终工程验收仍需核对 R2 记录的 npm ci 文件占用问题、Docker/Testcontainers 和相关服务可用性；完整 M1 独立复审及人工裁决尚待授权。规范一致性依据现有 Design 及 Delta Specs，未修改 Design、Main Specs、Delta Specs、Migration，未实施 TR-04，未执行 Git commit、push、merge。
- 最终状态：M1-R3 COMPLETE。M1-F01 CLOSED，M1-F02 已整改待独立复审，M1-F03 CLOSED，M1-F04 CLOSED。READY FOR M1-REVIEW-2 YES。M1-REVIEW-2 AUTHORIZED NO。M1 ACCEPTANCE FAIL，OpenSpec 3/15，任务 3.2 未勾选，G4 NOT STARTED。完成后停止，等待人工裁决。

### M1 ACCEPTANCE PASS · M1-CLOSEOUT 正式阶段验收（2026-12-19）

- 人工授权及裁决：用户正式接受 M1-REVIEW-2 / VERIFY 最终验收结果，授权 M1-CLOSEOUT 的验收记录、任务 3.2 勾选和 Git 收尾。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，P6 实施前 main `1026b2539806d7b6373f8322052fa1aa9640bd73`，最终收尾父提交 `ee87962d3740fe04c8edffcf2536b7f709998fb7`。开工时本地与远端父提交一致，暂存区为空。17 个候选路径（16 个现存文件和 1 个删除标记）及完整 SHA-256 `5f15423443f064e69eaa2ad85395514d589963f6a691cf42d2e67182b88465d9` 与已验收基线一致，工程候选 15 路径 SHA-256 `0b0b8d509506c78086728599353e882840180bc8767441955ba6522dd9a3822e`。沿用 R3 原始字节及 `DELETED` 后接 NUL 的摘要规则。
- 首次 M1 FULL Review 及工程验收为 FAIL，确认以下四项阻塞 Finding。原验收 Surefire 921 项、12 跳过、0 失败、0 错误，前端 npm ci 因 esbuild.exe EPERM 中止；另行 Failsafe 66 项、2 失败、0 错误、0 跳过。后续整改与证据详见上述 M1-R1、R1-CONTINUE、R2、R3 交接，最终关闭裁决如下。

  | Finding | 原问题 | 整改及关闭依据 | 最终裁决 |
  | --- | --- | --- | --- |
  | M1-F01（P1） | 普通 FREE_TEXT 可替代未交付首题或未处理 ANSWERED 答卷的恢复资格 | R1 在受理事务中保护原首题与答卷续步，真实 PostgreSQL 原缺陷复现及最终 16/16 回归通过，首次独立复审关闭 | CLOSED |
  | M1-F02（P2） | 计划重编排丢失稳定模块身份，旧协议缺少模块人工裁决；首次复审剩余历史重复模块 UUID 误阻断合法生效身份 | R1-CONTINUE 按批准 Design §11 实现 MODULE/POINT 统一 V2 裁决及 V1 兼容；R3 保护当前唯一合法 MODULE 匹配并拒绝历史身份复活，独立复审 2 关闭 | CLOSED |
  | M1-F03（P2） | 受保护 Embedding、Rerank 未遵守原客户端超时及剩余许可期限 | R2 统一实际请求期限、外层检索剩余时间及资格复核耗时，16 项超时专项及适用回归 PASS，首次独立复审关闭 | CLOSED |
  | M1-F04（P2） | V19 Memory 与 V8 Conversation 升级测试仍断言最终版本 21，实际为 22，后续数据保护断言被中断 | R2 修正两处最终版本期望，保留历史目标、迁移及数据保护断言；两项真实 PostgreSQL Failsafe 通过，首次独立复审关闭 | CLOSED |

- M1-REVIEW-2：只读增量复审，继承 F01、F03、F04 的 CLOSED 裁决及此前 FULL Review 有效证据。再次实际运行原独立 Java 探针，四个场景均保留当前合法 B；复核 R3 六项真实 PostgreSQL 新用例及全部 16/16 定向 XML 结果。显式引用与省略 Key、直接编辑、AI Replanning、V1/V2 草稿及确认事务、仅匹配已移除历史身份、多合法匹配、未知/重复/跨任务 Key 与确定性冲突的保护符合批准设计；POINT 历史规则、CAS、幂等、Mastery、正式考察计数、历史 Turn 与当前题续步保持。F02 CLOSED，无新增 Findings，M1 FULL REVIEW PASS。
- 最终 M1-VERIFY：Windows Restart Manager 复核之前占用的 esbuild.exe 使用进程数为 0，Java 21.0.10、Maven 3.9.16、Docker 29.9.3 环境满足要求。执行用户授权的 `mvn.cmd -B -ntp verify`，无 clean、skipFrontend 或在线模型 Profile；`target/m1-verify-2.log` 于 2026-12-19 18:18:49（UTC+08:00）记录 BUILD SUCCESS，耗时 32 分 10 秒。默认生命周期完成 Spotless、编译及测试、前端 `npm ci --include=dev`（87 个依赖）及 Vite 生产构建（18.73 秒）、JAR、Spring Boot Repackage 和 Failsafe Verify。另使用 Maven 安装的 Node/NPM 执行 `npm run typecheck`，`target/m1-verify-2-typecheck.log` 退出码 0；JAR 内存在前端首页与 22 个 Web 文件。前端文件占用阻塞已解除。

  | 本次实际结果 | 测试总数 | 通过 | 失败 | 错误 | 跳过 | 新生成 XML |
  | --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
  | Surefire | 952 | 940 | 0 | 0 | 12 | 122 |
  | Failsafe | 66 | 66 | 0 | 0 | 0 | 16 |
  | 合计 | 1018 | 1006 | 0 | 0 | 12 | 138 |

- XML 统计以本次构建前记录的报告时间和文件清单核对，只计本次新生成报告（排除 Surefire 目录内五份旧 XML）。相比历史 987 项增加 31 项，TrainingPersistenceTests 从 79 增至 94 项且全部通过（含 R3 六项）；新增 TrainingRetrievalTimeoutTests 16 项全部通过。12 项条件式跳过沿用已接受的非阻塞裁决，实际原因与历史一致：ChunkingComparisonTests、ChunkingBaselineTests 未指定本地样本清单；LiveEvaluationRunnerTests、P3Ctx01Tests、P3Ctx02Tests、P3Query02ATests、P3Query02Tests、P3Ret01Tests、P3Ret02Tests、P3Ret03Tests、MemoryV2EmbeddingExperimentTests、StudySynthesisTests 未开启各自专项系统属性。真实模型授权保持关闭。
- 本轮工程验收覆盖真实 PostgreSQL 17.6、Redis 7.4.11、Elasticsearch、MinIO，空库及 V8、V19、V20、V21 历史升级至 V22 和 V22 失败回滚，以及 TR-01～TR-03 持久状态、预算、计划、身份裁决、首题续步、竞争、可恢复性与取消保护。DatabaseIT 22 项全部通过，含 F04 原失败的两项升级测试；RAG、Study、Memory V2、Conversation、Ingestion 及共享 Retrieval 链路回归通过，Research MCP 本地离线及 Web 服务回归分别 24/24、27/27 通过。上述统计属于同一次默认完整构建，专项历史证据不重复计数。工程验收 PASS；Spotless Check（`target/m1-verify-2-spotless.log`）、Git 空白检查、OpenSpec Strict Validate 均通过。
- M1 已验收 TR-01 持久表及迁移、TR-02 三层状态机与有限执行恢复、TR-03 计划、身份裁决、首次合法出题及相应保护。保留已批准的来源资格至实际 HTTP 发送的竞争窗口、计划级保守派生依赖及自然语言身份人工裁决。正式回答评估、动态训练与后续阶段由 TR-04 起按授权逐步交付，MODULE/POINT 裁决正式 API 与工作台由 TR-08 承接，真实模型质量、供应商性能与成本及 116 条完整样本评估、最终浏览器产品验收按 TR-09 和适用后续任务执行。
- 本轮核对最终候选原始字节与实际验收日志及 XML，沿用已通过的工程证据，收尾增量仅为 tasks.md 中任务 3.2 勾选及本阶段记录。提交范围与 R3 清单相同，共 17 个路径（15 个工程路径含 TrainingPointIdentity.java 删除、批准 Design 及 tasks.md），工程指纹保持上述值。Main Specs、Delta Specs、Migration、生产代码及测试源码均保持已验收候选；Git 空白检查、OpenSpec Strict Validate 为本轮收尾检查。用户授权提交信息 `fix(p6): 完成 M1 阻塞问题整改与阶段工程验收` 并推送指定功能分支。最终提交 SHA、父提交、远端指向及工作区状态以本轮 Git 核验结果为准。
- 最终人工裁决：M1-F01～F04 CLOSED，无新增 Findings；M1 FULL REVIEW PASS，M1 ENGINEERING VERIFICATION PASS，M1 ACCEPTANCE PASS。任务 3.2 完成并勾选，OpenSpec 4/15，后续任务未完成，G4 NOT STARTED。READY FOR TR-04 YES，TR-04 AUTHORIZED NO。M1 阶段收尾止于验收记录、提交和推送，等待人工 M2 / TR-04 实施授权。

## 4. M2 · TR-04 回答评估与动态训练

- [x] 4.1 依赖 TR-03。完成意图、评估、动态决策、提示讲解、追问及历史质疑入口，验证独立与辅助作答、答案复述、讲解后新题、UNKNOWN、跳过及导航恢复，覆盖正式考察计数及其与有效评估的区别，使用结构校验和允许动作测试。准备 Intent、Assessment、Decision Gold。承接 AC-05～07 和 E2E-04。

### TR-04A.2 · 正式设计同步与实施前门禁（2026-12-19，历史记录）

以下为 A.2 当时的裁决状态与批次规划，保留交接证据。最终生效批次和门禁以紧随的 A.3 记录及 Design §12 为准。

- 人工确认来源为本轮用户明确提供的 ChatGPT D1～D8 共 140 条裁决及授权。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `77a7c44ed38b5becdc5e1cbf7522237df4d6ce45`，main `1026b2539806d7b6373f8322052fa1aa9640bd73`。开工本地及远端实际 SHA 一致，工作区及暂存区干净，OpenSpec 4/15，G1～G3 APPROVED、G4 NOT STARTED。M1 最终验收及 F01～F04 CLOSED 保持，沿用既有 1018 项历史工程验收证据。
- 本轮只同步 Design §12 及本实施规划。§12.1～12.9 收敛普通评估原子性、Intent、Assessing v1、动态裁决、辅助资格、原链及新链恢复、LOCAL 最小安全路径和实际 Action/Step 映射；§12.10 记录 16 项工程契约及 K1～K8 待确认；§12.11 按 D1 8、D2 12、D3 16、D4 18、D5 22、D6 24、D7 20、D8 20 共 140 条逐项追踪验收能力与 AC/REL/INV/E2E；§12.12 明确 70 条 Gold 及各批最小充分验证。候选值与未实现能力均明确标记。保留任务 4.1 原 Checklist 及 M1 历史正文。
- 依次实施下列普通批次，全部属于 4.1，不新增 OpenSpec 任务计数；每批实际范围、验证及授权需单独记录。

  | 批次 | 范围及依赖 | 交付门禁 |
  | --- | --- | --- |
  | B.1 | 依已裁决 A.2；Intent、显式路由、原答、考察和辅助资格 | D2、D7、D8 对应单测及真实 PG 受理、兼容、并发、取消验证 |
  | B.2 | 依 B.1；Assessing、有效性、Revision、普通 Mastery 和实际续步 Checkpoint | D1/D3 矩阵及真实 PG 事务、有效/无效计数、HTTP Stub 和失败恢复验证 |
  | B.3 | 依 B.1/B.2；allowedActions、重点点、难度、追问、讲解、动态出题、导航、重答、历史质疑受理 | D4/D7 动作矩阵、硬上限与关系、位置/质疑回执、辅助事实及 E2E-04/07 Stub |
  | B.4 | 依 B.1～B.3；LOCAL 最小评估与后续生成、实际 Evidence、派生依赖、撤权、最小上下文 | D6 真实来源、引用、预算、检索与撤权竞态、降级及共享影响回归 |
  | B.5 | 依 B.1～B.4；续步业务状态、原链耗尽与显式恢复、70 Gold、生产支持矩阵 | D5/D8 真实并发、取消、重启、重复/迟到及额度耗尽，样本及评分口径、确定性验证和执行能力；全部合法后继及来源守卫闭合 |
  | C | 依 B.1～B.5；阶段差异审查、适用 Finding 整改、工程回归与人工验收 | 全部必需工程证据及 Gold 准备完成、规范一致、Strict Validate 后获授权勾选 4.1；记录阶段验收及架构交付，G4 与 Change Archive 另行授权 |

- B.1～B.4 新增链路限于合格内部/测试装配，生产受理和领取须满足 §12.9 全部支持条件；B.5 闭合后才可授权开放，不创建没有合法后继的活跃执行。Intent 20、Assessment 30、Decision 20；硬约束 100%，语义门槛 18/20、26/30、17/20，真实语义与 116 样本最终冻结由 TR-09 完成。TR-05 承接完整掌握/纠正，M2 FULL Review 留 5.2，TR-06/07/08 各自承接完整上下文、报告及产品化。
- 未决门禁见 Design §12.10 K1～K8：Token 总请求口径、Task 独立期限、重点点持久/历史兼容、意图目标参数、自动推进及最后一点完成、LOCAL 无法继续的答卷、无效评估成果版本、旧答题资格。确认条款已记录，但未决关键工程契约不能自行裁决。若需改变 Proposal/Delta，先报告并取得人工授权。本轮生产代码、测试、Migration、Proposal、Delta Specs、Main Specs 与既有 Evaluation 样本均不变；未调用真实模型、执行 Maven 或 Git 写操作。
- A.2 实际检查 `openspec validate add-knowledge-training --strict`、Artifact 完整性、140 个唯一连续条款 ID、原 Design 和 M1 历史保留、Git diff --check、变更范围及凭据格式均通过，任务进度 4/15。工作区仅 Design、Tasks 两处授权修改，暂存区与未跟踪文件均为空。未执行自动化工程测试、Docker、真实模型及语义质量评估。本轮 `D1～D8 DESIGN SYNC: COMPLETE`（确认条款已记录，待决项仍开放），`ENGINEERING CONTRACT CHECK: FAIL`，`OPENSPEC STRICT VALIDATION: PASS`，`READY FOR TR-04 APPLY: NO`，`IMPLEMENTATION AUTHORIZED: NO`，`READY FOR TR-05: NO`。等待人工设计裁决及单独实施授权。

### TR-04A.3 · K1～K8 工程契约整改（2026-12-19，历史记录）

以下为 A.3 当时的核查与批次规划，保留历史证据；最终生效门禁及 B.1～B.5/C 实施范围以 A.4 及 Design §12 为准。

- 本轮人工授权依据为用户明确提供的 113 项 K 系列补充裁决，修正 D1～D8 140 项中受影响部分。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `77a7c44ed38b5becdc5e1cbf7522237df4d6ce45`，main `1026b2539806d7b6373f8322052fa1aa9640bd73`。开工 diff 仅 Design/Tasks 原 A.2 413 行增量，暂存/未跟踪为空，原 Design SHA-256 `00e59cf989b78db73f8a1c4c9e589a91cc0d413c93c4b66474ade5cd782356b7`、Tasks SHA-256 `25405d7a2b199f3ca0697abab8b3a12c7b0e44a857246386e6b1bb241c9bdf77`，4/15，M1 ACCEPTANCE PASS，G1～G3 APPROVED，G4 NOT STARTED。A.2 交接保留为历史；现行 Design §12 内修正旧正文、矩阵及协议，不并行执行被替代规则。
- Design §12.2～12.10 明确 K1 总请求预算、K2 无 Task 独立期限、K3 兼容重点点布尔列、K4 可信目标、K5 正向证据/完成候选、K6 评估处置/放弃、K7 成果版本、K8 历史资格；§12.11 逐条保留 140 D 与 113 K（累计 253 项），含 55 条人工指定 K3～K8 测试场景和 K1/K2 断言。K1/K2/K3/K4/K7/K8 工程契约 CLOSED（仍待实现和验证），K5 最小阻塞性掌握守卫待人工确认，K6 待正式 Delta 修订授权。K6 不是跳点或无效评价；合法放弃后仍 ANSWERED/ABANDONED，保留原答/计量、版本原子变化及互斥。拟最小补充 training-execution Delta 的「恢复、取消和代次」Requirement 与新 Scenario，详细文本见 Design §12.10；Proposal、Delta、Main Specs 本轮不改。K2/K5 已确认的时间与完成候选不改变正式生命周期/报告时序。K5 仍不能宣称自动推进充分条件闭合。K7 将正式受理、有效/无效修订、处置与报告相关事实的版本变化纳入原子事务，并覆盖 M1 受理、直接 ANSWERED 守卫及换版回归，不批量改历史。
- 最终实施规划仍属于任务 4.1，不新增正式 Checklist。以下取代 A.2 批次表，各批需单独授权。

  | 批次 | 范围及依赖 | 交付门禁 |
  | --- | --- | --- |
  | B.1 | 依 A.3 剩余门禁关闭；Intent、可信候选及目标协议、正式答案受理、辅助事实、资格快照、历史解析及受理成果版本 | D2/D7/K4/K7/K8 的真实 PG 原子受理、目标/版本竞争、跨版历史、取消、幂等及结构校验 |
  | B.2 | 依 B.1；Assessing、有效性、历史未知守卫、修订、普通 Mastery、独立正向证据及成果版本 | D1/D3/K5/K7/K8 15 正常组合与历史额外守卫、有效/无效修订、真实 PG 原子及失败保护、HTTP Stub |
  | B.3 | 依 B.1/B.2 及 K5 正式守卫裁决；重点点兼容 Migration、自动推进、动态决策、难度、追问/新题、讲解、导航、重答、质疑、完成候选 | K3/K4/K5/K7、D4/D7，新库/升级、身份与版本、正向证据、动作矩阵、真实位置/回执、E2E-04/07 Stub |
  | B.4 | 依 B.1～B.3；LOCAL、实际 Evidence、依赖、撤权、显式降级及阻断识别 | D6/K6 真实来源、实际注入、引用、撤权/检索异常/不足、三层预算和共享检索回归 |
  | B.5 | 依 B.1～B.4 及 K6 Delta 修订授权；原链耗尽恢复、续步生命周期、显式放弃、互斥、重启、取消、预算、70 Gold、生产支持矩阵 | D5/D8/K2/K6/K7，原链/新链/放弃/提交竞争、跨天、完整 ANSWERED 守卫回归、唯一结果及处置、样本评分/执行准备，所有后继、来源和合法恢复出口闭合 |
  | C | 依 B.1～B.5；完整阶段审查、回归、Finding 整改及人工验收 | 必需测试证据与规范一致、Strict Validate、阶段验收归档，经授权勾选 4.1；M2 FULL Review 留 5.2，Change 同步及归档须 G4 |

- B.1～B.4 仅合格内部/测试装配；B.5 完整闭合后才具备生产开放资格。70 Gold（20/30/20）及 116 完整数据集不变，K1～K8 工程验收纳入既有测试矩阵及 Gold 覆盖规划，真实语义验收留 TR-09。TR-05 完整掌握/纠正、TR-06 完整上下文、TR-07 完成流程与含四类评估处置统计的报告、TR-08 正式交互各按原任务推进。
- 本轮仅 Design 与 Tasks 变化，生产代码、测试、Migration、Evaluation、Proposal、Delta、Main Specs 均未修改。未调用真实模型、执行 Maven、Docker 或 Git 写操作。D1～D8 DESIGN SYNC COMPLETE、K1～K8 DESIGN SYNC COMPLETE、K1～K8 CONTRACT CLOSURE BLOCKED、ENGINEERING CONTRACT CHECK FAIL、FORMAL SPEC CONSISTENCY FAIL（K6 待补正式 Requirement/Scenario）、FORMAL SPEC AMENDMENT REQUIRED YES、READY FOR TR-04 APPLY NO、IMPLEMENTATION AUTHORIZED NO、READY FOR TR-05 NO。等待 K5 裁决与 K6 Delta 修订独立授权；正式任务 4.1 保持未勾选。
- 本轮实际核验：OpenSpec Strict Validate PASS、Artifact 路径及状态完整、140/113 条连续唯一编号及 55 条指定验收 ID 核对通过，M1 历史验收记录保持原始正文，Checklist 4/15。Git diff --check 通过，仅授权两文件有未暂存差异，无未跟踪及暂存文件，凭据格式检查无命中；实际远端分支与本地 SHA 仍同开工基线。上述只读/文档校验不代表工程场景或语义质量通过。

### TR-04A.4 · 最终契约闭合与正式规范修订（2026-12-19）

- 人工确认及授权来源为本轮用户明确确认的 K5.19～K5.33（15 条）、K6.27～K6.33（7 条）及 training-execution Delta 唯一指定修订文本。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `77a7c44ed38b5becdc5e1cbf7522237df4d6ce45`，main `1026b2539806d7b6373f8322052fa1aa9640bd73`，本地及远端实际 SHA 一致。开工工作区仅 Design/Tasks 两文件，累计新增 795 行、删除 9 行，与 A.3 记录一致，暂存及未跟踪为空。M1 ACCEPTANCE PASS、4/15、G1～G3 APPROVED、G4 NOT STARTED。
- K5 CLOSED：Design §12.2、§12.4、§12.7、§12.10 及矩阵补齐有效评价阻塞候选、真实修订内身份、后续针对性新题冻结目标、有效独立 CORRECT 验证、不可变产生/解除事实与自动推进守卫。在既有 Turn.question/assessment JSONB 及稳定 point_key、Turn/Revision 关系上兼容扩展。M1 Questioning 严格 v1 六字段解析及旧题投影保留，新动态协议严格版本化。B.2 定义产生/验证协议与原子提交，B.3 实际新题目标绑定与自动推进；B.4 来源保护；B.5 统一开放门禁。K5-T11～T20 十项新增场景已追踪，完整弱点及纠正仍由 TR-05 完成。
- K6 CLOSED：仅修改 training-execution/spec.md「恢复、取消和代次」Requirement，保留原 Requirement 及所有 Scenario，按批准文本追加放弃评估 SHALL 约束与新 Scenario。尚未提交内容评价才允许合法显式放弃；已提交内容评价仅恢复未交付续步。可信成功回执表达 ABANDONED，原答/正式考察/既有合法成果不变，业务/成果版本原子更新，事务回滚维持 PENDING，并与原链重试、显式恢复、评估提交、取消及迟到写回互斥。K6-T01～18 已关联正式规范；B.5 必须复核所有 ANSWERED 守卫及 M1 F01、换版、重试、取消和评估 Checkpoint 定向回归。Proposal、其他 Delta 与 Main Specs 保持原样。
- D1～D8 原 140 条和 K1～K8 最终 135 条（K1 6、K2 9、K3 12、K4 14、K5 33、K6 33、K7 15、K8 13），累计 275 项设计追踪，65 条指定补充验收场景。Design §12 最终规则取代已修正的旧约束。K1/K2/K3/K4/K7/K8 既有关闭裁决保持，K5/K6 无剩余工程契约或正式需求阻塞。
- 最终批次如下，均为任务 4.1 的内部计划，依次单独授权与验收；本表取代 A.2/A.3 批次计划。

  | 批次 | 范围及依赖 | 交付门禁 |
  | --- | --- | --- |
  | B.1 | 依 A.4 最终设计验收与实施授权；Intent、可信目标、正式答卷、辅助事实、历史资格及受理成果版本 | D2/D7/K4/K7/K8 解析、真实 PG 原子受理、并发/取消/版本、旧题及旧快照 |
  | B.2 | 依 B.1；Assessing、有效性、修订、普通 Mastery、独立正向证据、阻塞候选及产生/验证事实协议和原子提交 | D1/D3/K5/K7/K8 内容/资格矩阵，K5-T11～14/T17/T20 真实 PG/HTTP Stub、回滚及迟到；用合格冻结目标题夹具验证协议，B.3 未完成不得绕过阻塞或开放生产链路 |
  | B.3 | 依 B.1/B.2；重点点兼容 Migration、Questioning 针对性新题及目标冻结、阻塞解除及自动推进、动态决策、讲解、导航、重答、质疑、完成候选 | K3/K4/K5/K7/D4/D7，K5-T01～20 适用回归、目标/来源身份与合法解除、严格旧/新协议、真实位置回执、E2E-04/07 Stub |
  | B.4 | 依 B.1～B.3；LOCAL 实际 Evidence、来源依赖、显式降级、运行阻断事实，新增阻塞内容及验证目标保护 | D6/K5/K6 权限和实际注入、来源撤权竞态、禁止泄露、降级条件及共享检索影响回归 |
  | B.5 | 依 B.1～B.4 及已修订 K6 Delta；续步生命周期、跨链恢复、显式放弃、互斥、重启、取消、预算、70 Gold 及最终支持矩阵 | D5/D8/K2/K6/K7，原链/新链/放弃/提交竞争、已提交评价不得放弃、跨天、回滚、幂等、F01/旧 ANSWERED 守卫、唯一结果及处置、样本准备；全部处理器/后继/来源保护/恢复出口闭合后才具备生产开放资格 |
  | C | 依 B.1～B.5；独立阶段审查、工程回归、Finding 整改、正式任务验收及阶段归档 | 必需验证实际证据、Strict Validate、Spec 一致、人工验收及授权后勾选 4.1；M2 FULL Review 留 5.2，Change Archive 及 Main Spec 同步留 G4 |

- B.1～B.4 仅内部/测试合格装配。70 Gold（20/30/20）、116 样本及真实模型语义标准保持；65 场景纳入工程测试，未执行、未增加 Evaluation 样本。TR-05 承接完整薄弱点及历史纠正，TR-06 完整上下文工程，TR-07 处置统计/完成候选重验及报告，TR-08 产品入口，TR-09 真实语义质量与完整冻结。
- 本轮仅 Design、Tasks、training-execution Delta 三文件修改。生产代码、测试、Migration、Evaluation、Proposal、其他 Delta、Main Specs 不变；未执行 Maven、Docker、真实模型及 Git 写操作。设计与规范整改已完成，推荐 READY FOR TR-04 APPLY YES，IMPLEMENTATION AUTHORIZED NO，READY FOR TR-05 NO。4.1 仍未勾选，等待 ChatGPT 最终设计验收与单独 B.1 实施授权。
- 实际文档核验：OpenSpec Strict Validate PASS，全部正式 Artifact 存在且规划状态完整，D140/K135 连续唯一条款及 65 个指定验收编号核对通过；training-execution 保留 6 个原 Requirement、8 个原 Scenario，仅增加批准的 SHALL 约束及第 9 个 Scenario。M1 历史验收正文完整，Git diff --check 通过，工作区变更仅授权三文件，无暂存及未跟踪文件、凭据格式检查无命中，4/15。FORMAL SPEC CONSISTENCY PASS、FORMAL SPEC AMENDMENT COMPLETE、ENGINEERING CONTRACT CHECK PASS。以上不代表已执行工程测试或模型质量验收。

### TR-04B.1 实施交接（2026-12-20）

- 本轮人工授权仅覆盖 4.1 内部批次 B.1。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `4e27cfdca4e30bc6372d32c84fc7abc91e3888b0`，main `1026b2539806d7b6373f8322052fa1aa9640bd73`。开工工作区干净，本地与远端一致，G1～G3 APPROVED，G4 NOT STARTED。
- 实现 Intent v1 严格候选、可信目标选择及提交复核、内部 Intent 节点与有限修复、显式/FREE_TEXT 原答受理，复用 `advanceOutcome` 原子递增双版本。辅助事件沿既有 Execution 事件和统一序号，答题快照 v2 冻结原请求身份、资格及依据，保守解析旧协议。内部装配复用 M1 事务和资格守卫，生产新 ANSWER/FREE_TEXT 受理保持关闭，Intent 节点未注册进生产 Worker。
- 工程候选（排除 OpenSpec 交接）共 15 路径，按既有路径排序和原始字节汇总规则 SHA-256 `5d0f5b8a1b57a20aab48e7eb9faf69b477bf0ad977596b3dbb15ba53b8ea937d`。
- 实际验证：`mvn.cmd -DskipFrontend $selection test` 完成 `target/tr04b1-regression-selection.txt` 定向选择，112 项通过，0 失败、0 错误、0 跳过；最终增量 `target/tr04b1-final-selection.txt` 同句命令复测 28 项（Intent 单元 18，真实 PG 10）全部通过，0 失败、0 错误、0 跳过。包含 HTTP Stub、T1/T2、有限修复、目标并发守卫、正式计量、回滚、取消及旧资格兼容，涉及 M1 保护的实测回归。日志 `target/tr04b1-regression.log`、`target/tr04b1-final-candidate.log`。Spotless、Git 空白检查及 OpenSpec Strict Validate 通过。
- 没有执行真实供应商调用、全量 verify、前端构建、独立 Code Review。真实模型语义质量留 TR-09，Gold 准备留 B.5；B.2～B.5 各实施范围继续等待授权。无新增 Migration 或应用配置变更，冻结 Design/Proposal/Delta/Main Specs 保持不变。
- TR-04B.1 IMPLEMENTATION COMPLETE，READY FOR B.1 REVIEW YES，READY FOR B.2 NO，READY FOR TR-05 NO，4.1 未勾选，OpenSpec 4/15。保留工作区候选，无 Git commit/push/merge，等待 ChatGPT 阶段审查及人工确认。

### TR-04B.1-R1 阻塞整改交接（2026-12-20）

- 人工授权限 B1-F01、B1-F02 两项 P2 及 V01～V04 必要验证。HEAD `4e27cfdca4e30bc6372d32c84fc7abc91e3888b0`，分支 `feature/p6-knowledge-training`，main `1026b2539806d7b6373f8322052fa1aa9640bd73`；原 16 文件完整 SHA-256 `a4f16ca08df03c36257104fcb4d26c6dd0acb6040c67c49166a4eaa4cb05993f`、工程 SHA-256 `5d0f5b8a1b57a20aab48e7eb9faf69b477bf0ad977596b3dbb15ba53b8ea937d` 实际一致。
- F01：辅助事件及交互序号随合法 `commitStep` CAS 同事务提交，由 SQL 写交付代次，通用事件追加拒绝 ASSISTANCE；读取校验真实题目、协议、序号和代次，不依赖整个 Execution 终态 SUCCESS。V01 真实 PG 验证后继失败/取消、伪造未交付、回滚、迟到、后续辅助和来源撤权。
- F02：冻结 HEAD 的 `TrainingAdmission.accept` 和 `TrainingFreeTextAnswer.recognizedAnswer` 保存原请求，生产 Node 仅 Planning/Questioning，真实事件写入仅计划/首题相关调用。M1 无可证明的正式历史辅助交付能力。新快照优先严格校验，真实 M1 请求身份核验后返回 LEGACY_UNKNOWN，旧 mode/夹具事件不触发还原，LEGACY_RECONSTRUCTED 保留协议语义，无虚构旧能力。V02 真实 PG 验证 M1 原受理协议、原历史保持及非法新快照拒绝。
- V03 真实 PG 验证账号/Task/point_key 范围、排除当前题、最多五条、实际 Turn/Revision、多修订歧义和 LOCAL 历史来源撤权后的过滤/提交复核。V04 本地实际 HTTP Stub 验证 503 后一次重试、连续失败停止、Task/Execution 账本一致及完整请求超限零 HTTP/零正式答题。Planning/Questioning 定向回归通过。
- 实际 `mvn.cmd -DskipFrontend $sel test` 初轮 30 项通过，最终候选 36 项通过（18 单元、18 真实 PG），两轮均 0 失败、0 错误、0 跳过。最终选择 `target/tr04b1-r1-final-selection.txt`，日志 `target/tr04b1-r1-final.log`；初轮选择和日志 `target/tr04b1-r1-selection.txt`、`target/tr04b1-r1.log`。原 112/28 项结果沿用未受影响部分；本轮未执行全量 verify、前端构建或真实模型。
- 最终工程候选 19 路径 SHA-256 `f71ec98a8cb7e3861f698c1a101adb99c58bbaaef9ab789e25e4d4ecd87a468a`（排除本交接记录，沿用原路径排序和原始字节汇总算法）。Spotless、Git diff --check、凭据格式检查及 Strict Validate 通过。冻结 Design/Proposal/Delta/Main Specs、Migration、Evaluation 和生产 Worker 支持范围不变。4.1 未勾选，OpenSpec 4/15，G4 NOT STARTED。
- B1-F01/F02 REMEDIATION COMPLETE，V01～V04 PASS，REQUIRED VERIFICATION PASS，TARGETED REGRESSION PASS，READY FOR B.1 RE-REVIEW YES，READY FOR B.1 ACCEPTANCE/B.2/TR-05 NO。整改候选待原独立 STANDARD 复审，Finding 未正式关闭。保留工作区，无 Git commit/push/merge。

### TR-04B.1-CLOSEOUT 正式阶段验收（2026-12-20）

- 人工裁决来源为本轮用户明确告知的 ChatGPT 最终阶段验收及 TR-04B.1-R2 独立定向复审结论。授权仅覆盖 B.1 验收记录、提交与推送。分支 `feature/p6-knowledge-training`，父提交 `4e27cfdca4e30bc6372d32c84fc7abc91e3888b0`，main `1026b2539806d7b6373f8322052fa1aa9640bd73`；验收记录更新前完整 20 文件候选 SHA-256 `056e5af290553424cf310c44ead96a9b3a507d221583664e59f20e85499d5e5b`，已验收 19 工程文件 SHA-256 `f71ec98a8cb7e3861f698c1a101adb99c58bbaaef9ab789e25e4d4ecd87a468a`，按原算法核对一致。
- B.1 实际交付 Intent v1 严格候选、可信目标绑定及提交复核、内部模型节点与有限修复、显式 ANSWER 与 FREE_TEXT 两阶段正式受理、辅助事实及版本化资格快照、历史资格解析，以及正式考察与 state_version/outcome_version 的原子提交。继续复用 M1 事务、预算、来源及执行守卫。
- B1-F01 根因为将整个 Execution 终态 SUCCESS 当作辅助交付资格前提；R1 改为在合法 Checkpoint CAS 同事务写入带交付代次及交互序号的辅助事件，后继失败、取消及撤权保留已交付事实。B1-F02 根因为旧 mode 与夹具事件缺少历史正式能力证明仍可能被还原；R1 核实冻结 M1 原请求协议和实际能力，严格读取新快照、核验真实旧请求身份并保守返回 LEGACY_UNKNOWN。两项 Finding 经 R2 独立定向复审及人工裁决正式 CLOSED，BLOCKING FINDINGS 0。
- V01～V04 PASS，分别覆盖已交付辅助事实保留、历史资格可信解析、真实 PG 历史目标身份及来源保护、实际 HTTP Stub 有限重试及完整请求预算。沿用原 112 项定向回归、28 项增量复测和最终整改候选 36 项验证（18 单元、18 真实 PG），各轮均 0 失败、0 错误、0 跳过，各轮存在重叠，不累计为独立测试总数。实际日志见前述实施及 R1 交接。本轮仅核对已有证据并执行文档/Git/OpenSpec 检查，无 Maven、前端构建或真实模型调用。
- 独立 STANDARD Code Review 及 R2 定向复审 PASS，REQUIRED VERIFICATION PASS，M1 COMPATIBILITY PASS，PRODUCTION EXPOSURE GUARD PASS。LEGACY_UNKNOWN 为解析状态，不具有正常答题资格；LEGACY_RECONSTRUCTED 保留协议语义，当前无可可靠证明的真实历史业务场景。B.2 必须正确处理未知资格及无效评价，按冻结设计完成正式评价与 Mastery；B.3 承接实际辅助交付及动态交互，B.5 前不开放新增生产链路。B.2 实施需要单独人工授权。
- TR-04B.1 IMPLEMENTATION COMPLETE，TR-04B.1 CODE REVIEW PASS，TR-04B.1 ACCEPTANCE PASS，READY FOR TR-04B.2 YES，TR-04B.2 IMPLEMENTATION AUTHORIZED NO，READY FOR TR-05 NO。4.1 未勾选，OpenSpec 4/15，G4 NOT STARTED。保留冻结 Design、Proposal、Delta/Main Specs、Migration、Evaluation 和已验收工程候选；本轮按人工授权提交并推送指定功能分支，实际 Git SHA 与远端状态以收尾核验为准。

### TR-04B.2 IMPLEMENTATION（2026-12-20）

- Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `0f66d137d39774c243d0f6ff5d24dbaa238988c6`。G1～G3 APPROVED，G4 NOT STARTED，4/15；本轮授权仅覆盖 B.2 R1 V03～V06 缺失真实 PostgreSQL 验证及收尾。开工保留 11 个工程文件的未提交 B.2 和 R1 成果。
- B.2 已实现内部 Assessing v1 严格候选、一次有限结构修复、有效性/资格、稳定点 Mastery 裁决、独立正向证据、阻塞产生及可信验证事实、assessmentDecisionPending 与原子 assessed Checkpoint；沿用原答、交互序号、代次、来源和成果版本保护。由测试装配运行，后继动态决策及合法恢复出口留后续授权批次。
- 既有 B.2 验证日志 `target/b2-pg-final.log` 为 40 项通过（25 单元、15 真实 PG）；后续 R1 日志 `target/b2-r1-targeted.log` 为 20 项通过（11 单元、9 真实 PG），`target/b2-r1-v03-v02.log` 为 13 项单元通过，`target/b2-r1-final-compile.log` 编译通过。各轮存在重叠；本轮按用户明确告知的 F01/F02 整改完成、V01/V02 PASS 沿用证据。独立 Finding 正式关闭等待 R2。

### TR-04B.2-R1 整改及 FINALIZE（2026-12-20）

- V03 PASS：真实 PostgreSQL 读取跨点、无效修订、实际替代修订、既有合法解除的目标均被拒绝，零新解除事实；两个不同合法目标正常读取并保留具体验证身份。
- V04 PASS：参数化真实 PG 覆盖已有 GOOD 的辅助正确且建议 PROFICIENT、LEGACY_UNKNOWN、INSUFFICIENT、独立 UNKNOWN 有效负向 WEAK。核对资格/有效性、proposed/applied、实际等级、计数、最新有效修订及依据、独立正向证据、阻塞事实、正式考察和双版本。
- V05 PASS：直接调用新增 assessed() 构造真实候选写回，执行 Checkpoint 后段 PostgreSQL trigger 强制失败，原答/快照、Mastery、计数、修订及验证事实整体回滚；取消、旧运行代次、旧执行拒绝迟到写回。合法不同目标在同一新修订及 Mastery 事务提交真实验证事实。
- V06 PASS：真实 PG 发布片段及 HTTP Stub，解析实际模型请求，验证 E1 注入、E2 仅存在于计划依赖、本次引用仅限 E1；修订保存真实计划与题目依赖并绑定派生阻塞事实；撤权发生在模型调用期间，提交复核拒绝成果，保留原答、ANSWERED 待评估状态和既有成果；拒绝隐式 GENERAL 及系统 INSUFFICIENT_EVIDENCE 到用户 INSUFFICIENT 的错误映射。
- 本轮测试实际发现 LOCAL E2 非注入引用和 INSUFFICIENT_EVIDENCE 可非法提交。最小生产整改仅在 TrainingAssessingNode 添加 grounding 与实际注入集合校验，系统资料不足直接阻断，禁止隐式 GENERAL。两次中间验证分别为 17 项中 2 失败、1 夹具外键错误及 18 项中 1 夹具外键错误，保留 `target/b2-r1-v03-v06.log`、`target/b2-r1-v03-v06-final.log`；修正夹具位置关系后最终全部通过。
- 最终命令 `mvn.cmd -DskipFrontend $selection test`，选择保存在 `target/b2-r1-final-selection.txt`，日志 `target/b2-r1-final-regression.log`，真实 PostgreSQL 22 项，18 个新增参数场景及 4 项定向回归（生产无节点、Checkpoint CAS 回滚、历史修订、正式考察额度），0 失败、0 错误、0 跳过。未重复执行此前 V01/V02/F01/F02。Spotless Check 和 test-compile（`target/b2-r1-final-check.log`）、Git diff --check、凭据格式筛查、OpenSpec Strict Validation 通过。生产 Assessing 未注册，生产受理守卫保持，生产无节点回归通过。
- 本轮没有执行全量 Maven verify、前端构建、真实供应商请求或独立复审；没有修改冻结 Design/Proposal/Delta/Main Specs、Migration、依赖、Evaluation 样本，无 B.3～B.5/TR-05 实施或生产开放，无 Git commit/push/merge 或远端连接。真实模型语义质量及完整来源保护、后继处理仍按原批次授权。
- 工程候选 11 路径，1676 行新增、1 行删除；工程 SHA-256 `01f70914b72fc01d4edcb4454c00ad71c3471e6c1ffecebe17de539aeb90c859`。完整候选增加本 tasks.md 交接记录，共 12 路径。逐文件原始字节 SHA-256、差异统计与完整候选指纹记录在 `target/b2-r1-candidate-manifest.txt`，完整差异 `target/b2-r1-full-candidate.diff`。完整指纹在本文件最后写入后计算，避免将本文件自身哈希写入自身。算法为 Git UTF-8 路径原始字节升序、区分大小写，逐项拼接路径、NUL 和文件原始字节 SHA-256 二进制摘要后再次计算 SHA-256。

| 工程候选路径 | SHA-256 |
| --- | --- |
| `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessingNode.java` | `033024006b6ee0dd3355fb0f401d790d7098ea69c8260bb2673ab247613d2d08` |
| `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCandidate.java` | `b4c320b98b31312e9be0844634d53fd25020df62578f97d2d55d874433a33f32` |
| `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCheckpoint.java` | `bf27c71c2759c227a8d74958355c6cddc8920533f1306bccf83551d6e0ff9534` |
| `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentOutcome.java` | `d23b73a010fe1fb8dac1016fbd301ad6e8946c2e77648e48df2d672a12165f03` |
| `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingModelGateway.java` | `e1a80f691ae37bf6dd0b844f32ef46950c19844e62aa00564b486b5ed53aaa65` |
| `src/main/java/com/lnjecit/knowledge/assistant/training/service/TrainingVerificationTargets.java` | `74cbfb9ba4b3bf7e44a26a9deb18c7d96a1b713165ca454a914aedb86ef5b736` |
| `src/main/resources/prompts/training-assessing-repair-v1.txt` | `5f715f38e2ef36f11647613affa5351975b8e07c90fedb1eac17d7da12d705c9` |
| `src/main/resources/prompts/training-assessing-v1.txt` | `7dd9d69243f6bae96bdbfbbdfd232c6f2f6ea81f642ba53301e63e10587e6b3d` |
| `src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java` | `d33538388e0282f452b033caabb8cd8fc578bb5018dafca8bf14132860f908f0` |
| `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingAssessmentCandidateTests.java` | `721d147122ff8a66773ec07d25c0ecaedbcad57914ab66421bc21ce40ffc167e` |
| `src/test/java/com/lnjecit/knowledge/assistant/training/service/TrainingInternalAssembly.java` | `d509b4b597cc6db76e32bc4b68718031dc7c1b279d0acdbc4df59e271a804f9e` |

- B.2 IMPLEMENTATION COMPLETE；F01/F02 REMEDIATION COMPLETE（沿用人工提供状态），V01～V06 PASS，REQUIRED VERIFICATION PASS，TARGETED REGRESSION PASS，PRODUCTION EXPOSURE GUARD PASS，OPENSPEC STRICT VALIDATION PASS，READY FOR B.2 RE-REVIEW YES。正式进度 4/15，4.1 未勾选，B.2 ACCEPTANCE/B.3/TR-05 仍待人工授权；等待 R2 独立复审，保留候选工作区。

### TR-04B.2-CLOSEOUT 正式阶段验收（2026-12-20）

- 人工裁决来源为本轮用户明确告知的 ChatGPT 最终阶段验收及 TR-04B.2-R2 独立定向复审结论。授权仅覆盖 B.2 最终验收记录、提交与推送。分支 `feature/p6-knowledge-training`，父提交 `0f66d137d39774c243d0f6ff5d24dbaa238988c6`，main `1026b2539806d7b6373f8322052fa1aa9640bd73`。开工远端功能分支和 main 实时引用与预期一致。按既定原始字节算法核验已验收 11 工程文件（+1676/-1）SHA-256 `01f70914b72fc01d4edcb4454c00ad71c3471e6c1ffecebe17de539aeb90c859`，验收记录更新前完整 12 文件（+1709/-1）SHA-256 `cb36e3777488ba4a721d478e8039bc2f4106aa41e9e21e411d1c0205792e248a`，均一致。收尾增量仅为本段验收记录，提交范围沿用 R2 的 12 路径。
- R2 独立定向复审 PASS，B2-F01、B2-F02 经人工裁决正式 CLOSED，V01～V06 PASS，BLOCKING FINDINGS 0。R1 新发现的 LOCAL 非实际注入引用及系统证据不足错误提交两项缺陷已整改并经 R2 复审通过，LOCAL CITATION GUARD PASS，SYSTEM EVIDENCE FAILURE CONTRACT PASS。
- B.2 实际交付内部 Assessing v1 严格候选及有限结构修复、真实答题资格与有效性裁决、稳定点普通 Mastery 更新、独立正向证据、阻塞产生及可信验证事实、原子 assessed Checkpoint、成果版本与原答保护。LOCAL 实际题目 Evidence、真实来源依赖及提交前复核覆盖本批内评估路径，系统证据不足保留待评估义务。
- 沿用既有 40 项 B.2 定向验证、20 项 R1 定向验证、13 项补充单元验证及最终 22 项真实 PostgreSQL 回归（18 新增参数场景、4 定向回归），各通过轮均 0 失败、0 错误、0 跳过，各轮存在重叠，不累计为独立测试总数。原日志、选择及候选清单见前述实施和 R1 交接。本轮沿用 R1/R2 已通过的测试和工程验证证据，仅核对候选、文档与 Git/OpenSpec 门禁。
- B.3 承接动态决策、针对性新题及冻结目标、重点点与自动推进守卫、辅助交互；B.4 承接完整 LOCAL 来源、降级及阻断；B.5 承接后继/恢复/放弃生命周期、互斥、样本准备及生产开放门禁。B.2 内部 Assessing 保持测试装配，生产开放需后续完整链路验收。TR-05 完整 Mastery/薄弱点与历史纠正仍按原任务执行。
- TR-04B.2 CODE REVIEW PASS，TR-04B.2 ACCEPTANCE PASS，ENGINEERING CANDIDATE CONSISTENCY PASS，OPENSPEC STRICT VALIDATION PASS，READY FOR B.3 YES，B.3 IMPLEMENTATION AUTHORIZED NO，READY FOR TR-05 NO。正式进度 4/15，4.1 未勾选，G4 NOT STARTED。冻结 Design、Proposal、Delta/Main Specs、Migration、依赖及 Evaluation 样本保持一致，本轮无 Maven 测试、全量 verify、前端构建、真实模型调用、独立 Code Review 或 main 合并。按人工授权提交信息 `feat(p6): 完成 TR-04B.2 训练评价与掌握程度更新` 并推送指定功能分支，最终 Git SHA、远端一致性及工作区状态以本轮收尾核验结果为准。

### TR-04B.3 · 动态决策与训练交互实施交接（2026-12-21）

- 本轮人工授权仅覆盖 4.1 的 B3-01～B3-08。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `ab74a532fd09c060019571f0a1d86a2207995f81`，开工工作区 CLEAN，G1～G3 APPROVED，G4 NOT STARTED。依据冻结 Design §12 D1～D8、K1～K8 实施，4.1 未勾选，OpenSpec 4/15。
- B3-01 增加 V23 `is_key_point BOOLEAN NOT NULL DEFAULT FALSE`，八表不变。Planning/Replanning v2 严格布尔必填，合法 v1 缺省普通点；草稿持久化、稳定身份、确认快照和历史读回兼容。K7 生效计划修订与成果版本同事务递增。
- B3-02/03 复用 Assessing 建议及真实评价修订、正式计量、Mastery、当前计划、已解除/未解除阻塞及稳定独立题证据进行确定性决策。保存建议、允许集合、实际动作、调整、原因和版本化续步，与修订、Mastery、处理状态及成果版本同事务。普通/重点最低要求、硬额度、连续追问、难度边界与资源守卫落实；无独立 Decision/Mastery 调用。
- B3-04 动态 Questioning v2 使用合法阻塞短引用，真实交付时冻结可信 Turn/Revision/findingRef，校验实际题目考察目标及确定性重复题干；新题/追问关系、原题待答投影、有效独立验证和未解除阻塞闭环。B3-05 Explaining v1、HINT/EXPLAIN/QUESTION 及澄清使用真实交付事实，不回改历史快照，重答继承实际辅助和已揭示反馈。
- B3-06 内部显式 CONTINUE/SKIP/NAVIGATE/REANSWER 与可信 Intent 路由，保留待答题，跨版逻辑绑定、位置、合法续步和实际回执原子持久化；用户跳过不造评价，仍待评估禁止普通推进，已完成点禁止重开普通训练。B3-07 合法历史质疑保存固定 Turn/Revision 的 PENDING_REVIEW 成功回执，不重判历史。B3-08 合法完成候选绑定生效计划和成果版本、处理状态及待处理事实，保持 TRAINING，不启动正式报告。
- 核心验证映射：`TrainingPlanCandidateTests`、V22/V23 迁移和 `generalEditedPlanAndProductionReplanningDeliverOnlyRequiredQuestions` 覆盖数据及协议；`TrainingDecisionTests`、`automaticProgressionAtomicallyUsesKeyPointMinimum` 覆盖动作、最低考察、阻塞、额度、追问及难度；`dynamicQuestionBindsActualBlockingTargetAndReceivesHistoricalChallenge` 覆盖实际新题/追问、真实目标、有效独立解除、重复题、伪造引用和质疑；`deliveredHintAndReanswerRetainQualification`、`invalidExplainingOutputDoesNotCreateAssistanceFact`、`freeTextNavigationBindsActualIntentTargetAndRestoresWaitingQuestion` 覆盖辅助实际 HTTP 参数、交付、失败、重答及明确目标；`navigationRestoresHistoricalWaitingQuestionAndSkipDoesNotCreateAssessment` 覆盖主动交互及未完评价保护；`completionCandidatePreservesTrainingStatusAndCreatesNoReport` 覆盖完成候选；B.2 `assessingProtectsExistingFacts`、`assessingCommitsOnlyLegalContentAndPreservesAnswer` 及既有 M1/B.1 回归覆盖事务、回滚、重复、取消、迟到、来源与生产开放守卫。
- 实际测试使用 `mvn.cmd -Dmaven.repo.local=D:\develop\repository -DskipFrontend` 定向选择。合并回归 113 项全部通过（78 单元、35 真实 PostgreSQL）；后续增量回归 24 项全部通过（15 单元、9 真实 PG）、3 项、7 项、9 项及最终 5 项真实 PG 均通过，0 失败、0 错误、0 跳过，各轮存在重叠，不累计为独立测试总数。中间发现旧夹具缺少合法难度、旧 Planning Stub 版本拼接及内部节点装配名称冲突，纠正后相应失败场景已复测通过。最终增量使用 `spotless:apply spotless:check test-compile test`，Spotless Check、test-compile 通过。
- 工程候选 43 路径（+2556/-98），SHA-256 `e738f7290e057604ca1796f2fac7b1bbf47a90443e27693c7222c06907401f7d`。完整候选增加本交接记录，逐文件摘要、差异和原始字节 SHA-256 见 `target/tr04b3-candidate-manifest.txt`、完整差异见 `target/tr04b3-full-candidate.diff`。汇总算法为 Git UTF-8 路径原始字节升序、区分大小写，逐项拼接路径、NUL 与文件原始字节 SHA-256 二进制摘要后再次计算 SHA-256，完整指纹在本交接写入后计算。
- B.3 新动态模型与主动交互仅内部 GENERAL 装配；LOCAL 已有 Assessing 来源复核继续保留，新 LOCAL 补查、降级与完整受限交互闭环留 B.4；后继恢复及生产启用留 B.5，历史修订/完整弱点留 TR-05，Context 留 TR-06，正式报告留 TR-07。生产 Assessing 和新训练动作保持关闭，冻结 Design、Proposal、Delta/Main Specs、既有 Migration、依赖和 Evaluation 样本保持一致。未执行真实供应商调用、全量 Maven verify、前端构建、独立 Code Review、Git commit/push/merge。
- Git diff --check、凭据格式筛查、OpenSpec Strict Validation 均通过，暂存区为空。TR-04B.3 IMPLEMENTATION COMPLETE，REQUIRED VERIFICATION PASS，TARGETED REGRESSION PASS，M1 / B.1 / B.2 COMPATIBILITY PASS，PRODUCTION EXPOSURE GUARD PASS，OPENSPEC STRICT VALIDATION PASS，READY FOR B.3 CODE REVIEW YES，READY FOR B.3 ACCEPTANCE NO，READY FOR B.4 NO。保留未提交工作区，等待独立 Code Review 与人工阶段验收。

### TR-04B.3 正式验收记录（2026-12-21）

- B3-01～B3-08 验收通过；独立 STANDARD Code Review R01～R10 全部 COVERED，确认 Finding 0、必要验证缺口 0。R02-1 已撤销：评价提交后 Mapper 将 Turn 持久化为 ASSESSED，历史查询返回真实状态，永久推进阻塞的假设不成立。
- 复用已验收的定向回归证据，覆盖计划协议/迁移、动态决策与推进守卫、题目目标绑定/阻塞解除、辅助交付/重答、导航/跳过、完成候选，以及既有原子性、取消和迟到写回保护。OpenSpec Strict Validation、Git diff --check 和候选一致性检查通过；未运行全量 Maven、前端或真实模型调用。
- 工程候选 SHA-256：`e738f7290e057604ca1796f2fac7b1bbf47a90443e27693c7222c06907401f7d`。B.4 承接 LOCAL 来源补证、显式降级及受限交互闭环；B.5 承接恢复/放弃生命周期与生产开放门禁。B.3 ACCEPTANCE：PASS。

### TR-04B.4 · LOCAL 动态补证与来源保护实施交接（2026-12-21）

- Change `add-knowledge-training`；分支 `feature/p6-knowledge-training`；Base SHA `fbf5816e7aa19cf56207b741ab85dde08ca419d9`，开工工作区 CLEAN。G1～G3 APPROVED，G4 NOT STARTED；本轮用户授权 B4-01～B4-07、定向验证及本地候选 Commit。沿用 ENG-01 Commit-based Review；审查对象为包含本段的本地候选提交，相对 Base 使用 `git diff <BASE> <CANDIDATE>`；Candidate SHA 由最终 Git 提交及交接报告提供。
- B4-01：在 TrainingLocalContext 中复用稳定知识点及实际题目/评价 Evidence，按节点范围有限补查；区分检索匹配标识、实际注入、真实引用及派生依赖。继续使用原 RetrievalService、策略快照、Gateway、逻辑链及 Task 账本；补证后 Chat 使用独立序号，共享原节点重试和结构修复额度，必要输入超限拒绝。Intent/Java-only 路径不主动检索。
- B4-02：Assessing 优先实际题目 Evidence，系统证据不足时有限补证再评价；合法评价仍由原子 Checkpoint 写入。证据不足、技术失败、撤权、发布快照变化等不能形成虚假 Assessment Revision 或负向 Mastery；原答及正式计量保持。
- B4-03/B4-04：内部动态 Questioning 与 Explaining 支持 LOCAL；继承实际题目、评价、Focus 及阻塞验证目标的真实来源，按点与范围复用或补查；拒绝非法引用及无依据输出，保留旧题/评价。辅助交付的 Evidence 审计与 Assistance Fact 同事务保存，历史答题资格不重写。
- B4-05/B4-06：Java 确定引用及实际来源依赖，包括未展示引用的受限正文及派生内容；调用前、提交前复查同一发布快照及来源，沿用 Task/Execution 代次、取消、版本和锁序。历史已发布版本在仍授权时可回查，重新注入须符合当前发布版本。内部评价、辅助正文的读投影对失权整体隐藏，保留原答、正式计量、历史辅助事实及 Mastery。LOCAL 导航、重答和可信 Intent 继续受来源及位置守卫，重答继承原计划来源。
- B4-07：内部 AUTHORIZE_GENERAL / REVOKE_GENERAL 回执按 Task、稳定 point_key、语义范围及状态版本保存。显式 GENERAL 评价使用原题和合法必要输入，禁止引用本地 Evidence；仍使用受限题目/计划时保持 requiresLocalAccess，用户同意不能代替访问权限。任务声明 LOCAL；不创建新问题评价旧原答。来源恢复、对已阻断答卷的显式恢复/放弃受理及生产开放由 B.5 承接。
- 定向验证：首轮 78 项全部通过（46 单元、32 真实 PostgreSQL）；集中回归 124 项全部通过（80 单元、44 真实 PostgreSQL），包含原 M1 实际检索/Embedding/Rerank HTTP Stub、预算、取消、生产开放守卫及 B.1～B.3 路径；各轮存在重叠，不能相加当作独立测试总数。追加候选回归 69 项全部通过（31 单元、38 真实 PostgreSQL），覆盖补证、撤权、显式降级、实际 LOCAL 题目/讲解及历史发布版本回查。最终增量回归 37 项真实 PostgreSQL 全部通过，覆盖 LOCAL 自由文本策略固定且零检索、旧题重答来源继承、失权后跨点检索仅注入新点合法 Evidence、授权撤销、原答和辅助事实保护及既有导航/重答/生产受理守卫。全部通过轮均 0 失败、0 错误、0 跳过。测试使用 `mvn.cmd -Dmaven.repo.local=D:\develop\repository -DskipFrontend` 和实际影响范围内 `-Dtest` 选择。最终增量 `spotless:apply spotless:check test-compile test` PASS。
- 实际问题修正：动态节点和自由文本同链后继固定检索策略；补证独立调用序号与原节点尝试上限；真实引用及派生依赖守卫、历史/当前发布条件区分、受限辅助事实读回、重答来源继承。中间测试发现旧夹具非法难度及局部编译问题，已修正并复测。中间 81 项回归曾有 1 项 LOCAL 追问夹具难度不合法导致失败，修正后集中及增量回归均通过；新增换版夹具的局部变量名称冲突和创建路径参数缺失也已修正并通过编译。
- 阶段边界：4.1 未勾选，正式进度 4/15；生产动态 Action/Step 仍关闭。B.5、TR-05～09 未开始，未运行全量 Maven verify、前端构建或真实模型调用；冻结 Design/Proposal/Delta/Main Specs、迁移、依赖及 Evaluation 样本未修改。Git diff --check、候选新增行凭据格式筛查和 OpenSpec Strict Validation PASS。TR-04B.4 IMPLEMENTATION COMPLETE，REQUIRED VERIFICATION PASS，TARGETED REGRESSION PASS，PRODUCTION EXPOSURE GUARD PASS，OPENSPEC STRICT VALIDATION PASS，READY FOR B.4 REVIEW YES。独立 Code Review 和人工 B.4 验收尚待进行。下一步由人工授权独立 B.4 Review，审查同一候选 Commit；B.5 尚未授权。

### TR-04B.5 · 异常恢复与完整训练执行链路（2026-12-21）

- 用户正式授权 B.5 Apply、必要定向验证及本地候选 Commit；保留 B4-F01/F02 独立复审延期至 TR-04C。实施以冻结 Design 为准，不修改冻结需求、设计、验收标准或 Delta Specs。
- 阶段边界：正式进度 4/15，Task 4.1 未勾选；不推送、不合并 main、不开始 TR-05～09。B.5 交付结果与 Candidate SHA 待本轮完成后补记。

### TR-04B.5.1 · 原链恢复资格与评估恢复基础（2026-12-21）

- Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，Base `31359e3d81f39a6f1e1963e372f601a9d4b906c9`。本轮用户明确授权 B.5.1 实施、必要定向测试及本地 Commit。开工已有 B.5 授权记录及 Worker 默认支持改为显式拒绝的修改，均保留；显式声明支持的测试 Worker 随受理/领取守卫回归验证。
- 实施：基于当前答卷/评估修订及 Task 锁区分原链 Retry 与 `RESUME_ASSESSMENT`。新链使用独立 Execution 预算、固定期限、版本化原执行关联，跨链答卷归属与唯一后继通过既有 Execution JSONB 和查询校验。保持原答、answer_snapshot、正式考察事实及 Task 累计消耗；评价后的续步携带原修订及链身份，失败保留 PENDING，重试交付同步关闭原续步，合法位置替代同事务标记 SUPERSEDED。仍使用既有业务表。
- 验证：真实 PostgreSQL 定向回归 13 项 PASS（`target/b51-final.log`），最终增量回归 20 项 PASS（`target/b51-final-increment.log`），生命周期专项 8 项 PASS（`target/b51-lifecycle.log`）。各轮有重叠，不累计为独立场景数，均 0 失败、0 错误、0 跳过。覆盖期限/单链预算耗尽、Task 预算阻断、请求重放、原答及资格快照、真实评估模型 HTTP Stub 跨链恢复、取消与原链 Retry、源续步交付与合法替代、生产领取限制与派发回退。首次新增测试因旧夹具缺少 Task 预算账本失败，补齐账本后复测通过。Spotless Apply/Check、编译、Git diff --check、OpenSpec Strict Validate PASS。候选标识为包含本记录的 B.5.1 本地 Commit。
- 本轮为 B.5 子任务，Task 4.1 保持未勾选，正式进度 4/15。`RESUME_CONTINUATION`、`ABANDON_ASSESSMENT`、其他合法替代/处置出口与生产 Action/Step 开放矩阵、完整 B.5 验收及 TR-04C、TR-05～09 待后续授权范围实施。冻结 Design/Proposal/Delta/Main Specs、迁移、依赖及 Evaluation 样本未修改。未执行独立 Code Review、正式阶段验收、全量 Maven verify、真实供应商调用、推送或合并。

### TR-04B.5.2 · 已评估续步的跨链恢复与处置（2026-12-21）

- Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，Base `47e6e51c6486d6d32086ea108feb9f5f3e468e40`，工作区 CLEAN。用户明确授权 B.5.2 实施、必要定向验证及本地 Commit。B.5.1 交接连续，B.5 Apply 授权有效。
- 实施：`RESUME_CONTINUATION` 以真实未交付裁决、源修订、当前业务绑定、终态及唯一后继为受理依据，原链仍合法时沿 Retry，原链期限或必要预算实际耗尽时创建独立预算及期限的新链。实际预占遭拒的普通续步资源及额度事实保存于原 Execution 账本，恢复按 Task 和原链账本分别重验。新链仅衔接已裁决 Questioning/Explaining，保留 LOCAL 源依赖、实际来源、运行代次和取消守卫，不重新受理答卷、评估、裁决或更新 Mastery 及成果版本。
- 生命周期：PENDING 失败和取消后保留，真实交付及所有待交付副本原子 DELIVERED，合法位置/辅助动作和计划替代同事务 SUPERSEDED，显式续步放弃服务及合法提前结束置 ABANDONED。显式放弃同步 SUCCESS 回执且仅更新业务状态版本，保留已提交评价及正式考察事实；重复请求幂等，旧源、活跃执行、终态及迟到提交均由现有 Task 锁、来源及 Checkpoint CAS 保护。原链续步恢复沿真实持久绑定，不因无关历史质疑回执抢占原目标。无新业务表、Migration 或依赖变更。
- 验证：首轮真实 PostgreSQL 16 项 PASS（`target/b52-first.log`），LOCAL/交互及既有回归 49 项 PASS（`target/b52-local.log`），最终增量 26 项 PASS（`target/b52-final.log`），各轮 0 失败、0 错误、0 跳过；场景有重叠，不累计为独立测试总数。最终覆盖原链优先、跨天期限与调用/检索预算耗尽、Task 预算阻断、重放、跨点评估后已裁决 Questioning、LOCAL Questioning/Explaining 实际源依赖失权及恢复、合法替代、放弃与恢复竞争、处置事务回滚、取消及迟到提交、原答/评价/Mastery/正式考察及 outcome_version 保护，以及既有预算、换版、报告和生产领取守卫。HTTP 仅本地 Stub。Spotless Apply/Check、编译、Git diff --check、OpenSpec Strict Validate PASS。候选标识为包含本记录的 B.5.2 本地 Commit。
- 阶段边界：正式进度 4/15，Task 4.1 未勾选。`ABANDON_ASSESSMENT`、完整生产 Action/Step 支持矩阵、B.5 完整联验/70 Gold 及 TR-04C、TR-05～09 待后续实施。未进行独立 Code Review、正式阶段验收、真实供应商调用、全量 Maven verify、推送或合并；冻结 Design/Proposal/Delta/Main Specs 及 Evaluation 样本未修改。

### TR-04B.5.3 · 显式放弃正式答卷评估（2026-12-21～22）

- Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，Base `a1d0a8c42615c8fe026e21bf1bec3d3188915fb5`，工作区 CLEAN。B.5.1/B.5.2 交接连续，用户明确授权 B.5.3 `ABANDON_ASSESSMENT`、相关业务守卫、必要定向验证及本地 Commit。
- 实施：`TrainingAssessmentDisposition.abandonAssessment` 同步 SUCCESS/FINISHED，Task 锁内重验 TRAINING/PAUSED、显式确认、原答归属、当前绑定、失败或取消终态及合法阻断。当前 LOCAL 来源失权、已提交的系统证据不足失败、真实 Task 累计预算耗尽方可放弃，普通技术失败、单链耗尽仍优先恢复。评估普通调用的实际预占拒绝记录复用既有预算账本，区分 Task 与原链资源；处置回执不包含敏感原文、不投 Worker 或调用模型。
- 权威事实：Execution.result 的版本化 `assessmentDisposition` 与原正式答卷、源执行、明确确认、阻断事实及提交版本绑定；无唯一可信回执的 ANSWERED 默认为 PENDING。共享 SQL 判定覆盖待评估查询、换版/移动、领取、原链 Retry/RESUME_ASSESSMENT、评价提交 CAS；冲突的多个可信回执既不能释放普通训练资格，也不能重新提交评价或放弃。合法处置与 Task state_version/outcome_version 各一次递增原子提交，Turn 保持 ANSWERED，原答、answer_snapshot、正式考察、已有 Mastery/有效统计/独立正向证据不变。后续继续、合法辅助、导航及换版仍校验原状态、来源、Task 预算、正式考察额度；已放弃的旧答不可重新受理或评价。
- 验证：首轮真实 PostgreSQL 既有守卫 5 项 PASS（`target/b53-baseline.log`），核心 7 项 PASS（`target/b53-core.log`），并发与回执协议 7 项 PASS（`target/b53-concurrency.log`），最终重跑 24 项 PASS（`target/b53-final-retry.log`），各成功轮 0 失败、0 错误、0 跳过；轮次存在重叠，不累计为独立场景数。最终覆盖显式确认、合法暂停/失权/证据不足/Task Chat 与检索额度、真实 LOCAL 模型 HTTP Stub、源恢复重验、原 Retry/跨链评估最新叶、竞争/取消/迟到评价、有效及无效评价提交互斥、异常/重复回执、事务回滚、原答/资格/正式次数/Mastery/成果版本保护、后续额度/来源/继续/换版及 B.5.1 守卫回归。中间最终轮测试代码局部变量命名冲突及 MyBatis 跨命名空间嵌套 SQL 片段解析问题已修正，最终重跑全部通过。Spotless Apply/Check、编译、Git diff --check、OpenSpec Strict Validate PASS。候选标识为包含本记录的 B.5.3 本地 Commit。
- 阶段边界：正式进度 4/15，Task 4.1 未勾选。B.5.4 完整生产 Action/Step 支持矩阵及 B.5 整体联验/70 Gold、TR-04C、TR-05～09 待后续实施。本轮未新增业务表、迁移、依赖、状态机、分布式锁或调度机制；冻结 Design/Proposal/Delta/Main Specs 及 Evaluation 样本未修改。未进行独立 Code Review、正式阶段验收、真实供应商调用、全量 Maven verify、推送或合并。

### TR-04B.5.4 · 正式动态链路装配与 B.5 定向联验（2026-12-22）

- Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，Base `d54224328a725efd028876b925c16c1b38fa216f`，开工 CLEAN。B.5 Apply 已授权；本次范围为 D8 正式服务/Worker 装配、B.5 整体定向联验、70 Gold 与本地候选提交。
- 将 Action/Step 支持集中到 `TrainingActionMatrix`，共 22 个动态组合。M1 的 Planning/Replanning 和首题保持已有处理器；Intent、Assessing、动态 Questioning、Explaining 统一由 `TrainingDynamicConfiguration` 装配。受理、Retry、Resume、领取、恢复共用支持判定，Worker 校验唯一处理器及合法后继，检查实际模型与 LOCAL 依赖可用性；未知历史 Step 沿固定期限收敛。M1 REPORTING 保留基础回执及维护协议，完整报告处理器归 TR-07。
- `assistant.training.dynamic-enabled=false` 为默认生产配置，正式开放仍待 TR-04C 授权。门禁开启的测试装配通过实际 Spring 服务、Worker、PG 和本地 HTTP Stub 验证，原链 Retry、独立恢复及 Java-only 操作保留已冻结的资格和事务；合法历史题讲解使用目标题的实际来源及上下文，独立讲解结果不改变当前答题辅助资格。
- Gold 新增 Intent 20、Assessment 30、Decision 20，M1 Planning 8、Questioning 12 原文件未改。见 `evaluation/p6/README.md` 的执行入口、评分口径与 SHA-256，以及 `TrainingGoldTests` 对 90 个唯一 ID 和 70 条新样本的逐条确定性校验。真实模型语义评分及最终 116 样本冻结归 TR-09。
- 验证中修复 Gold 夹具 Long 装箱问题、用户主动生成新题的合法决策支持条件；M1 结构修复额度耗尽断言同步既有 Worker 的 BUDGET_EXCEEDED 契约，实际调用数、链预算及 Task 额度断言保留。首轮 25 项 PASS（`target/b54-first.log`）；正式装配/兼容联验 28 项中的 23 项通过，5 项失败随后在修正轮重跑；修正轮 18 项 PASS（`target/b54-corrected.log`），包含 12 个跨节点 LOCAL 依赖、M1 Planning 及 4 个正式恢复/交互场景、Gold。正式 LOCAL 来源有效及调用中失权、22 组合矩阵共 3 项 PASS（`target/b54-local-matrix.log`）。各轮有重叠；此前 B.5.1～B.5.3、B.1～B.4 已充分验证的独立场景沿用原证据。
- 最后一轮 M1 答卷守卫、取消/恢复、首题、计划换版互斥、跨不支持批次扫描和预算继承 11 项 PASS（`target/b54-m1-guards.log`）。成功轮均为 0 失败、0 错误、0 跳过；Spotless Apply/Check、编译、Git diff --check、OpenSpec Strict Validate PASS。候选标识为包含本记录的本地 Commit，READY FOR TR-04C = YES。
- 阶段边界为正式进度 4/15，Task 4.1 未勾选。B.4 F01/F02 独立复核及 TR-04 整体独立审查、正式验收和开放授权留 TR-04C；TR-05～09 待实施。本轮无新增业务表、迁移、依赖、状态机、分布式锁或调度机制；未修改冻结 Design/Proposal/Delta/Main Specs。未进行独立 Code Review、正式验收、真实供应商调用、全量 Maven verify、推送或合并。

### TR-04C-R1 · 正式答卷恢复资格与显式 GENERAL 恢复集中整改（2026-12-22）

- Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，已审查 Candidate / R1 Base `5e9379705767d1fcc62708c506266de276028be3`，开工 CLEAN。用户告知 TR-04C 集中独立审查 FAIL，接受 F01（P1）、F02（P2）并授权本轮 Apply、V01/V02 定向验证及新本地 Commit。B.4 F01/F02 独立复核已通过并 CLOSED，沿用其证据；V03 完整候选独立复核留 R2。
- F01：`TrainingExecutionMapper.findAssessmentLeaves` 从当前正式答卷的 answerExecutionId 在同 Task/owner 内沿原 Retry 和版本化跨链继承边遍历，识别唯一合法链末端。非法或分叉后继不能被跳过、选为合法恢复来源或令旧链重新激活。 `TrainingRetry` 的普通 Retry、显式 Resume 及暂停恢复共享该目标；其他业务续步继续使用原最新事实守卫。Task 锁内仍保留请求及业务版本、终态、活跃执行、处置 PENDING、后继、原链优先、预算与期限守卫；`TrainingAssessmentDisposition` 同步重验唯一末端。
- F02：新增 `TrainingRetry.retryAssessmentGeneral` 与 `resumeAssessmentGeneral` 显式服务入口。采用独立请求身份表达模式选择，实际 Action/Step 按既有 Retry/RESUME_ASSESSMENT 协议保存，实际来源为 GENERAL。原链仍有适用 Chat/Token 额度及期限时，沿原 Retry 继承全部账本、期限和恢复次数；原链适用资源或期限耗尽才可新建独立链预算，Task 累计资源不重置。GENERAL 无需 LOCAL 检索，实际调用继续经过完整预算预占。既有默认恢复保留原模式。
- `TrainingGeneralAuthorization` 复用稳定点授权回执，核对原题语义与授权范围、原答输入、原及当前计划、原题证据、Intent 继承身份与实际依赖、验证目标来源。GENERAL 仍消费受限原题及上下文，因此 requiresLocalAccess 保持 true；模型不注入 LOCAL Evidence 短引用，实际依赖保留在评价修订中。受理、执行及提交反复复核来源与授权，失权拒绝成果，无隐式降级或新题评价旧答；保留原答、资格、计数和合法成果版本。
- V01：实际 Spring 服务、Worker、PG 与 HTTP Stub 验证历史质疑后原 Retry、授权后新链、撤销后暂停恢复；同键重复、旧链、已评价答卷、非法或分叉后继拒绝。V02：真实 PG/HTTP Stub 验证显式 GENERAL 原链、新链（期限及 Chat 耗尽）、未授权、授权撤销、原题/计划/Intent 来源失权、语义范围不符、非法原题、Task 预算耗尽及调用中失权。核对实际输入、空注入证据、继承依赖、原答/资格/计数、Mastery、评价修订、成果版本及 Task/Execution 账本。
- 验证：首轮兼容 5 项 PASS（`target/c-r1-baseline.log`）；初次集中 18 项中 17 项通过，异常后继夹具缺失外层 schemaVersion 导致数据库约束拒绝，修复夹具后最终集中轮 25 项 PASS（`target/c-r1-final.log`），含 V01 3、V02 12、恢复及放弃互斥、暂停与门禁兼容 10。各轮存在重叠，最终轮 0 失败、0 错误、0 跳过。B.4 F01/F02 不重复整改。
- 直接答题兼容补测 3 项 PASS（`target/c-r1-direct-compat.log`），包括 LOCAL 成功、调用中失权及经授权直接 GENERAL 答题，0 失败、0 错误、0 跳过。Spotless Apply/Check、编译、Git diff --check、OpenSpec Strict Validate PASS。候选标识为包含本记录的新本地整改 Commit，READY FOR TR-04C-R2 = YES。
- 阶段边界：正式进度 4/15，Task 4.1 未勾选，dynamic-enabled=false。冻结 Design/Proposal/Delta/Main Specs、M1 及专项 Gold 不变。未新增业务表、状态机、分布式锁、调度机制或依赖。未进行独立 Code Review、正式验收、真实供应商调用、全量 Maven verify、生产开放、推送或合并。R2 承接 V03 完整候选独立复核与 Finding 闭合裁决。

### TR-04C-R3 · GENERAL 失败后恢复 LOCAL 的评估出口（2026-12-22）

- Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，已审查 Candidate / R3 Base `a489437a158db5c09f0ef3f7664b14592c23f644`，开工 CLEAN。用户告知 B.4 F01/F02、TR-04C F01/F02 均已独立复核 CLOSED；R2 唯一确认阻塞 F03（P2），本轮授权定向 Apply、V04 与必要兼容性验证及新本地 Commit。
- F03：`TrainingRetry.retryAssessmentLocal`、`resumeAssessmentLocal` 显式选择 LOCAL，和已有 GENERAL 入口共用受理与预算判定。默认 Retry/Resume 保持原实际模式；显式 GENERAL 继续验证有效授权。GENERAL → LOCAL 必须属于 LOCAL Task、复核真实当前源和同一原答，继承原始答卷及业务绑定。原链可用时继承期限、Chat/Token、检索账本及恢复次数；期限或适用逻辑资源耗尽后才允许新链，Task 累计预算不变。
- `TrainingExecutionMapper.findAssessmentLeaves` 识别具备可信显式 LOCAL 请求身份及 requiresLocalAccess=true 的 GENERAL → LOCAL 继承边，保留原链、跨链、状态和唯一末端校验。历史 Execution 的实际模式不改写。 `TrainingGeneralAuthorization` 复用共同原题、计划、Intent 身份及源依赖校验；`TrainingAssessingNode` 切回 LOCAL 时重验原题及 Intent，在实际注入与提交前沿既有 LOCAL 守卫验证权限与文档。GENERAL 授权失效仍拒未经授权的 GENERAL 恢复。
- `TrainingAssessmentDisposition.localSourceUnavailable` 删除将 GENERAL 授权失效归类为 LOCAL 失权的分支，仍按真实 LOCAL 来源、原题/计划/实际依赖、已执行 LOCAL 证据不足事实及 Task 累计预算判断放弃阻断。可合法恢复 LOCAL 时授权撤销本身不构成放弃依据；真实失权或不足仍沿既有 K6 合法处置。保留 Task 锁、原答、资格、正式考察计数、成果版本及评估/恢复/放弃/取消互斥。
- V04：真实 Spring 服务、Worker、PostgreSQL 与本地 HTTP Stub 验证 GENERAL 失败及授权撤销后，源恢复的原链 LOCAL Retry、期限/Chat 耗尽的新链 LOCAL 恢复；核对 LOCAL→LOCAL、LOCAL→GENERAL、GENERAL→GENERAL、GENERAL→LOCAL，源仍失权、Intent 依赖失权、非法原题、有限补证仍不足、取消后原链恢复、调用中撤权、合法放弃及已处置拒绝。对实际 HTTP 输入、原始题答、短引用及来源依赖、资格/正式计数、账本、Mastery、修订及成果版本作定向断言。
- 首轮兼容 7 项 PASS（`target/c-r3-compat-first.log`）；首轮 V04 与必要互斥回归 17 项中 16 项通过（`target/c-r3-v04.log`），资料不足夹具的空结果错误标记为成功，正确触发了检索故障分类，随后改用实际合法补证片段及持续不足的模型 Stub。
- 修正后最终定向轮 21 项 PASS（`target/c-r3-final.log`），V04 9 项及受共同模式选择改动影响的 V02 12 项。首轮的 8 项恢复/放弃/提交互斥及非法、分叉后继回归已 PASS，首轮兼容的 7 项 PASS 保留。成功轮 0 失败、0 错误、0 跳过，各轮重叠不累计为独立场景数。Spotless Apply/Check、必要编译、Git diff --check、OpenSpec Strict Validate PASS。候选标识为包含本记录的新本地 Commit，READY FOR TR-04C-R4 = YES。
- 阶段边界：正式进度 4/15，Task 4.1 未勾选，dynamic-enabled=false。冻结 Design/Proposal/Delta/Main Specs、Gold 保持；无新增业务表、独立状态机、依赖、分布式锁或额外架构。未进行独立 Code Review、正式验收、真实供应商调用、全量 Maven verify、生产开放、推送或合并。R4 承接本轮候选独立复核与 Finding 闭合裁决。

### TR-04C-REGRESSION-FIX · 阶段工程验收回归整改（2026-12-22）

- Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，M1 Base `77a7c44ed38b5becdc5e1cbf7522237df4d6ce45`、已独立审查 Candidate / 本轮 Base `97736a553cad090dac763c4606d3b2f53a12ea62`，开工 CLEAN。用户确认 TR-04C-R4 REVIEW PASS，B.4 F01/F02 和 TR-04C F01/F02/F03 均 CLOSED，V01～V04 PASS，D1～D8、K1～K8 及适用 AC/REL/INV/指定工程场景覆盖充分。本轮授权最小回归整改、定向复测、累计证据验收与本地整改 Commit。
- 原正式验收实际执行一次 `mvn -B verify`，Surefire 1150 项（1133 通过、0 失败、5 错误、12 跳过），BUILD FAILURE，27:49（`target/tr04c-acceptance-verify.log`）。独立补齐打包（`target/tr04c-acceptance-package.log`）PASS，含 npm ci、Vite build、JAR、Spring Boot repackage；补齐 Failsafe 66 项（64 通过、2 失败、0 错误、0 跳过），BUILD FAILURE，12:06（`target/tr04c-acceptance-failsafe.log`）。12 项跳过源于离线清单未指定（2）及历史重放/可选专项实验未启用（10）。此前 1197 项通过及已完成 Gold 70、矩阵、生产门禁验证证据保留。
- 整改仅修改两个测试文件。 `TrainingPersistenceTests` 的四项规划领取/恢复、Worker 提交与取消、Redis 代次取消、Checkpoint CAS 回滚用例将夹具 Step 从历史占位 ASSESS 调整为合法 GENERATE_PLAN，保留原断言。辅助交付资格用例使用合法 EXPLAINING/PENDING 承接事实代替 RUNNING/FINISHED 矛盾夹具，保留辅助事实、冻结资格、迟到提交及回滚断言，并明确断言失败/取消终态。`DatabaseIT` 两项 V19/V8 升级测试将最终 Flyway 版本断言从 22 修正为实际 23，原兼容性断言全部保留并执行。
- 定向 Surefire 6 项 PASS（`target/tr04c-regression-fix-surefire.log`，原 5 错误及同一参数化测试的另一分支）；定向 Failsafe 2 项 PASS（`target/tr04c-regression-fix-failsafe.log`，原 2 失败）。两轮均 0 失败、0 错误、0 跳过。按用户调整后的验收策略，累计 Surefire 1138 通过/12 合理跳过、Failsafe 66 通过，共 1204 通过/12 跳过，原 7 个未通过项全部关闭，已通过的重复参数分支只计一次。原始完整 Maven verify 失败记录保留，未重新执行完整 verify、全量 Surefire/Failsafe、前端构建、打包或 Gold 测试。
- 本轮无生产代码、迁移、配置、冻结设计、Spec、Gold 变更；编译、Spotless Apply/Check、Git diff --check、OpenSpec Strict Validate PASS。复用 R4 独立审查及已通过的阶段工程证据，累计工程验收 PASS，无新增必要验证缺口。READY FOR PRODUCTION EXPOSURE = YES，READY FOR TR-04C-CLOSEOUT = YES；实际生产开放和正式收尾仍须人工授权。候选标识为包含本记录的本地整改 Commit。
- 正式进度保持 4/15，Task 4.1 未勾选，dynamic-enabled=false。未进行独立 Code Review、真实模型调用、生产开放、收尾 Commit、推送或合并。TR-05～TR-09 按原规划承接。

### TR-04C-CLOSEOUT · 正式阶段验收与收尾（2026-12-23）

- 用户正式确认累计工程验收 PASS，授权 TR-04 收尾及功能分支推送。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，独立审查 Candidate `97736a553cad090dac763c4606d3b2f53a12ea62`，最终验收 Candidate `b2f119dc9ea004da76f10b907f09e7f0e93068b9`，开工 HEAD 一致、工作区 CLEAN。
- 五项历史 Finding（B.4 F01/F02、TR-04C F01/F02/F03）和七项工程回归问题均 CLOSED，累计 1204 项通过、12 项合理跳过，无剩余阻塞。原始完整 verify 失败、独立打包与 Failsafe 证据、定向整改和累计验收策略保留，详见 [TR-04 阶段工程验收归档](../../../docs/archive/p6-tr04-acceptance.md)。
- TR-04 具备生产开放资格，默认 `assistant.training.dynamic-enabled=false`，目标环境可经授权显式启用。Task 4.1 正式完成，OpenSpec 5/15；READY FOR TR-05 = YES。TR-05 实施仍须独立授权，整个 Change 保持在办。
- 本轮仅更新任务及阶段归档文档，复用全部已有验证证据；不重复测试、构建或调用真实模型，不修改生产代码、测试、迁移、配置及冻结设计，不独立审查、不合并 main、不归档整个 Change。Git diff 检查与 OpenSpec Strict Validate 作为收尾验证，最终 Commit 及远端一致性以本轮 Git 核验为准。

### TR-04B.4-R1 · 跨节点来源依赖与补证去重定向整改交接（2026-12-21）

- 人工裁决来源为本轮用户明确告知的独立 STANDARD Code Review FAIL，接受 B4-F01（P1）、B4-F02（P2）及 V01～V03 必要验证缺口。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`；原始 B.4 Base SHA `fbf5816e7aa19cf56207b741ab85dde08ca419d9`，已审查 Candidate / R1 Base SHA `4faa04e68530b31be66833306ba28e48261637b4`，开工 CLEAN。本轮仅授权两项整改、必要验证及新本地 Commit，原候选保留。
- B4-F01：根因是 Intent 实际消费依赖仅保存在已提交 `intentRecognition.sourceDependencies`，后继节点没有读取。复用该持久化 Java 权威记录，在同一 FREE_TEXT 逻辑 Execution 的 Assessing、动态 Questioning、Explaining 后继读取并校验，纳入现有调用前和 Checkpoint 提交前的来源复核，以及合法评价修订、问题及辅助内容的来源依赖/审计。继承依赖不加入实际注入 Evidence，不赋予短引用资格；缺失非法记录保守阻断。保留已提交 Intent、正式答卷/计数、位置、评价、辅助事实、Mastery 及原有来源模式与守卫。
- B4-F02：根因是补证候选超过八片时无条件替换末片，可能重复已入选新增片段。按知识库、文档、索引版本及 Chunk 的真实身份保持首次顺序并去重，同一身份正文冲突拒绝；前八片已含新增片段则维持原集合，只有其完全为复用片段才替换末片。HTTP 实际短引用、Injected Evidence 及派生依赖同源；检索策略及参数不变。
- V01：`TrainingPersistenceTests#intentSuccessorsInheritActualSourceDependencies` 真实 PG/HTTP Stub 参数场景覆盖 Intent→Assessing、Intent→导航 Questioning、Intent→Explaining 各自调用前撤权、调用中换版、合法提交及伪造继承依赖短引用。验证 Intent 已提交且后继自身资料仍合法，失权时阻断后继发送或提交、原答/计量/位置等已提交事实保留，合法成果记录真实上游依赖，继承依赖不进入实际注入，未消费的历史来源排除。
- V02/V03：`supplementalEvidenceIdentityAndSharedAttempts` 真实 PG/HTTP Stub 复用五片加新增四片、八片复用加新增片、重复物理来源候选，检查 HTTP 实际顺序、短引用、持久注入身份和依赖；补证前/后瞬时重试、结构修复、双方重复尝试拒绝、逻辑链与 Task 累计额度，核对实际请求次数、调用序号及账本，失败保持合法原答、正式计量及待评估状态。
- 首次 V01 夹具轮因历史题和当前题序号重复失败，修复夹具后有效定向回归 58 项通过（31 单元、27 真实 PG），0 失败、0 错误、0 跳过。包含 V01/V02/V03、B.1 Intent 历史目标、动态导航、有限修复及跨代次尝试额度守卫。最终候选回归 56 项真实 PG 全部通过，0 失败、0 错误、0 跳过。包含 V01 12 项、V02/V03 10 项、原 B.4 评价与动态 LOCAL 31 项、M1 实际检索/Embedding/Rerank 1 项及生产受理边界 2 项；覆盖未消费历史的排除、调用序号 0/1/2/10/11/12 适用组合、Intent 后继链 4 Chat 上限及 Task 300 Chat 上限、Task/Execution Token 和检索账本与失败保留事实。测试各轮重叠不累计为独立测试总数。实际命令使用 `mvn.cmd -Dmaven.repo.local=D:\develop\repository -DskipFrontend` 及定向 `-Dtest`，最终 Spotless Apply/Check、test-compile、test PASS。
- 阶段边界：正式进度 4/15、4.1 未勾选，G4 NOT STARTED；冻结 Design/Proposal/Delta/Main Specs、Migration、依赖与 Evaluation 样本不变；不开放生产动态节点/action，不开始 B.5 或 TR-05～09。Git diff --check、候选新增行敏感信息筛查、OpenSpec Strict Validation PASS；未执行全量 Maven verify、前端构建或真实模型调用。B4-F01/F02 REMEDIATION COMPLETE，V01/V02/V03 PASS，READY FOR B.4 RE-REVIEW YES。独立复审及人工验收尚待进行。本轮候选为包含本段的新增本地 Commit，最终 SHA 见提交报告，复审差异以 `git diff 4faa04e68530b31be66833306ba28e48261637b4 <NEW_CANDIDATE>` 及相对原始 B.4 Base 的必要整体影响确定。

## 5. M2 · TR-05 知识掌握与薄弱点管理

- [x] 5.1 依赖 TR-04。实现有效成果计算、薄弱点、历史纠正和成果版本。验证 COMPLETED 纠正、无伪造答题、直接、间接及全部失效、跨点重建、替代、竞态、重复纠正、事务失败回滚及辅助作答的有效证据资格，准备 Mastery Gold。承接 AC-13/14、REL-15、INV-05/06、E2E-05。
- [x] 5.2 M2 FULL Review 与集中回归，确认纠正后的有效依据、掌握与版本同事务。

### TR-05B · 实施授权（2026-12-28）

TR-05A 已关闭，人工批准 Design §13 的 K1～K6、D01-A、D02-B 及 ET-01～30。基线 7bd6eb94d292859655904ff3952e1c46759a0f34，授权仅覆盖 5.1 的 B.0～B.3 连续实施及定向验证。保留 5/15，集中独立审查由 TR-05R 承接，M2 验收归 5.2。

### TR-05B · 实施交接（2026-12-28）

- 候选为 feature/p6-knowledge-training 上述 HEAD 的未提交工作区。保留开工前已有的 docs/tr-05a.2-planning-review.md。Task 5.1、5.2 待验收，G4 NOT STARTED，dynamic-enabled=false。原始 L1/L2 逐条追溯 UNVERIFIED。
- B.1 完成普通评价的弱点身份、讲解待验证、有效依据及实际消费记录。B.2 接入显式 REVIEW_CHALLENGE、合法替代、纯失效、跨点核查及原子重建。D02-B 保留原裁决并记录版本承接，受影响或不可证明的续步置 SUPERSEDED。B.3 新增 Mastery 12 条，累计 102/116，原 90 条摘要一致。
- ET-01～06 及 ET-14 复用 TrainingAssessmentCandidateTests、TrainingDecisionTests、TrainingWeaknessTests 和普通评价、动态题、辅助交付及来源用例。ET-07～13、14～17、18～29 由 TrainingPersistenceTests.historicalReviewCommitsOnlyCompleteOutcomes、historicalReviewProtectsUnrelatedContinuationAndRechecksDependencies、formalLocalAssessmentUsesActualSourceGuard 及原计划、报告、恢复测试联合验证。ET-30 由 TrainingGoldTests 验证。跨点依赖以受控历史夹具注入，实际核查及提交经 Spring、PostgreSQL 和 HTTP Stub。
- 定向 Maven test 记录见 target/tr05b1b.log（86）、tr05b2.log（11）、tr05cross.log（5）、tr05final.log（49）、tr05edge.log（24）、tr05confirm.log（19），最后 surefire:test 见 tr05unit.log（3）。各轮均零失败、错误及跳过，存在重复用例。早期格式检查及测试装配编译失败已修正。最后复测覆盖历史纠正、跨点、LOCAL 来源、阻塞两端失效与 Gold。
- 复用既有换版、恢复、迟到和报告保护证据。纠正与已移除点、待评价答卷恢复、旧报告迟到等组合未分别端到端复测。多点重判受既有四次 Chat 上限约束。真实语义和最终冻结留 TR-09。未运行全量 verify、独立审查或真实供应商请求。无提交，下一步为 TR-05R 集中审查。

### TR-05R-FIX · R1 集中整改与必要验证（2026-12-29）

- 人工接受 TR-05R R1 FAIL，授权 F01（P1）、F02～F05（P2）及 V01～V03。分支 `feature/p6-knowledge-training`，HEAD `7bd6eb94d292859655904ff3952e1c46759a0f34`。整改前 37 个工程文件、39 个完整候选文件及含规划稿的 40 个工作区文件摘要均与授权一致。保留 `docs/tr-05a.2-planning-review.md`。正式进度 5/15，5.1、5.2 待验收，G4 NOT STARTED。
- F01 以原评价修订交付序号重算答题前反馈曝光，保留冻结资格及辅助序号。F02 仅从目标交付前同点有效弱点事件恢复身份，替代后重放有效解决事件。F03 使用提交时锁定的 Task 账本。F04 对原裁决、计划、题目及实际来源复核，撤权仅终止无资格续步。F05 三种历史用途共用严格整数版本校验。
- 修改 TrainingAnswerQualification、TrainingAssessmentCandidate、TrainingAssessmentOutcome、TrainingHistoricalAssessmentNode、TrainingWeakness、历史核查 Prompt 和 TrainingPersistenceTests，另追加本交接。相对 R1 新纳入的路径为已跟踪的 TrainingAnswerQualification.java，已跟踪文件由 33 个增至 34 个，新增候选仍为 6 个。工程候选 38 文件 SHA-256 `990b5e839da13d7983c6f43669ec8f01d4af52babdb4624f645ce7499b8e0f2b`，完整候选 40 文件。沿用 Git UTF-8 路径按字节升序、路径加 NUL 及原始字节 SHA-256 二进制摘要的汇总算法，含本交接的完整指纹见本轮报告。
- 定向验证命令为 `mvn.cmd -B -DskipFrontend '-Dtest=TrainingPersistenceTests#assessmentRecoveryIgnoresUnrelatedReceiptsButProtectsItsLeaf+historicalReviewCommitsOnlyCompleteOutcomes+historicalReviewProtectsUnrelatedContinuationAndRechecksDependencies+historicalReplacementReusesWeaknessIdentity+formalLocalAssessmentUsesActualSourceGuard+assistanceDeliveryAndQualificationFreezeUseCommittedInteractionOrder,TrainingAssessmentCandidateTests,TrainingWeaknessTests' test -l target/tr05r-fix-final.log`。同一工程候选的 Spring、PostgreSQL Testcontainers、HTTP Stub 34 项及普通评价与弱点单测 15 项，共 49 个独立用例均有通过证据。tr05r-fix-final.log 为 48 通过、0 失败、1 错误、0 跳过，INCONCLUSIVE 读取 Task 时 JDBC 报 Address already in use。原候选执行 `mvn.cmd -B -DskipFrontend '-Dtest=TrainingPersistenceTests#historicalReviewCommitsOnlyCompleteOutcomes' test -l target/tr05r-fix-retest.log`，11 项全部通过，零失败、错误及跳过。早期格式及测试编译错误已修复。首轮 tr05r-fix-suite.log 有 48 项通过，V01 第二次 REVIEW 误用 RECHECK 的 Stub 响应，修正后复测。
- F01 纯失效后 Retry、替代后 Resume 均完成内容评价且无掌握贡献。F02 重复暴露替代后唯一身份，后续独立解决仍为 RESOLVED。F03 最后一次 Chat 用尽后纠正成功且续步 SUPERSEDED，正常预算承接可重试。F04 双文档撤权仅终止受影响续步。F05 REVIEW 字符串、RECHECK 布尔值、REBUILD 小数均拒绝并保留原成果与消费。
- V01 同键及移除点分别纠正，保留当前计划、位置、待答题及计数。V02 阻塞旧代次重建后换代，旧响应无成果写入，新代次提交一次，账本保留三次已知及一次未知调用。V03 多点重建前四次调用记账，第五次拒绝，三份答卷和两点成果保持。
- ET-01～17、23～29 具备直接证据，ET-18～22 联合复用原报告迟到守卫和当前 COMPLETED 纠正断言。ET-30 复用原 Gold 离线校验。剩余阶段边界沿 Design §13.3。未执行 M2 集中回归、全量 verify、真实供应商调用或 MCP。正式 Delta、Migration、动态开关及 Gold 保持，原始 L1/L2 追溯仍为 UNVERIFIED。整改自检通过，待 TR-05R R2 独立复审，尚未提交。

### TR-05R-FIX2 · F02 弱点身份继承（2026-12-29）

- 人工接受 TR-05R R2 FAIL，仅授权 F02 整改及定向验证。F01、F03～F05 已关闭，沿用 V01～V03 及 JDBC 复测证据。分支 `feature/p6-knowledge-training`，HEAD `7bd6eb94d292859655904ff3952e1c46759a0f34`。开工核对 38 个工程文件、40 个完整候选文件及含规划稿的 41 个工作区文件，三组指纹均与授权一致。
- 按 Design §13.1 K3、AC-14，`TrainingAssessmentOutcome` 向 `TrainingWeakness` 传入被替代修订。目标前有效投影未匹配时，仅按同点、同类型和规范化描述继承原键及首次发现信息。原事件不参与重放，解决资格仍依赖有效事实。当前成果只使用合法替代及其他剩余有效事件。
- 扩展 `TrainingPersistenceTests#historicalReplacementReusesWeaknessIdentity`。首次暴露替代后独立解决仍为 RESOLVED，再次暴露仅保留一个原键。原修订仅有效标记变化，掌握依据排除旧修订。不同缺口分配新键，撤回缺口后投影为空。原重复暴露替代及后续解决两项回归通过。
- 首轮 `target/tr05r-fix2.log` 7 通过、1 错误。FIRST_REPEATED 夹具遗漏 contentRefs，触发未配置的 RECHECK。显式声明独立评价并断言内容依赖为空后，执行 `mvn.cmd -B -DskipFrontend '-Dtest=TrainingPersistenceTests#historicalReplacementReusesWeaknessIdentity,TrainingWeaknessTests' test -l target/tr05r-fix2-final.log`，6 项 PostgreSQL/HTTP Stub 集成测试及 2 项弱点单测全部通过，0 失败、0 错误、0 跳过。定向 Spotless Apply 及 Maven validate 阶段 Check 通过。
- 工程候选 38 文件，按 B.3 规则计算 SHA-256 `044ec792fcec95683051cf832b2f8bb61229ee219a768ba09ed2b3bfb69fe466`。完整候选 40 文件，含本交接的摘要见交付报告。正式 Delta、Migration、Gold、动态开关及规划稿保持。未重跑 49 项、全量 verify、真实模型或 MCP。进度 5/15，5.1、5.2 未勾选，G4 NOT STARTED。F02 待最终独立复审，尚未提交。

### TR-05R-FIX3 · F02 历史时序与稳定身份（2026-12-29）

- 人工接受 F02 Final Review FAIL，将同轮再次纠正提前匹配后续弱点的 P2 归入 F02。本轮仅授权 Task 5.1 的 F02 整改及定向验证。分支 `feature/p6-knowledge-training`，HEAD `7bd6eb94d292859655904ff3952e1c46759a0f34`。开工核对工程 38、完整候选 40、含规划稿工作区 41 文件三组指纹均与授权一致，暂存区为空。
- `TrainingHistoricalAssessmentNode` 从首份修订的 `interactionSequence` 读取原始评价位置。追加 SQL 只给新修订写实际交付序号，旧修订仅允许有效标记变化。身份匹配按双方原始位置筛选同点前序轮次，读取其当前有效修订，保留 FIX2 原修订继承及新键分配顺序。实际反馈曝光仍按各修订交付序号计算。最终重建使用依赖核查后保留的全部有效事件。
- `TrainingWeakness` 按 Design §7.3、§13.1 K3 的完全重复规则重放。同点同类型且规范化描述相同的后续暴露沿用投影中先出现的有效身份，更新最新证据。后续键仅在本次单点重放中用于定位讲解及合法解决事件。历史修订和原键保留，未见有效暴露的键不能单独解决弱点。
- `TrainingPersistenceTests#historicalReplacementReusesWeaknessIdentity` 新增 V3、V4。V3 首轮连续替代，第二次改为 visibility 分配新键，首次发现归首轮，后续独立评价原样保留并提供最新证据。V4 首轮较晚替代为 visibility，第二轮替代优先采用该前序身份。两例均核对注入历史、空内容依赖、掌握依赖、旧正文、每次成果版本加一、两份有效依据与唯一 OPEN 投影。`TrainingWeaknessTests` 新增完全重复暴露及后续解决资格断言。
- 首次 Spotless 筛选未命中，Maven validate 拦截格式问题。修正筛选后仅格式化上述四个 Java 文件。`mvn.cmd -B -DskipFrontend '-Dtest=TrainingPersistenceTests#historicalReplacementReusesWeaknessIdentity,TrainingWeaknessTests' test -l target/tr05r-fix3-final.log` 完成，Spotless Check 通过，8 项 PostgreSQL/HTTP Stub 集成测试和 3 项单测共 11 通过、0 失败、0 错误、0 跳过。沿用 F01、F03～F05 CLOSED 及 V01～V03、原 49 项、Mastery Gold 证据。未重跑这些用例、全量 verify、真实模型或 MCP。
- 工程候选 38 文件按 B.3 规则计算 SHA-256 `39c22f5cfaa10eb87ea9d44e49588fa4611ce814db31c834f9a12391159e8d2f`。完整候选及含规划稿工作区指纹见交付报告。正式 Delta、Migration、Gold、Prompt、动态开关及规划稿保持。原始 L1/L2 逐条追溯仍为 UNVERIFIED。进度 5/15，5.1、5.2 未勾选，G4 NOT STARTED。F02 保持 OPEN，待独立关闭复审，尚未提交。

### TR-05C · 正式阶段验收与收尾（2026-12-29）

- 用户正式确认 TR-05R FINAL GATE PASS，授权 Task 5.1 验收、阶段归档、提交及功能分支推送。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，基线 `7bd6eb94d292859655904ff3952e1c46759a0f34`。开工暂存区为空，工程 38 文件、完整候选 40 文件及含原规划稿的工作区 41 文件指纹均与独立复审一致。
- TR-05A 规划及设计冻结完成，TR-05B.0～B.3 全部完成。K1～K6 工程契约满足，D01-A、D02-B 实施及验证完成。F01～F05 全部 CLOSED，V01～V03、F02-V1～V4 全部 PASS。ET-01～30 必需证据完整，REQUIRED VERIFICATION 为 COMPLETE，无剩余阻塞及正式规范修订要求。
- 最终验收工程候选 SHA-256 为 `39c22f5cfaa10eb87ea9d44e49588fa4611ce814db31c834f9a12391159e8d2f`。收尾仅更新本记录、勾选 5.1 并新增 [TR-05 阶段验收归档](../../../docs/archive/p6-tr05-acceptance.md) 及索引。原规划稿保留在工作区。沿用既有测试及独立复审证据，收尾核验 Git 空白、候选范围、指纹和 OpenSpec Strict Validate。
- TR-05 ACCEPTANCE 为 PASS，正式进度 6/15。G1～G3 已批准，G4 NOT STARTED，`dynamic-enabled=false`。原始 L1/L2 逐条追溯仍为 UNVERIFIED，真实模型语义验收归 TR-09。Task 5.2 未勾选，M2 FULL 工程审查与集中回归待独立授权。Change 保持在办。

### M2-FIX · M2-F01 整改交接

- 人工接受 M2 FULL 审查的 P2 阻塞 M2-F01，授权 Task 5.2 定向整改及 M2-V01～V03 验证。分支 `feature/p6-knowledge-training`，基线 `1b5ff07671003e2a034b135cf36c3bde9eb7731b`，联合审查起点 `77a7c44ed38b5becdc5e1cbf7522237df4d6ce45`。开工核对 TR-05 工程 38 文件及完整 42 文件指纹，保留原规划稿。M2 集中回归因发现阻塞中止，见 `target/m2-verify.log`。
- Design §12.4～12.6、K5、K7、K8.12 和 D02-B 继续适用。TrainingDynamicQuestioningNode 对 NEW_QUESTION 单独选择评价输入。合法无效内容评价核对原修订身份、无效原因、裁决及来源依赖，使用原题、原答和授权上下文生成新题，排除无效评价正文及其证据复用。保留有效修订、续步资格、来源和写回守卫。
- TrainingPersistenceTests 新增参数化验证。原生产代码复现六组 GENERAL／LOCAL 与 INSUFFICIENT、ANSWER_EXPOSED 后 CORRECT、LEGACY_UNKNOWN 的 INELIGIBLE，另五组在出题调用前中断。复现日志 `target/m2-f01-repro3.log` 为 0 通过、11 失败、0 错误、0 跳过。此前测试编译类型错误及单参数选择器未命中分别记录于 `m2-f01-repro.log` 和 `m2-f01-repro2.log`。整改首轮 `m2-f01-fix.log` 为 9 通过、2 错误，LOCAL 撤权及换版写回拒绝异常由 Worker 重抛，补齐测试异常及持久化断言。
- 最终命令 `mvn.cmd -B -DskipFrontend '-DspotlessFiles=.*TrainingPersistenceTests\.java' spotless:apply '-Dtest=TrainingPersistenceTests#invalidAssessmentContinuesWithIndependentQuestion+dynamicQuestionBindsActualBlockingTargetAndReceivesHistoricalChallenge+localContinuationRecoveryPreservesSourceDependencies+assessingCommitsOnlyLegalContentAndPreservesAnswer' test -l target/m2-f01-final.log`。PostgreSQL Testcontainers 和 HTTP Stub 验证 34 通过、0 失败、0 错误、0 跳过。M2-V01 六组唯一交付，M2-V02 Retry 与 Resume、账本、重复请求及迟到写回，M2-V03 伪造修订、裁决焦点、LOCAL 撤权及换版均通过，另有 22 项直接回归。轮次重叠不累计。Spotless Check、Git 空白检查及 OpenSpec Strict Validate 通过。
- 相对 HEAD 的工程候选为上述两个 Java 文件，按 Git UTF-8 路径升序拼接路径、NUL 与原始字节 SHA-256 二进制摘要，汇总 SHA-256 为 `2585bba1f04c507597cc21482cbd63f5ff93988a3e35c58943434e7cc06cef08`。完整候选另含本交接。保留原已关闭 Finding、TR-05 和 M1 兼容性审查结论及适用证据。原始 L1/L2 追溯 UNVERIFIED，正式进度 6/15，G1～G3 APPROVED，G4 NOT STARTED，dynamic-enabled=false。未运行真实供应商、MCP、完整 verify 或新一轮 FULL Review。M2-F01 保持 OPEN，等待独立整改复审，复审通过后再执行 M2 集中回归。Task 5.2 未勾选，M2 FINAL GATE FAIL。

### M2-B-FIX · M2-B-01 测试契约整改

- 人工确认 M2-F01 CLOSED、M2-V01～V03 及 M2-FIX REVIEW PASS，保留 M1、TR-04、TR-05 及已关闭 Finding 证据。Change `add-knowledge-training`，分支 `feature/p6-knowledge-training`，HEAD `1b5ff07671003e2a034b135cf36c3bde9eb7731b`。本轮仅授权 Task 5.2 测试整改、验证、自检和集中回归。
- 首次 `target/m2-verify.log` 为 INTERRUPTED，Surefire 142 通过、0 失败、0 错误、9 跳过，Failsafe 未运行。第二次 `target/m2-verify-final.log` 为 BUILD FAILURE，31 分 45 秒，Surefire 1186 通过、1 失败、0 错误、12 跳过。前端、打包及 Failsafe 未运行。唯一失败为 `assessingProtectsExistingFacts(String)[3]` 的 REPLACED，原第 3182 行期望累计 1 次调用，实际 2 次。原失败 XML 保留于 `target/pre-m2-b-fix-6fc5e6daaa874c639cf561d1f343d6c8/surefire-reports`。
- M2-B-01 归类为过期测试。Design §13.1 与 K5 要求保留合法原题和原答，排除失效目标的解除资格。仅调整 `TrainingPersistenceTests.java`。V1 先冻结原目标，再模拟替代，合法评价新增有效贡献及一次成果版本，零解除，替代阻塞继续生效。V2 返回旧 V1 引用，拒绝提交，保留待评估原答及原成果。两组均验证实际输入、正式考察次数及调用记账。新增伪造目标、跨 Owner、跨任务调用前拒绝验证。
- `mvn.cmd -B -DskipFrontend '-DspotlessFiles=.*TrainingPersistenceTests\.java' spotless:apply '-Dtest=TrainingPersistenceTests#assessingProtectsExistingFacts+historicalReviewCommitsOnlyCompleteOutcomes' test -l target/m2-b-fix.log` 执行 35 项保护及 11 项历史纠正测试，含 STALE_TARGET，46 通过、0 失败、0 错误、0 跳过。工程候选按前述规则计算 SHA-256 为 `28b585726a5dfff345b9344ae480a5cbea598472c33853124cd095982b9fd5b9`，出题生产文件 SHA-256 为 `5A6F770277AA25399167211CC4E7C895F67191BD3326EBC455D98133AE34BF70`，M2-F01 测试及辅助方法保持。
- 集中回归命令为 `mvn.cmd -B verify -l target/m2-verify-final2.log`，最终门禁以本轮报告及实际日志为准。正式进度 6/15，Task 5.2 未勾选，G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`。原始 L1/L2 逐条追溯 UNVERIFIED，真实模型语义验收归 TR-09。M2-CLOSEOUT 需另行人工确认。

### M2-CLOSEOUT · 联合工程验收

- 2026-12-29 用户正式确认 M2 FINAL GATE PASS、M2-F01 CLOSED、M2-B-01 CLOSED、REQUIRED VERIFICATION COMPLETE，授权 Task 5.2 收尾、阶段归档、提交及功能分支推送。M2-A FULL 联合审查、M2-FIX 独立复审及 M2-B-FIX 测试整改通过。M1 兼容性、TR-04、TR-05 联合契约及既有关闭证据继续有效。
- 最终 `mvn.cmd -B verify -l target/m2-verify-final2.log` 为 BUILD SUCCESS，45 分 50 秒。Surefire 1191 通过、0 失败、0 错误、12 跳过，Failsafe 66 通过、0 失败、0 错误、0 跳过。合计 1257 项通过，含两组定向验证的 34 项和 46 项。前端构建、打包、工程门禁及 102 个唯一 Gold 样本离线校验通过。历史中止及失败记录见 [M2 阶段验收](../../../docs/archive/p6-m2-acceptance.md)。
- 验收基线为 `1b5ff07671003e2a034b135cf36c3bde9eb7731b`。工程候选 SHA-256 为 `28b585726a5dfff345b9344ae480a5cbea598472c33853124cd095982b9fd5b9`，收尾前完整候选 SHA-256 为 `ac43f945003db76e57997c9a94f5f98a5b93c65abf94686ed7fd962b99b8faea`。收尾仅更新 Tasks、阶段归档及索引，沿用已验收验证结果。
- M2 ACCEPTANCE PASS，Task 5.2 正式关闭，进度 7/15。G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`。原始 L1/L2 逐条追溯 UNVERIFIED，真实模型语义验收归 TR-09。READY FOR TR-06 YES，待独立授权。

## 6. M3 · TR-06 Context Engineering、LOCAL 与 Memory V2

- [x] 6.1 依赖 TR-02～05。实现稳定历史、压缩、Evidence 复用和回查、删除协调及只读 Memory。验证权限和删除竞态、检索失败、显式降级跨点、换版、重启及撤销，压缩后删除或纠正引起的摘要失效、长历史预算及禁止虚假掌握。准备 Grounding Gold。承接 AC-08/09/11/20、REL-07、E2E-02/03/06。
- [x] 6.2 M3 FULL Review 与集中回归，包括 Ingestion、Conversation、Study 删除兼容性与 Memory 回归。

### TR-06B · Task 6.1 实施交接（2026-12-30）

- 授权范围为 B1～B3 连续实施、定向验证和自检。分支 `feature/p6-knowledge-training`，Base `dbe67e917b250b2d1f66f764b0d7600c80f7c01c`。G1～G3 APPROVED，G4 NOT STARTED。Checklist 保持 7/15，6.1、6.2 待验收。原始 L1/L2 逐条追溯 UNVERIFIED。
- `TrainingHistory` 合并交互序号，`TrainingContextBuilder` 组装节点输入、按稳定前缀压缩、校验摘要水位和来源。模型调用及写回沿用 Worker、Checkpoint 和预算账本。压缩在同一逻辑链内至多尝试一次，保留核心调用额度。纠正沿用原事务失效，资料撤权在读取及注入时排除相关内容。
- `TrainingLocalContext` 复用合法相关片段并记录匹配、实际注入、引用和派生依赖。`TrainingQuestionCheckpoint` 提供按题目、修订或讲解定位的内部证据回查。Grounding 支持陈述级引用校验，兼容现有单组引用。Memory V2 只读召回，实际 Embedding 通过既有调用控制计量。Intent 保留最小输入，`dynamic-enabled=false`。
- 主批次 `target/tr06-target.log` 通过 120 项，含 82 项 PostgreSQL 集成及 38 项单元和离线校验。最终增量 `target/tr06-final.log` 通过 32 项，包含同标题跨点降级拒绝、更新后 Gold 校验、Memory 14 项和检索传输超时 16 项。两轮均为 0 失败、0 错误、0 跳过，去重后 151 项。采用 Java 21、Maven 3.9.16、Testcontainers PostgreSQL 和本地 HTTP Stub。两轮均使用 `mvn.cmd -B -ntp -DskipFrontend '-DspotlessFiles=.*Training.*\.java' spotless:apply '-Dtest=…' test`，具体选择器见下方。
- 主批次选择器 `TrainingContextTests,TrainingGoldTests,TrainingAssessmentCandidateTests,TrainingQuestionCandidateTests,TrainingPlanningBudgetTests,TrainingPersistenceTests#contextUsesStablePrefixAndCountsActualCalls+formalLocalAssessmentUsesActualSourceGuard+historicalReviewCommitsOnlyCompleteOutcomes+formalDynamicExecutionSurvivesContainerRestart+realFormalAssemblyClosesDynamicAndRecoveryPaths+supplementalEvidenceIdentityAndSharedAttempts+freeTextAnswerRollbackAndCancelledGenerationPreserveOriginalWaitingQuestion+localAdmissionLocksBeforeTaskAndDeletionSeesCommittedDependency+localCreationAndDeletionUseTheSamePostgresLock+localDependencyChangesPreserveHistoryAndFenceThePriorSnapshot+localClaimRecoveryRetryAndCancellationRespectSourceLifetime+budgetInheritsAttemptsPendingAndUnknownAcrossRecoveryAndRetry+preservesAssessmentHistoryAndMixedEventOrderThroughSpringTransactions+explicitGeneralAssessmentRecoveryPreservesOriginalLocalFacts+explicitLocalRecoveryAfterGeneralRevocation+localContinuationRecoveryPreservesSourceDependencies+dynamicQuestionBindsActualBlockingTargetAndReceivesHistoricalChallenge+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence`。
- 最终增量选择器 `TrainingGoldTests,TrainingPersistenceTests#generalAuthorizationDoesNotTransferToAnotherPointWithTheSameTitle,MemoryRecallServiceTests,TrainingRetrievalTimeoutTests`。
- 初始编译修正 Lambda 捕获和装配参数。自由文本回滚断言按已有受理事件和未写入答卷核验。Memory Stub 补齐 1024 维实际客户端参数。保留前序失败日志 `target/tr06-compile*.log`、`target/tr06-first.log`、`target/tr06-second.log`、`target/tr06-focus.log`、`target/tr06-memory.log`。修正后 `target/tr06-mem2.log` 通过 36 项，重叠结果不累计。
- Grounding 10 条，累计 112 个唯一 ID，七份 JSONL 与 `evaluation/p6/README.md` 摘要一致。Spotless、Git 空白检查和 OpenSpec Strict Validate 通过。真实模型语义、成本和正式冻结归 TR-09。M3 FULL Review 与集中回归待授权。
- 未提交工程候选 37 个路径，含 32 个已跟踪修改与 5 个新增文件。范围为 Training 生产 Java、Task Mapper XML、六份训练 Prompt、四个测试文件及 P6 README 和 Grounding JSONL。按 Git 相对路径 UTF-8 升序拼接路径、NUL 和文件原始字节 SHA-256 二进制摘要，汇总 SHA-256 为 `f7f2319b51a73bd58cc331976a78dfb4deab0d3c1eb83456a9b888f4fb9770c0`。交接正文与用户规划稿 `docs/tr-05a.2-planning-review.md` 排除在工程候选外。暂存区为空。
- READY FOR M3 FULL REVIEW YES。待授权形成候选 Commit，并在独立干净工作树中按 Base 与 Candidate SHA 审查。未执行 Git 提交、推送、合并、真实在线模型、MCP、完整 Maven verify 或 TR-07。

### M3-CLOSEOUT · 联合工程验收

- 2026-12-31 用户正式认可 F10/F11 联合关闭复核结论，授权 Task 6.1、6.2 收尾、阶段归档、提交及功能分支推送。M3 工程验收 PASS，Evaluation OFFLINE PASS，F01～F11 和 LOCAL_FOLLOW_UP_FORGED 可靠性验证缺口均为 CLOSED。完整审查链、原始失败、复验及去重口径见 [M3 阶段验收](../../../docs/archive/p6-m3-acceptance.md)。
- 最终验收 Candidate 为 `fcefb756481d6ae001b14e4df0115760c0b96a99`。相对 M3 Base 共 39 文件、+3303/-221，38 个工程路径汇总 SHA-256 为 `20f53fc78db7f519572821a68f9a681db10ce30a63aced45f4122dc1a7ecf292`。收尾仅更新 Tasks、阶段归档及索引，复用已验收工程证据及七份 JSONL、112 个唯一 ID 的离线结果。
- Task 6.1、6.2 正式关闭，进度 9/15。G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`。原始 L1/L2 逐条追溯 UNVERIFIED。首次评估失败根因仍未确定，可靠性风险已通过确定性故障注入补证。真实语义、AI 质量、性能成本及 116 条冻结归 TR-09。READY FOR TR-07 YES，待独立授权。

## 7. M4 · TR-07 训练统计与报告

- [x] 7.1 依赖 TR-05/06。实现确定性统计、完成报告及 D3 三路径；验证降级、重试、并行纠正拒绝旧报告、旧报告明确过时、纠正结果持久、不采用失效评估派生结果、统计一致及报告来源权限。准备 Report Gold。承接 AC-15/16/18、REL-14/15、INV-10。

### TR-07C · Task 7.1 正式验收（2026-12-31）

- 用户授权阶段归档、进度更新、提交及功能分支推送。TR-07 工程验收 PASS，F01、F03、F04 经 R2 关闭，F02 经 R3 关闭，无新增 Findings。详见 [TR-07 验收归档](../../../docs/archive/p6-tr07-acceptance.md)。
- 基线 `be3b8e985f0a8a476b45a2d627559cc3dcaf4158`，17 个工程文件 SHA-256 `8328b8fae279613eeda7f603fe563c27dbfae0af2cdd8844b478eb36acc614f9` 与 R3 一致。沿用定向验证，Report Gold 4/4 离线通过，8 份 JSONL 共 116 个唯一 ID，摘要一致。
- 进度 10/15。G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`。原始 L1/L2 逐条追溯 UNVERIFIED。Task 8.1 承接公开接口、工作台、复制与 Markdown 导出，8.2 承接 M4 FULL Review 和集中回归，TR-09 承接真实语义、性能成本及最终冻结。READY FOR TR-08 YES，待独立授权。

## 8. M4 · TR-08 API 与训练工作台产品化

- [x] 8.1 依赖 TR-03～07。实现任务列表、工作台、状态和版本、轮询、稳定历史、导出和诊断。验证 Session、CSRF、Result、Request ID、AbortSignal、安全 Markdown、跨用户越权、Feedback、Trace、历史、报告及导出的来源失权行为，COMPLETED 合法纠正及拒绝普通训练，完整产品链路。承接 AC-01～20、E2E-01～08。
- [x] 8.2 M4 FULL Review 与集中回归，检查 API 到浏览器的状态表达、来源和纠正后报告。

### TR-08B · Task 8.1 实施交接（2026-12-31）

- 人工批准 TR-08A 并授权 B1～B5、定向验证和自检。基线 `feature/p6-knowledge-training`，HEAD `d15e336d699c0939604f6869d5c1f5b1a892889a`。候选为相对 HEAD 的全部工程变更及新增文件，排除本交接及既存未跟踪 `docs/tr-05a.2-planning-review.md`。共 47 个文件，31 个已跟踪修改、16 个新增。沿用 B.3 原始字节汇总规则，SHA-256 `4e292d531068706ba009075f36e19153057317955656bc9666c6ce6f8b660014`。未暂存、未提交。8.1、8.2 待正式验收，10/15，G1～G3 APPROVED，G4 NOT STARTED，默认 `dynamic-enabled=false`。
- 对照三个 Delta、Design §8、§12 及后续批准细则。AC-01～04、17 对应 TrainingTaskController、TrainingAdmission、TrainingPlanService 与列表、创建、计划页。复训仅复制授权计划为独立草稿，删除限无活跃执行的 COMPLETED、CANCELLED。AC-05～12、20 对应 TrainingCommands、TrainingQueryService、TrainingInteraction、TrainingRetry 和工作台。LOCAL 资料不足时按稳定点及语义显式授权，保留来源依赖，检索故障及失权分开处理。AC-13～16、18～19 对应历史、掌握、复核、报告、诊断及 TrainingReportMarkdownRenderer，复制和导出重新授权。沿用现有迁移和依赖。
- 原始 L1/L2 逐条追溯 UNVERIFIED。缺少完整原文的动作与状态守卫、异步编号、字段及冻结规则沿用已批准细则。历史证据见 `docs/archive/p6-tr07-acceptance.md` 及 M1～M3 归档，限未改变的持久化、Worker 和离线样本基础。新增公开边界单独验证。
- 定向测试使用隔离 PostgreSQL、实际 Spring Security 与 MockMvc、确定性 HTTP Stub。 `target/tr08-final.log` 30 项通过，含 TrainingPersistenceTests 的 productHttp、productLocal、productReport、报告纠正与失权、动态装配、计划竞争、旧协议及重试。 `target/tr08-effects.log` 28 项通过，含首题权限、Evidence、Trace、降级恢复、导航与答卷重放。两轮重叠，后者之后仅补充产品测试断言。前端 typecheck、build 通过。Chrome 本地 HTTP Stub 验证创建、确认、答题、轮询、响应中断重放、刷新、跨任务隔离、安全 Markdown、结束及导出。浏览器与后端分别验证。
- 待独立授权 8.2 M4 FULL Review 及集中回归。重点联验真实公开接口到浏览器的 E2E-01～08、失权和纠正后的各投影、异步取消与恢复及离线硬约束。未执行 M4、完整 Maven verify、在线模型、MCP、TR-09 或 TR-10。真实模型语义、用户实训、成本和样本冻结留待 TR-09。

### M4-CLOSEOUT · Task 8.1、8.2 正式验收（2027-01-01）

- 人工认可 M4-R3，授权阶段归档、任务收尾及功能分支提交推送。[M4 工程验收归档](../../../docs/archive/p6-m4-acceptance.md)记录 TR-08A/B、M4-R1、RECOVERY、DIAG、FIX-01、R2、FIX-02 和 R3 的证据与裁决。
- 基线 `d15e336d699c0939604f6869d5c1f5b1a892889a`，分支 `feature/p6-knowledge-training`。48 个工程文件按 UTF-8 路径字节升序复算 SHA-256 `e00f21b6f4559773dc9318340397c445af60620b3eee9533a4754930b01ccc3b`，逐项与 R3 一致。M4-F01、M4-R2-F01、M4-R2-F02 已关闭，工程验收及 Evaluation OFFLINE PASS，阻塞 Finding 与必需验证缺口均为 0。
- R2 集中 verify 在 FIX-01 候选通过，Surefire 1,296 项含 12 跳过，Failsafe 66 项全部通过。最终候选复用未受影响证据，采用 FIX-02 定向测试、前端构建及浏览器复验。R3 核对 8 份 JSONL、116 个唯一 ID。首次 LOCAL 规划 NODE_FAILED 根因及原始 L1/L2 逐条追溯保留 UNVERIFIED。
- 进度 12/15，G1～G3 APPROVED，G4 NOT STARTED，默认 `dynamic-enabled=false`。Change 保持进行中，TR-09 待单独授权。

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

### M3-FIX-01 · Task 6.1、6.2 整改交接（2026-12-30）

- 人工授权本轮统一整改、定向验证及本地候选提交。分支 `feature/p6-knowledge-training`，M3 Base `dbe67e917b250b2d1f66f764b0d7600c80f7c01c`，原 Candidate `6ae149ce0dc10e5fa4069f1cc1e3a5a7ed59fcfe`。原 FULL Review FAIL，F01 为 P1，F02～F07 为 P2。独立工作树原始失败记录见 `target/m3-dependency.log`。整改候选以含本交接的修复提交定位。
- F01、F06 在 Memory 发送前核验核心来源及选中历史，按原账本释放未发送预占，仅对启用条目查询存储故障复核资格后降级。F02、F03、F07 统一历史筛选，正式评估排除无关反馈与混合摘要，按实际消费继承修订和来源，讲解按冻结目标及计划版本归属。F04、F05 严格校验新版 LOCAL 出题陈述引用，必要证据先于可选历史和记忆，补查为新增片段留出空间。
- 定向验证使用 `mvn.cmd -B -DskipFrontend`、以下选择器及 `test -l`。使用隔离 PostgreSQL 和本地 HTTP Stub。原始失败及修正记录保留于 `target/m3-fix-a*.log`、`target/m3-fix-b.log`、`target/m3-fix-c.log`、`target/m3-fix-d.log`。首题测试补齐节点装配，压缩后重新读取摘要快照，账本按资源分别核对检索与释放的 Embedding。
- `target/m3-fix-e.log` 通过 92 项，含 49 项 PostgreSQL 集成。复验 CARRY、MASTERY、LAST_CHAT、LOCAL_REVOKED，覆盖首题撤权零发送、降级和取消、真实跨点纠正及后续出题、讲解换版重启、增量摘要、旧计划来源和语义、证据补查与预算边界。选择器 `TrainingContextTests,TrainingGoldTests,TrainingQuestionCandidateTests,TrainingPlanningBudgetTests,TrainingRetrievalTimeoutTests,TrainingPersistenceTests#contextUsesStablePrefixAndCountsActualCalls+firstLocalQuestionProtectsMemoryQueryAndDistinguishesStorageFailures+crossPointExplanationSurvivesRevisionAndRestartWithItsActualTarget+correctedCrossPointQuestionIsHiddenAndLaterQuestionsCarryOnlyEffectiveDependencies+historicalReviewProtectsUnrelatedContinuationAndRechecksDependencies+supplementalEvidenceIdentityAndSharedAttempts+formalLocalAssessmentUsesActualSourceGuard+localContinuationRecoveryPreservesSourceDependencies+localPlanningUsesRealEmbeddingAndRerankPermitsAndFencesRevokedEvidence+questioningDeliversFirstQuestionAfterRetryAndRestartsOnlyExhaustedRevision`。
- `target/m3-fix-f.log` 选择器 `TrainingPersistenceTests#assessingProtectsExistingFacts[27:30]+assessingProtectsExistingFacts[33:34]+intentSuccessorsInheritActualSourceDependencies+invalidAssessmentContinuesWithIndependentQuestion+realFormalAssemblyClosesDynamicAndRecoveryPaths`。通过 28 项，参数区间未入选，另以 `TrainingPersistenceTests#assessingProtectsExistingFacts` 补跑。原始 `target/m3-fix-g.log` 35 项中 34 通过，LOCAL_FOLLOW_UP_FORGED 首次在首轮评估前未见 Chat 发送，状态为 ANSWERED。JUnit Platform 单独复验第 28 项和第 27～28 项连跑均通过，见 `target/m3-fix-h.log`、`target/m3-fix-i.log`。未复现，具体触发原因未确定。去重 155 项均有通过记录，0 跳过。
- P6 七份 Gold 原始字节摘要与 README 一致，112 个唯一 ID，离线校验通过。工程候选按 TR-06B 口径 37 路径，汇总 SHA-256 `8d1f062b3d6c2ebe774d782f3fa688e618b859cd4f31b7ad130e77b037868df6`。规划稿留在实施工作树。
- 实施侧完成整改，七项均待独立复审。Checklist 7/15，6.1、6.2 待验收，G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`，原始 L1/L2 逐条追溯 UNVERIFIED。真实模型语义支持率及冻结归 TR-09。本轮未执行完整 verify、集中回归、独立复审、在线模型、MCP 或 TR-07。

### M3-FIX-02 · Task 6.1、6.2 整改交接（2026-12-30）

- 人工授权 F05、F08、F09 和首轮评估可靠性补证、定向验证、自检及本地候选提交。分支 `feature/p6-knowledge-training`，M3 Base `dbe67e917b250b2d1f66f764b0d7600c80f7c01c`，父候选 `27f6646bfff99e5bb155c0d26325ddac7935eb26`。工程候选沿用 TR-06B 的 37 路径口径，汇总 SHA-256 `d9a5e99054062c3a6439524e0365efd0a71e3bbca7891308d187198fed190609`。候选以包含本交接的提交定位。
- F05、F08、F09 实施侧 FIXED，待独立复审。补查对去重候选逐片检查完整请求预算，保留八片上限和新增证据要求。动态出题按稳定点、语义及当前来源资格筛选历史基准、复用片段和验证目标。显式讲解合并实际消费的评价、续步和历史依赖，回查正文及引用与历史注入共用修订失效检查。
- `target/m3-fix02-h.log` 使用真实 PostgreSQL、HTTP Stub 和 `mvn.cmd -B -ntp -DskipFrontend "-DspotlessFiles=.*Training.*\.java" spotless:apply "-Dtest=TrainingContextTests,TrainingGoldTests,TrainingPersistenceTests#contextUsesStablePrefixAndCountsActualCalls+crossPointExplanationSurvivesRevisionAndRestartWithItsActualTarget+correctedCrossPointQuestionIsHiddenAndLaterQuestionsCarryOnlyEffectiveDependencies+localContinuationRecoveryPreservesSourceDependencies+formalLocalAssessmentUsesActualSourceGuard+assessmentWorkerExitPreservesAnswerAndConvergesThroughRecovery+navigationChecksHistoricalScopeAndSourcesBeforeReusingTargets" test`，43 项通过。覆盖 6 个跨版导航、LOCAL_CHANGED、LOCAL_CROWDED、LOCAL_CORRECTED、讲解回查、纠正后再注入及增量压缩，还有 8 个 Worker 故障场景。
- `target/M3Fix02i.java` 按 JUnit Platform 唯一 ID 定向执行 12 项，见 `target/m3-fix02-i.log`。包含 LOCAL_FOLLOW_UP_FORGED、正常续步、补查首片超限后选用 3 字符新片、引用及依赖、动态出题及恢复。两组共 55 项通过，0 失败、0 错误、0 跳过。前序编译、测试数据、代理装配、账本断言及续步撤权错误码修正记录保留于 `target/m3-fix02-a.log` 至 `target/m3-fix02-g.log`。
- 复用 M1、M2 的取消、换代、预算结转、重试与恢复证据及 M3-FIX-01 的 155 项记录中仍适用的部分。首轮评估补证覆盖取消、资格失效、期限耗尽、预占前撤权、预算耗尽、节点拒绝和异常、结算失去资格。原答保留，失效代次无成果写入，终态不再领取。可恢复执行沿固定期限换代，未决消耗转未知，恢复后仅提交一次评价和掌握。首次失败根因仍未确定，原日志 `target/m3-fix-g.log` 及独立工作树 `target/m3-rereview-forged.log` 保留，新增诊断仅记录状态、代次、期限和账本信息。
- Spotless、Git 空白检查、OpenSpec Strict Validate 及七份 Gold 摘要和 112 个唯一 ID 离线验证通过。Checklist 7/15，6.1、6.2 待验收，G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`，原始 L1/L2 逐条追溯 UNVERIFIED。未执行完整 Maven verify、M3 集中回归、FULL Review、在线模型、MCP 或 TR-07。M3 工程验收仍为 FAIL，Evaluation OFFLINE PASS，READY FOR M3 CLOSEOUT NO，READY FOR M3 FINAL RE-REVIEW YES。

### M3-FIX-03 · Task 6.1、6.2 整改交接（2026-12-30）

- 本轮人工授权限于 F10、定向验证、自检和本地提交。分支 `feature/p6-knowledge-training`，M3 Base `dbe67e917b250b2d1f66f764b0d7600c80f7c01c`，父候选 `ba3d32608fd13c4d32f9fd28e8e6d4f528267d58`。独立最终复审已关闭 F01～F09 及 LOCAL_FOLLOW_UP_FORGED 可靠性缺口。F10 实施侧 FIXED，待独立复审。工程候选按 TR-06B 口径 37 路径，汇总 SHA-256 `6daecb9d393466788d90bf523ad387ba5fcbb0135f3758e670286c7290690b9b`，以包含本交接的提交定位。
- 动态出题沿用 `TrainingVerificationTargets.active` 对完整历史计算有效阻塞与解除事实，再按现有同点语义和来源资格筛选目标，随后分配短引用及依赖。保留评估端重复解除校验。独立原始复现见审查工作树 `target/m3-final-scope.log:74`，实施侧整改前复现见 `target/m3-fix03-a.log`。
- `target/m3-fix03-b.log` 通过 23 项，选择器 `TrainingWeaknessTests#effectiveBlockingFactsFollowBothEndsOfTheVerification,TrainingPersistenceTests#navigationRespectsResolutionAfterSourceRevocationOrCorrection+navigationChecksHistoricalScopeAndSourcesBeforeReusingTargets+localContinuationRecoveryPreservesSourceDependencies+invalidAssessmentContinuesWithIndependentQuestion`。真实 PostgreSQL 和 HTTP Stub 验证第二轮独有补充资料撤权后原解除仍有效，新题请求和冻结目标均为空，第三轮原答成功评估。纠正首轮评价并复核使第二轮失效后，仅绑定替代修订的新阻塞并正常解除。覆盖六个跨版导航及无效评价续步。
- `target/M3Fix03c.java` 按 JUnit Platform 唯一 ID 定向验证动态出题、续步、解除和 LOCAL_CHANGED，见 `target/m3-fix03-c.log`。两组共 30 项通过，0 失败、0 错误、0 跳过。Spotless、Git 空白检查及 OpenSpec Strict Validate 通过。Gold 沿用 M3-FIX-02 的 112 个唯一 ID 离线通过证据。
- 独立限制。整改前直接复核已解除目标的第二轮评价时，`TrainingVerificationTargets.read` 把待复核轮次自身纳入先前验证检查，Chat 发送前返回 INELIGIBLE。见 `target/m3-fix03-a.log` 和 `target/m3-fix03-history.log:75`。此路径属既有历史复核问题，需单独裁决。F10 的纠正验证采用正式首轮纠正及后继复核链路。
- Checklist 7/15，6.1、6.2 待验收，G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`，原始 L1/L2 逐条追溯 UNVERIFIED。未执行完整 Maven verify、M3 集中回归、在线模型、MCP、TR-07、推送或合并。READY FOR F10 CLOSEOUT REVIEW YES。

### M3-FIX-04 · Task 6.1、6.2 整改交接（2026-12-30）

- 人工授权限于 F11 核实、局部整改、定向验证和本地候选提交。分支 `feature/p6-knowledge-training`，M3 Base `dbe67e917b250b2d1f66f764b0d7600c80f7c01c`，父候选 `4e2669a4396014faadc945d8c2a5d99e92ea5be0`。F01～F09 和可靠性缺口沿用已关闭结论，F10、F11 实施侧 FIXED，待独立复审。
- `TrainingHistoricalAssessmentNode` 复核已评估轮次时，`TrainingVerificationTargets.read` 原先以当前题目序号作为含端点的查询上界，误将本轮解除事实视为先前验证。原始证据见 `target/m3-fix03-history.log:74`。修正为仅查询出题前轮次，保留真实先前解除、冻结目标身份、来源和有效修订校验。完整历史阻塞计算及纠正后的派生成果重建沿用既有实现。
- `target/m3-fix04-b.log` 使用真实 PostgreSQL 及本地 HTTP Stub，选择器 `TrainingWeaknessTests#effectiveBlockingFactsFollowBothEndsOfTheVerification,TrainingPersistenceTests#navigationRespectsResolutionAfterSourceRevocationOrCorrection+localContinuationRecoveryPreservesSourceDependencies`，9 项通过。确认原评价、替代和纯失效三个复核场景均核对实际请求、原答、成果版本、掌握和后续冻结目标。非法重复目标在发送 Chat 前以 INELIGIBLE 拒绝，仅原答受理递增成果版本。前序 `target/m3-fix04-a.log` 保留受理版本断言修正记录。
- `target/M3Fix04c.java` 按 JUnit Platform 唯一 ID 验证历史纠正、依赖复核、辅助资格、伪造目标、替代修订和恢复，见 `target/m3-fix04-c.log`。两组共 24 项通过，0 失败、0 错误、0 跳过。复用 M3-FIX-03 的 30 项中仍适用的证据，重新执行 F10 撤权及纠正路径。Spotless、Git 空白检查及 OpenSpec Strict Validate 通过。Gold 沿用 112 个唯一 ID 离线通过证据。
- 工程候选按 TR-06B 口径 38 路径，新增纳入 `TrainingVerificationTargets.java`，汇总 SHA-256 `20f53fc78db7f519572821a68f9a681db10ce30a63aced45f4122dc1a7ecf292`，以包含本交接的提交定位。Checklist 7/15，6.1、6.2 待验收，G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`，原始 L1/L2 逐条追溯 UNVERIFIED。未执行完整 Maven verify、M3 集中回归、FULL Review、在线模型、MCP、TR-07、推送或合并。READY FOR F10/F11 CLOSEOUT REVIEW YES。
