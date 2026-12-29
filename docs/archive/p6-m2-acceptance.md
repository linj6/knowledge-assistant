# P6 M2 联合工程验收

2026-12-29，用户正式确认 M2 FINAL GATE 为 PASS，M2-F01 与 M2-B-01 均已关闭，必需验证完整。授权范围为 Task 5.2 正式验收、阶段归档、提交及功能分支推送。

Change 为 `add-knowledge-training`，分支为 `feature/p6-knowledge-training`，验收基线为 `1b5ff07671003e2a034b135cf36c3bde9eb7731b`。

## 联合审查与整改

M2-A FULL 联合工程审查覆盖从 M1 验收起点 `77a7c44ed38b5becdc5e1cbf7522237df4d6ce45` 到验收基线的 94 文件差异。审查确认历史纠正后的有效依据、掌握重建与成果版本在同一事务提交。M1 兼容性、[TR-04](p6-tr04-acceptance.md) 和 [TR-05](p6-tr05-acceptance.md) 联合契约及既有 Finding 关闭证据继续有效。

- **M2-F01 · CLOSED**。出题节点原先要求有效评价修订，导致合法无效评价的 `NEW_QUESTION` 续步被拒绝。整改后按 [Design](../../openspec/changes/add-knowledge-training/design.md) §12.4～12.6、K5、K7、K8.12 和 D02-B 核对原修订、无效原因、裁决及来源依赖。新题使用原题、原答和授权上下文，排除无效评价正文及其证据复用。独立复审确认恢复、来源及写回守卫有效，M2-V01～V03 和 M2-FIX REVIEW 均通过。
- **M2-B-01 · CLOSED**。原 `REPLACED` 测试要求累计调用一次，实际两次，模型桩仍返回已失效的目标引用。按 Design §13.1 和 K5 修正测试契约。V1 验证合法原答继续评价、有效掌握贡献及零解除事实。V2 验证旧引用被拒绝、待评估答卷及成果保留、实际消耗记账。伪造目标、跨 Owner 及跨任务绑定均在调用前拒绝。

## 验证证据

| 定向验证 | 结果 | 本地证据 |
| --- | --- | --- |
| M2-F01 原代码复现 | 0 通过、11 失败 | `target/m2-f01-repro3.log` |
| M2-F01 整改首轮 | 9 通过、2 错误，均为 LOCAL 写回拒绝异常 | `target/m2-f01-fix.log` |
| M2-F01 最终定向 | 34 通过、0 失败、0 错误、0 跳过 | `target/m2-f01-final.log`、`target/m2-f01-final.xml` |
| M2-B-01 定向 | 35 项保护及 11 项历史纠正场景，46 通过、0 失败、0 错误、0 跳过 | `target/m2-b-fix.log`、`target/pre-m2-final2-282b5449a2fd4813a8de00ebd6fc88dc/surefire-reports/` |

| 集中回归 | Surefire 通过 / 失败 / 错误 / 跳过 | Failsafe | 本地日志 |
| --- | --- | --- | --- |
| 首次 · INTERRUPTED | 142 / 0 / 0 / 9 | 未运行 | `target/m2-verify.log` |
| 第二次 · BUILD FAILURE，31 分 45 秒 | 1,186 / 1 / 0 / 12 | 未运行 | `target/m2-verify-final.log` |
| 最终 · BUILD SUCCESS，45 分 50 秒 | 1,191 / 0 / 0 / 12 | 66 / 0 / 0 / 0 | `target/m2-verify-final2.log` |

首次回归发现 M2-F01 后主动中止。第二次唯一失败为 `assessingProtectsExistingFacts(String)[3]` 的 `REPLACED` 断言。前两轮均未进入前端构建及打包。第二次失败 XML 保留在 `target/pre-m2-b-fix-6fc5e6daaa874c639cf561d1f343d6c8/surefire-reports/`。

最终执行 `mvn.cmd -B verify -l target/m2-verify-final2.log`，退出码 0。Spotless、编译、前端构建、JAR 打包、Spring Boot 重打包及 Failsafe verify 均通过。仅按本轮 `target/surefire-reports/` 和 `target/failsafe-reports/` 统计，合计 **1,257 项通过**。两组定向用例均在最终回归中再次通过，重叠用例只计一次。12 项条件跳过涉及 P3 实验、历史回放、pgvector 专项实验和本地分块样本。

[Gold 清单](../../evaluation/p6/README.md) 六份样本指纹一致。Planning 8、Questioning 12、Intent 20、Assessment 30、Decision 20、Mastery 12，合计 102 个唯一 ID。离线结构及 Java 硬性规则校验通过。

## 验收候选与阶段边界

指纹按 Git UTF-8 路径字节升序，逐项拼接路径、NUL 和文件原始字节的 SHA-256 二进制摘要，再计算 SHA-256。完整候选取正式收尾前的内容。

| 范围 | SHA-256 |
| --- | --- |
| 工程候选，`TrainingDynamicQuestioningNode.java` 与 `TrainingPersistenceTests.java` | `28b585726a5dfff345b9344ae480a5cbea598472c33853124cd095982b9fd5b9` |
| 完整候选，另含 [Tasks](../../openspec/changes/add-knowledge-training/tasks.md) | `ac43f945003db76e57997c9a94f5f98a5b93c65abf94686ed7fd962b99b8faea` |

收尾仅勾选 Task 5.2、追加验收记录并新增本归档及索引。工程候选指纹一致。原规划稿 `docs/tr-05a.2-planning-review.md` 保留在工作区。正式 Delta、Migration、Prompt、Gold 及 `assistant.training.dynamic-enabled=false` 保持原状。

**M2 ACCEPTANCE 为 PASS。** Task 5.2 正式关闭，OpenSpec 进度 7/15，G1～G3 已批准，G4 尚未开始。原始 L1/L2 逐条追溯仍为 UNVERIFIED。TR-06 待独立授权，真实模型语义验收归 TR-09。
