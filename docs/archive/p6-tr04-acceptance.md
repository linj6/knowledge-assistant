# P6 TR-04 阶段工程验收

验收及收尾授权日期为 2026-12-23。Change 为 `add-knowledge-training`，功能分支为 `feature/p6-knowledge-training`。

| 基线 | SHA |
| --- | --- |
| M1 | `77a7c44ed38b5becdc5e1cbf7522237df4d6ce45` |
| 独立审查 Candidate | `97736a553cad090dac763c4606d3b2f53a12ea62` |
| 最终验收 Candidate | `b2f119dc9ea004da76f10b907f09e7f0e93068b9` |

## 交付及审查

TR-04 已完成意图识别、评价、动态裁决、提示讲解、追问、历史质疑入口、恢复与放弃、LOCAL 来源保护和完整动态服务及 Worker 装配。22 种动态 Action/Step 组合经定向验证，四种来源模式的原链及新链恢复均通过验证。

用户确认 TR-04C-R4 独立审查 PASS，B.4 F01/F02 和 TR-04C F01/F02/F03 全部 CLOSED，V01～V04 通过，D1～D8、K1～K8 及适用 AC、REL、INV 和指定工程验收场景覆盖充分。

## 工程验收证据

| 实际执行范围 | 总数 | 通过 | 失败 | 错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| 原始 `mvn -B verify` 的 Surefire | 1150 | 1133 | 0 | 5 | 12 |
| 独立补齐 Failsafe | 66 | 64 | 2 | 0 | 0 |
| 整改后定向 Surefire | 6 | 6 | 0 | 0 | 0 |
| 整改后定向 Failsafe | 2 | 2 | 0 | 0 | 0 |

原始完整 verify 在 Surefire 阶段失败，独立补齐的 Failsafe 也有两项失败。前端构建、JAR 打包和 Spring Boot repackage 通过。原七项未通过用例经最小测试夹具及版本断言整改后全部通过，生产业务代码、迁移、配置和冻结契约保持一致。按用户批准的累计有效证据策略，1197 个原通过用例加上七个整改通过用例，共 1204 个通过用例、12 个合理跳过；重复复测的参数分支只计一次。12 个跳过来自未指定离线清单的两项测试和未启用的十项历史重放或可选专项实验。

原始完整 Maven verify 的失败记录保留，整改后未再次执行完整 verify。Flyway V1～V23 迁移、M1 兼容性、正式装配、生产门禁及 OpenSpec Strict Validate 均有有效通过证据。70 条专项 Gold 离线校验通过，原 M1 20 条样本保持原样；真实模型语义评分及最终 116 条 Gold 冻结由 TR-09 承接。

原始日志及定向复测日志位于本地 `target/`，详细证据及整改过程见 [Change 任务记录](../../openspec/changes/add-knowledge-training/tasks.md)。

- `tr04c-acceptance-verify.log`
- `tr04c-acceptance-package.log`
- `tr04c-acceptance-failsafe.log`
- `tr04c-regression-fix-surefire.log`
- `tr04c-regression-fix-failsafe.log`

## 正式收尾

累计工程验收 PASS，五项历史 Finding 和七项回归问题均 CLOSED，无剩余阻塞。TR-04 具备生产开放资格，默认 `assistant.training.dynamic-enabled=false`，允许目标环境经授权显式启用。模型服务及 LOCAL 实际依赖仍须满足既有配置和授权守卫。

Task 4.1 正式完成，OpenSpec 进度 5/15。READY FOR TR-05 = YES，TR-05 实施待独立授权。Change 保持在办，当前功能分支按授权提交并推送，实际 SHA 以 Git 记录为准。
