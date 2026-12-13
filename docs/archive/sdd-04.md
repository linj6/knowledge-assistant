# SDD-04 OpenSpec 与 Code Review 集成

## 基线与交付

分支为 `feature/spec-driven-development`，基线为 `4d0051bbb9f47941c8993831175d580181b7b770`，初始工作区干净。沿用 OpenSpec 2.4.1、项目级 Core Profile 和原生 `spec-driven`。实施依据为已获人工确认的 L1～L5 共 55 项决策。

- L1 沿用统一 Code Review、现有触发与审查模式。Validate 校验结构，审查核对实际工程质量与规范语义。
- L2 按授权范围和实际影响执行六个维度的规范符合性审查，保护相关 Main Spec 和已交付契约。
- L3 使用原生名称轻量追溯，按场景核实证据，分别判断确认缺陷、验证缺口、潜在风险及规范冲突。
- L4 分别判断任务关闭、Change 归档和候选合并，归档后按最终候选复核并复用有效证据。
- L5 保持 Skill 五步执行流程、只读与独立整改授权，以文档一致性检查和场景推演验收本阶段。

| 阶段 | 交付 |
| --- | --- |
| A | [审查规范](../code-review.md)扩展职责、范围、六个维度、证据与门禁，更新统一报告。 |
| B | [Code Review Skill](../../.agents/skills/code-review/SKILL.md)在现有五步中加载相关规范、追踪行为、核对证据及报告门禁。 |
| C | [开发规范](../spec-development.md)补充 Apply 自检与归档前后衔接，由审查规范提供审查方法。 |
| D | 本文记录推演与工程检查，[归档索引](README.md)提供入口。 |

## 场景推演

以下结果来自对最终文档及 Skill 的静态推演，覆盖场景中的审查决策。实际 Agent 执行留待 SDD-05。

| 输入与审查范围 | 适用规则 | 预期 | 实际推演 | 冲突、歧义或缺失 | 结果 |
| --- | --- | --- | --- | --- | --- |
| 1. DIRECT 普通局部修复，无 Change | [范围与影响分析](../code-review.md#范围与影响分析)、Skill 第 1～3 步 | 工程审查照常进行，保护相关 Main Spec | 按局部影响选模式，检查直接调用者及适用契约。无 Spec 则使用现行实现和工程资料，Archive 门禁不适用。 | 无 | PASS |
| 2. 当前应交付的必需 Requirement 缺少实现 | [Requirement Coverage](../code-review.md#requirement-coverage)、[Finding](../code-review.md#finding-证据与严重等级)、Skill 第 3～5 步 | 形成有证据的 Finding，按影响定级并阻塞适用交付 | 从实际入口定位缺失的业务路径，关联 Requirement 和影响。受影响场景记 MISSING，适用门禁据当前必需交付缺失判 NO。 | 无 | PASS |
| 3. SPEC 仅授权后端 Group，前端尚未授权 | [Task Integrity](../code-review.md#task-integrity)、Skill 第 1、4 步 | 后续前端无需在本轮交付，已有契约回归仍需检查 | 将后续前端排除出当前完成条件，沿后端契约核对既有调用方。当前变更造成的回归仍可形成 Finding。 | 无 | PASS |
| 4. 已实现必需场景，必需测试未执行且无等效证据 | [Scenario Coverage](../code-review.md#scenario-coverage)、[验证证据](../code-review.md#需求追溯与验证证据)、Skill 第 5 步 | 记录验证缺口并阻塞，不赋 P 级 | 场景记 UNVERIFIED，测试记未执行，列出缺口和解除条件，适用门禁为 NO。 | 无 | PASS |
| 5. 私有方法结构与 Design 示例不同 | [Design Consistency](../code-review.md#design-consistency)、Skill 第 3～4 步 | 关键设计与契约等价时无 Finding | 沿入口核对关键设计和可观察行为后，确认该局部实现差异允许。 | 无 | PASS |
| 6. 新功能破坏 Delta 未修改的 Main Spec 契约 | [Spec Consistency](../code-review.md#spec-consistency)、[Finding](../code-review.md#finding-证据与严重等级)、Skill 第 3～4 步 | 有证据的回归 Finding，按实际影响定级 | 结合未变更条目及实际调用路径确定根因，规范违反和工程回归合并报告。 | 无 | PASS |
| 7. 已确认需求与关键设计实质冲突 | [Finding](../code-review.md#finding-证据与严重等级)、[修订规划](../spec-development.md#修订规划)、Skill 第 4～5 步 | 记录冲突并请求人工决策，暂停受影响结论 | 列出冲突条目与影响。预期行为无法确定时阻塞受影响交付，审查保持只读。 | 无 | PASS |
| 8. 归档前 FULL 已完成，归档后仅同步规范和归档，代码、测试、Prompt、配置均无相关变更 | [归档前后复核](../code-review.md#归档前审查与归档后复核)、Skill 第 1、5 步 | 复用适用证据，核对归档及完整最终候选 | 核对证据条件、Main Spec 与原 Requirement、Archived Change、活动状态及完整候选 diff。沿用仍有效的工程证据，补充归档差异复核，合并结论覆盖整个候选。 | 无 | PASS |

## 工程检查与验证边界

- 逐条对照现行规范、Skill 和 AGENTS.md。工程审查规范定义审查方法，开发规范定义归档流程与 G4，Skill 执行审查步骤，交叉引用各有明确用途。沿用 QUICK / STANDARD / FULL、P0～P3 和原有触发、证据、只读、整改及外部操作授权。三个交付门禁分别核对。
- 完整差异、相对链接与锚点、空白检查覆盖上述五个文件。官方 OpenSpec Skills、项目配置、AGENTS.md、业务与测试源码、依赖及应用配置与基线一致。交付无临时 Change、实验产物、敏感信息或机器专属路径。
- 本次交付为规则与 Skill 文档，未运行 Maven、业务 OpenSpec Validate 或 Archive、真实模型或 MCP 调用、Docker。没有业务候选可供本阶段运行时验证。
- SDD-05 应验证实际 Codex 会话加载项目级 Skill、基于真实 Change 执行统一审查、遵从授权门禁、复用证据及跨会话恢复。同名用户级 Skill 仍可能影响加载路径，应核对实际来源。

本阶段交付等待人工验收及 Git 收尾授权。
