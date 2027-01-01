# M4-FIX-01 · 定向整改

2027-01-01 · `feature/p6-knowledge-training` · `add-knowledge-training` · Task 8.1

依据 [M4-R1-DIAG](m4-r1-diag.md)、[Design](../../openspec/changes/add-knowledge-training/design.md) §8、§12 及 [执行](../../openspec/changes/add-knowledge-training/specs/training-execution/spec.md)和[评估](../../openspec/changes/add-knowledge-training/specs/training-assessment/spec.md)契约。人工授权限 M4-F01、暂停恢复断言、辅助交付夹具和 LOCAL 定向复测。

## 候选

HEAD `d15e336d699c0939604f6869d5c1f5b1a892889a`。开工指纹 `cece2d4cd300f60600c310eaa6a8baf0f43802c9533ec7d89b360ac83dfd38b7` 与 M4 清单逐项一致。整改后仍为 31 个已跟踪修改、16 个未跟踪新增，暂存区为空。仅以下两个工程文件相对 M4 变化，其他 45 个逐文件摘要一致。

**新候选 SHA-256** `4981f823719f08702d404b86aed9d98d87b36e603dbc723cee7fea647187dc97`

沿用 M4 口径，按 UTF-8 Git 相对路径字节升序拼接路径、NUL、原始文件 SHA-256 二进制值，再计算 SHA-256。排除 Tasks 交接、既存规划稿及审查报告。清单见 `target/m4fix01-manifest.txt`。

## 整改及验证

- [TrainingApiErrors](../../src/main/java/com/lnjecit/knowledge/assistant/training/controller/TrainingApiErrors.java#L15) 增加 `@Order(Ordered.HIGHEST_PRECEDENCE)`。训练专用处理器优先匹配缺失资源和业务拒绝，作用域限 TrainingTaskController。全局兜底继续处理其他模块及未匹配异常。现有前端按 HTTP 状态处理明确拒绝，保留消息和请求 ID。
- [TrainingPersistenceTests](../../src/test/java/com/lnjecit/knowledge/assistant/training/TrainingPersistenceTests.java) 第 203～232 行将失败注入限定为目标执行新增 ASSISTANCE。受理已写入 FREE_TEXT，交付事务失败后逐项比对执行及序号，确认原输入保留。四次输入占 2、4、6、8，三次交付占 3、5、7，正式答卷占 9。两组均验证冻结资格、回滚及后续历史兼容。
- 同文件第 5924 行起断言取消收敛前恢复返回 INELIGIBLE，并核对 PAUSED、版本、活跃执行与原答快照。保留取消确认、幂等恢复、期限继承及过期阻断。公开接口夹具先注册全局 Advice，补验 40400、40921 和请求 ID。

**定向 Maven test**　离线、隔离 PostgreSQL、确定性模型与检索桩。Spotless 初次提示两处排版，调整后通过。TrainingPersistenceTests 6 项（暂停、辅助两组、两个 productHttp、LOCAL 规划），ApiServletMappingTests 1 项，KnowledgeBaseApiTests 8 项，共 15 项通过，失败、错误、跳过均为 0。日志 `target/m4fix01-targeted.log`。

**真实 HTTP 与浏览器**　Spring Boot、Security、Session、CSRF、隔离 PostgreSQL 与 Redis，默认动态关闭。跨账号工作台、报告、历史、Trace 及跨任务 Trace 均返回 404/40400。旧版本暂停及答题返回 409/40920，已完成任务普通答题返回 409/40926。非法参数返回 400/40000，知识库缺失仍为 404/40401。核对响应头与正文请求 ID、空错误数据及任务状态。Chrome 先暂停再从旧页面提交调整，收到 409，显示业务提示和请求 ID，无重发按钮，随后恢复成功。日志 `target/m4fix01-http.log`、`target/m4fix01-browser2.log`。另直接调用处理器核对 21 种拒绝映射，检索与模型异常分别为 50320、50321（`target/m4fix01-mapping.log`）。

启动时排除旧类目录造成的重复 Mapper，浏览器改用 M4 已验证的静态构建，解决旧静态资源缺少训练入口的问题。原始失败记录保留于 `target/m4fix01-app.log`、`target/m4fix01-browser.log`。

## 原始失败与剩余工作

- M4-F01 及两轮重复失败的暂停断言、辅助夹具已修复并复测通过。复用 DIAG 的配置、DEADLINE、SAME、DURING 通过证据，保留连接异常及夹具时序的历史记录。
- LOCAL 规划完整用例再次通过。首次 draftB 的 NODE_FAILED 缺少原始异常，根因 **UNVERIFIED**，计 1 项未解决问题。若复发需核对执行节点、脱敏异常类型、来源及预算。
- 前端源码、评估样本和裁决逻辑未变，复用 M4 typecheck、build 与 Evaluation OFFLINE PASS。两轮原始 verify 仍为失败。M4-R2 需独立复审、集中回归及 Failsafe，补齐 [DIAG](m4-r1-diag.md) 所列浏览器链路、失权、恢复、契约追溯和逐项验收证据。

本轮未执行完整 verify、完整 Evaluation、独立复审、真实模型或外部 MCP。Git 未提交或推送，OpenSpec 10/15，Task 8.1、8.2 待验收，G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`。M4 工程验收仍为 FAIL，下一阶段为 M4-R2。

- M4-FIX-01 IMPLEMENTATION: COMPLETE
- CONFIRMED FINDINGS FIXED: 1
- TARGETED VERIFICATION: PASS
- UNRESOLVED ISSUES: 1
- READY FOR M4-R2: YES
