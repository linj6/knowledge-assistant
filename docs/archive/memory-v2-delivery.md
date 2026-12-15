# Memory V2 最终交付

## G4 人工裁决

2026-12-15，用户认可 MEM-04E FULL Code Review、规范复核和最终工程验收，正式批准 `enhance-memory-recall` 交付，授权主规格同步、归档、提交、推送和 fast-forward 合并。验收基线为 `bd38fa3664ccffca9ba39816fee7ac1906b67217`，任务完成 15/15，FULL Code Review 为 PASSED，剩余阻塞性 Finding 为零。[MEM-04E](mem-04e-final-review.md)

G4 DELIVERY: APPROVED WITH ACCEPTED LIMITATIONS。人工接受以下交付限制，原始实验结果、指标定义和验收门槛继续有效。

1. D8 召回质量门禁为 FAILED。Required Recall 为 66.67%，业务 Macro F1 为 91.67%，比 V1 下降 8.33 个百分点。
2. D8 回答质量门禁为 FAILED。
3. 最终回答的 M17、M27 存在 Evidence 内容支持缺口。
4. 真实端到端性能和浏览器页面操作未完整验证。
5. 独立 JAR HTTP 启动和目标代理时延未验证。
6. V20 升级前备份未能核实。
7. 实际模型计费未核实。累计 Embedding 45 次、Chat 24 次。
8. 旧应用无法写入 V20 Schema。回退须配对恢复旧应用和升级前数据库备份，并评估升级后写入保全。

生产召回保留 S3 / 0.60（含边界）。[召回评估](../../evaluation/memory-v2/mem-04b-report.md) · [回答评估](../../evaluation/memory-v2/mem-04c-report.md)

## 已交付能力

Memory V2 提供账号隔离的手动记忆管理、主题语义状态、单条恢复和有限批量补齐。多轮问答按规则选择全局记忆，主题优先按语义召回，语义不可用时按原问题匹配关键词。召回与生成均应用预算，成功且可回答的轮次保存实际注入快照。V20 保留原条目和历史快照，将已有账号记忆总开关重置为关闭，主题初始化为待生成。迁移和重新启用均由用户按需补齐向量。[核心功能](../core-features.md#长期记忆) · [架构](../architecture.md#长期记忆)

## 验证与规范归档

沿用 MEM-04D Maven verify（Surefire 786 项、Failsafe 66 项）、前端测试 13 项、类型检查、构建和原开发环境功能验收，以及 MEM-04E FULL 审查。G4 收尾以严格 OpenSpec 校验、主规格语义对照、归档完整性、冻结证据和差异复核为范围。新增真实模型调用为零，未重跑全量回归、重复实验或追加性能验证。[MEM-04D](mem-04d-engineering.md) · [MEM-04E](mem-04e-final-review.md)

主规格同步五项既有 Requirement 并新增主题向量生命周期与恢复，保留记忆类型与保存约束及实际注入快照。归档保存原有规划、Delta 和任务证据。[主规格](../../openspec/specs/long-term-memory/spec.md) · [已归档 Change](../../openspec/changes/archive/2026-12-15-enhance-memory-recall/)
