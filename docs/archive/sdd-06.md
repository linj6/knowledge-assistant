# SDD-06 试点整改与最终工程验收

## SDD V1 交付

项目选用 OpenSpec 原生 `spec-driven`，以 Core Profile 向 Codex 交付项目级 Skills。仓库现有阶段记录从 SDD-02 开始，SDD-01 的选型结果可由初始化记录和现行配置核对。项目以 DIRECT / SPEC 分流，G1～G4 表达人工确认，CHANGE / GROUP / TASK 表达实施授权。统一 Code Review 同时覆盖 Spec Compliance 与工程质量。存量能力按真实改动补充 Baseline，经 Delta、Main Spec 同步和 Archive 留存已交付契约。[初始化](sdd-02.md) · [规范适配](sdd-03.md) · [审查集成](sdd-04.md) · [真实试点](sdd-05.md)

## SDD-PILOT-01 整改

首次 STANDARD 审查结论和候选 Blob 只在会话报告中。首次恢复无法独立证明候选连续性，任务 1.2 暂缓，进度保持 0/3。人工提供历史报告后，核对分支、HEAD 和两个 Blob，补录 Tasks，执行定向测试并复审。SDD-05 归档时按当轮人工确认的条件将 2.1 保留为未完成，移动时为 2/3，复核后为 3/3。归档 Tasks 中的 E、F 记录体现该项完成条件在试点中的不同口径，历史正文保留。

后续任务依赖本轮证据时，由具备写入授权的流程在本轮结束前使用 Tasks 或已有验收记录保存必要证据。未提交候选须有能核对实际内容的标识。只读审查输出交接所需证据，写入由授权流程负责。Checklist 在 G4 前完成，之后依次执行 G4、同步与 Archive、归档后增量复核和合并门禁判断。Tasks Rules 增加一条生命周期约束。已有 DIRECT / SPEC 分流、快速规划、按影响验证、证据复用及独立审查触发规则继续适用。[开发规范](../spec-development.md) · [审查规范](../code-review.md) · [项目配置](../../openspec/config.yaml)

## 整改验证

| 场景 | 适用规则与预期 | 实际结果 |
| --- | --- | --- |
| 正常交接 | Apply 恢复时从 Tasks 核对候选、任务、审查和授权 | 隔离样本由独立读取进程从 Tasks 恢复，候选哈希匹配 |
| 缺少交接证据 | 连续性缺口须单列，必需验证保持待完成 | 删除候选哈希后，隔离读取进程报告缺口 |
| 未提交候选变化 | 工作区标识变化须重新评估证据 | 保持样本 HEAD 标识，变更文件内容后核对报告缺口 |
| 独立只读审查 | 报告应持久化的证据，写入需授权 | 静态核对审查规范与 Skill，交接写入归实施或交接流程 |
| 正常归档 | Checklist 完成后进入 G4，再同步归档并复核 | 静态逐步核对无循环，原生归档能力另有 SDD-03 隔离运行证据 |
| 必需验证未执行 | 保持任务未完成，暂停归档 | 静态推演保留未勾选状态。原生提示允许继续时适用项目门禁 |
| 简单 DIRECT 修复 | 按现行契约与影响验证 | 静态推演无需 Change、完整交接报告或重复审查 |
| 简单 SPEC 功能 | 快速规划并统一确认，Apply 做必要自检 | 静态推演可合并 G1～G3，按授权范围实施 |

前 3 项为文件与哈希恢复模拟，未运行独立模型 Agent 会话。其余为静态规则核对与推演。AGENTS.md、项目规范、审查 Skill、配置与原生流程对照检查保留 QUICK / STANDARD / FULL、P0～P3 及原有外部操作权限。

## 完整候选 FULL 审查

目标为本地 `main`。共同祖先及本地 main 为 `8956109212a534bfd480413dd69dd2f620d3c161`，候选分支为 `feature/spec-driven-development`，HEAD 为 `04006556741fd1b24ac1cf24ae36fdb68a734359`。审查覆盖 c648411、4d0051b、b8bd36c、0400655 以及 SDD-06 未暂存和未跟踪交付文件。开始时工作区与暂存区干净。候选覆盖项目 Skills、集成标记、配置、工程文档、Trace Context 解析与测试、Main Spec 和历史记录。

确认 Finding 无。生成调用 USER 消息正文进入同一解析器，非空且无对象的 Evidence 进入既有 `invalid` 提示及元数据回退。混合数组顺序、明确空数组、旧快照可选字段、脱敏文本、截断优先级和改写历史行为有定向断言。Main Spec 保留同一 Requirement 和原六个场景，新增场景一致。SDD-05 的归档状态与交接证据可核对。[Main Spec](../../openspec/specs/trace-context/spec.md) · [归档任务](../../openspec/changes/archive/2026-12-13-reject-unusable-trace-context-evidence/tasks.md)

| 验证 | 实际结果 |
| --- | --- |
| OpenSpec | 2.4.1，Doctor 正常，原生 schema 可用，Core / Project，活动列表为空，Main Spec 严格校验 1/1，归档任务 3/3 |
| Codex | 0.175.0。新 App Server 的 skills/list 重新扫描发现 7 个仓库级 OpenSpec Skills 及 code-review，均启用，发现错误为空。另发现 7 个用户级同名 Skills |
| 配置 | 隔离项目实际收到 Proposal / Specs / Design / Tasks Rules 4 / 4 / 5 / 6 条及项目 Context。Tasks 收到新增生命周期规则，附注与 Checklist 共存，Apply 识别 1/2。临时项目已清理 |
| 前端 | Windows x64、Node v24.15.0，从 frontend 重跑 Trace 定向 7/7、全回归 12/12、类型检查和生产构建。Vite 依赖扫描在回归关闭阶段输出诊断，12 项断言均通过 |
| 历史证据 | 实现与测试 Blob 分别为 `a5932ef54823490683fe93a0269bbc7cc42d4cdb` 和 `4ad326c5497efe44f5186489de70093f5cf1c7df`，与 SDD-05 一致。沿用已获 G4 验收的提示静态证据，本轮复核组件调用链 |
| 后端与外部环境 | 完整分支无后端源码、Maven 依赖或应用配置差异，适用回归范围为前端与 OpenSpec。Maven、Docker、真实模型、百炼、MCP 及 AI 质量评估未执行 |
| 浏览器 | 运行态未验证，提示验收沿用 SDD-05 已确认的静态标准 |
| Git 与文档 | 完整差异、未跟踪交付、空白及 100 个相对链接和锚点检查通过。新增内容的常见密钥格式、机器路径和临时产物筛查未发现问题。官方 Skills 和标记与初始化提交一致，SDD-05 归档与 Main Spec 保持原样 |

## 阶段结论

单次真实试点已验证需求与设计留存、人工授权粒度、任务与验证证据关联、缺证阻塞、已交付规范同步与归档。试点首次恢复失败说明跨会话恢复依赖必要交接信息。工程门禁由项目参与者遵守，CLI 可检查 Artifact 和任务状态。真实业务样本目前只有一个，浏览器运行态及长期效率收益尚无充分验证。后续改进依据实际业务开发反馈。

**READY TO CLOSE SDD-06: YES**。人工验收已通过，验收人接受上述限制并授权提交、推送功能分支及 fast-forward 合并 main。

**READY TO MERGE SDD: YES**。人工验收与必需工程验证均满足。收尾增量仅记录验收与授权状态，原有工程证据继续适用。Vite 诊断发生在回归关闭阶段，回归 12/12 通过，独立的生产构建已成功。合并前须核对最终提交与已验收候选一致，并确认远端基线未变。
