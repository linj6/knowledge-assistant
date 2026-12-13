# OpenSpec 项目开发规范

## 职责与依据

| 入口 | 职责 |
| --- | --- |
| [AGENTS.md](../AGENTS.md) | 全局开发约束、权限与工作流入口 |
| [openspec/config.yaml](../openspec/config.yaml) | 项目上下文和 Artifact 生成规则 |
| 本文 | 项目级 SDD 流程、授权与验收规范 |
| [openspec/specs/](../openspec/specs/) | 已交付能力的行为规范 |
| [openspec/changes/](../openspec/changes/) | 活动变更的需求、设计及任务 |
| [openspec/changes/archive/](../openspec/changes/archive/) | 已完成的功能变更历史 |
| [架构](architecture.md)与[核心功能](core-features.md) | 分别说明整体架构和产品功能 |
| [研发文档归档](archive/README.md) | 技术预研、实验、工程验收和历史记录 |
| [Code Review Skill](../.agents/skills/code-review/SKILL.md) | 依据[工程审查规范](code-review.md)执行独立审查 |

已确认的 Spec 定义预期行为。源码、配置和 Flyway 定义实际实现。测试、[Evaluation](evaluation.md) 与人工验收提供验证证据。发现冲突先报告证据和影响，禁止擅自修改需求或降低验收标准。

## 开发模式

- **DIRECT** 适用于简单 Bug 修复、文档修改、局部样式调整、明确契约下的实现缺陷修复及行为不变的局部重构。发现需要改变现有业务契约时，转入 SPEC。
- **SPEC** 适用于新功能、重要行为变更、跨模块开发、关键架构、API、数据协议、状态机调整，以及复杂 AI Workflow、Agent、Tool Calling 开发。

开发模式与独立审查的 QUICK、STANDARD、FULL 模式分别判断。

## 探索与规划

可在 ChatGPT 或 Codex 探索需求。将讨论结论带入项目 Artifact，并注明待确认内容。项目使用原生 `spec-driven` Schema。Change 名称以 kebab-case 表达实际变更目标，阶段编号可省略。

| 原生 Skill | 用途 |
| --- | --- |
| `openspec` | 查阅项目状态和工作流 |
| `openspec-explore` | 探索需求、现状和方案 |
| `openspec-propose` | 创建 Proposal、Specs、Design、Tasks |
| `openspec-update-change` | 修订现有规划 |
| `openspec-apply-change` | 实施授权范围内的任务 |
| `openspec-sync-specs` | 将 Delta 合入 Main Spec |
| `openspec-archive-change` | 验收后同步并归档 |

Explore 默认只读，业务代码编辑、技术预研执行和真实供应商调用分别遵守适用授权。需求明确时可直接 Propose。简单功能可一次生成四类 Artifact 并统一确认。复杂功能依次开展需求讨论与确认、技术设计与关键设计确认、实施计划与最终规划确认。

## 人工确认

| 门禁 | 确认内容 |
| --- | --- |
| G1 | 需求及范围 |
| G2 | 关键设计及取舍 |
| G3 | 规划，以及本轮实施授权 |
| G4 | 交付验收，以及规范同步和归档授权 |

简单功能可合并 G1～G3，复杂功能按需分别确认。全部 SPEC 实施须满足 G3，归档须满足 G4。规划确认与实施授权分别核对，后者可以只覆盖部分任务。CLI 的 Artifact Complete 表示规划产物完成情况。人工门禁是项目约定，由用户明确确认。

在 `proposal.md` 附加简短的规划确认记录，注明状态、范围、日期和必要限制。初始状态可用 `PENDING`。用户明确确认后才记录 `APPROVED`。实质性需求或关键设计变化使受影响的确认失效，恢复待确认状态并重新确认。

## Apply 与恢复

| 粒度 | 本轮范围 |
| --- | --- |
| CHANGE | 整个 Change 的全部剩余任务 |
| GROUP | 指定任务组 |
| TASK | 指定任务 |

粒度通过用户指令和项目约定表达。Apply 前检查 Git 基线和工作区、规划确认、本轮授权、前置任务和依赖、源码与任务状态、对应 Spec、Design 和验收条件。范围不清时先确认。完成当前授权范围即停止，后续任务和 Git 操作需要相应授权。Apply 执行必要的 Spec 自检，核对授权范围内的实现、验收场景、任务状态与验证证据。独立 Code Review 沿用现有触发规则，由[工程审查规范](code-review.md#spec-compliance)统一定义 Spec Compliance。不额外启用 OpenSpec Verify Skill。审查发现的问题需要独立整改授权。

保留 Markdown Checklist。`- [ ]` 表示完成条件尚未满足，`- [x]` 表示已满足任务定义的完成条件。验证未执行时如实记录。执行中、阻塞、等待验证等以普通文字补充。沿用原生 Artifact 补记必要证据。

后续任务依赖本轮实现状态、审查结论、候选标识或验证证据时，须在本轮结束前由具备写入授权的实施或交接流程，将必要信息写入当前 Change 的 `tasks.md` 或已有适用工程验收记录。记录 Change、Task / Group 与授权范围、分支和 HEAD、实际变更、已完成内容及任务状态、候选标识、已执行验证及结果、未执行的必需验证、审查结论与 Finding、验证缺口、阻塞及剩余风险、下一任务及其前置条件。人工补录须注明来源。

按需使用 Commit SHA、相关文件 Git Blob、内容哈希或其他可核验标识。后续须核对同一未提交候选时，另存足以识别相关工作区内容的标识。记录足以独立恢复即可，普通任务无需逐文件记录 Blob 或编写完整交接报告。

新会话读取 Proposal、Specs、Design、Tasks，并核对 Git、源码和验证证据。发现任务状态与实现不一致或候选连续性无法证明时，报告影响及验证缺口。候选变化时重新评估证据适用性，缺少有效必需证据时保持任务未完成。完成报告补充 Change 名称、授权范围、任务状态、规范一致性与下一建议任务。复杂 Change 可按任务组组织提交，Git 操作仍须获得相应授权。

## 修订规划

授权范围内可处理局部实现细节、语义不变的文字补充和验收标准不变的测试补充。功能需求、关键技术方案、API、数据协议、验收标准或范围发生实质变化时，先取得人工确认，再用 `openspec-update-change` 修订规划。复查受影响的已完成任务及证据，必要时取消勾选，仅重做受影响的任务和验证。

## Delta、同步与归档

使用当前版本支持的原生 `ADDED`、`MODIFIED`、`REMOVED`、`RENAMED` 段。MODIFIED 写出修改后的完整 Requirement，并保留仍有效的 Scenario。同一 Change 完成实施、验证和人工验收后，默认经 Archive Skill 完成必要的同步与归档。独立 Sync 仅在特殊场景获明确授权时使用。Main Spec 只接收已交付行为。

归档前完成完整 Change 的规范符合性检查及适用工程审查，具体方法见[工程审查规范](code-review.md#归档前审查与归档后复核)。OpenSpec Validate 仅负责适用的结构、格式及工具规则校验。Checklist 覆盖功能实施、必需自动化测试与 Evaluation、适用工程审查及归档前验证和交付准备。G4、Main Spec 同步、Archive、归档后增量复核和 Git 合并属于生命周期流程。

先完成实施和归档前验证，确认 Checklist 全部满足完成条件，再完成 G4 人工验收并取得同步及归档授权。随后同步 Main Spec、执行 Archive、完成必需的归档后增量复核，最后判断 Git 合并门禁。必需验证缺失时保留未完成状态并暂停归档。 原生 Archive 提示可确认继续时，项目仍须满足上述归档条件。归档条件如下。

- 规划已确认，必需任务已完成，Spec 与实际实现一致。
- OpenSpec Validate 通过，适用自动化测试通过，必需 AI 质量评估已完成。
- 满足现有 Code Review 要求，必需人工验收已通过。
- 已知限制及剩余风险已记录，已获得同步与归档授权。

全部满足时报告 `READY TO ARCHIVE: YES`，否则报告 `READY TO ARCHIVE: NO` 并说明缺项。任务关闭依据任务完成条件，Change 归档依据 G4 和上述清单，Git 合并依据工程审查门禁及合并授权。

归档后对最终候选执行增量复核，核对 Main Spec 增量、原有 Requirement、Archived Change、活动变更列表、Validate 结果及完整 Git Diff。按[工程审查规范](code-review.md#归档前审查与归档后复核)复用仍然适用的审查和验证证据。最终合并候选须保持代码、测试、Main Spec 和归档一致。

## 多 Change、暂停与取消

默认同时实施一个主要 Change，其他 Change 可探索或规划。不同 Capability 可以并行。同一 Capability 的不同 Requirement 须分析依赖。同一 Requirement 默认串行。主规格已变化或有语义冲突时复核 Delta，必要时暂停同步并取得人工确认。

暂停或延期时记录状态与阻塞原因。放弃或未交付的功能留在 Main Spec 之外。撤销实施代码或删除、清理 Change 须获授权。协调使用现有 Artifact、Git 和人工确认。

## 历史能力的增量规范

按真实变更逐步覆盖 P1～P5 的历史行为。Capability 按稳定业务能力划分，可长期保留部分覆盖。新增功能用 ADDED，变更已有主规格的行为用 MODIFIED。历史行为缺少主规格时，按需先建立 Baseline，再创建对应 Delta。

Baseline 使用原生 Main Spec 格式，明确覆盖范围，依据源码、配置、Flyway、测试和有效文档核实，经人工确认和规范校验。历史缺陷、偶然模型输出、未经验证的供应商能力及未来需求均排除在已确认契约之外。核心能力专项补齐按实际需要安排。

## 工具版本与维护

OpenSpec CLI 固定使用已验证版本 2.4.1。Codex CLI 0.175.0 为已验证兼容版本。

```powershell
npm install -g @fission-ai/openspec@2.4.1
```

Git 跟踪仓库级 Skills、references、集成目标标记、项目配置、Main Specs、Active Changes 和 Archived Changes。用户级 Skills、CLI 安装目录及临时验证文件留在仓库外。保留用户级同名 Skills，仓库级文件作为项目验证基准。初始化、升级和异常时核对实际加载路径与同名文件差异。

升级前检查发行说明并确认目标及影响，再用官方机制刷新项目文件。保护配置、历史规范、任务状态、AGENTS.md 和 Code Review Skill。按影响验证 CLI、Schema、Instructions、Skills、原生工作流和项目门禁。失败时使用已验证 CLI 版本与 Git 回退升级变更，保护用户工作区。版本维护使用官方安装与更新机制。

## 文档维护

OpenSpec Archive 保存功能变更历史。技术预研、专项实验和必要工程验收证据存入 `docs/archive/`。普通功能以 Artifact 和 Archive 留存变更依据。按实际影响更新架构及功能文档，历史归档保留当时记录。
