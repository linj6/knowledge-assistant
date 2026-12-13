# SDD-02 OpenSpec 初始化与 Codex 集成验收

## 基线与初始化

在 `feature/spec-driven-development` 分支上执行初始化。初始 HEAD 与本地 `main` 均为 `8956109212a534bfd480413dd69dd2f620d3c161`。工具版本为 OpenSpec 2.4.1 和 Codex CLI 0.175.0。

```powershell
openspec init --tools codex --scope project
```

使用默认 Core Profile，仅为 Codex 生成项目级集成。此次初始化生成 14 个文件。

| 路径 | 用途 |
| --- | --- |
| [openspec/config.yaml](../../openspec/config.yaml) | 选择 `spec-driven` 工作流，设置 `skillsScope: project` |
| `openspec/specs/.gitkeep` | 保留主规格目录 |
| `openspec/changes/archive/.gitkeep` | 保留已完成变更的归档目录 |
| `.agents/skills/.openspec-target` | 标记集成目标 `codex` |
| `.agents/skills/openspec*/SKILL.md` | 下表所列的 7 个工作流入口 |
| `.agents/skills/openspec/references/` | `answers.md`、`project-config.md` 和 `where-things-stand.md`，提供操作、项目配置和状态查询指引 |

## Codex Skills

在 Codex CLI 中使用 `$<skill-name>` 显式调用。

| 调用 | 职责 |
| --- | --- |
| [`$openspec`](../../.agents/skills/openspec/SKILL.md) | 查询项目状态、查看配置指引和选择工作流 |
| [`$openspec-explore`](../../.agents/skills/openspec-explore/SKILL.md) | 探索问题、需求和设计取舍 |
| [`$openspec-propose`](../../.agents/skills/openspec-propose/SKILL.md) | 生成提案、规格增量、设计和任务 |
| [`$openspec-update-change`](../../.agents/skills/openspec-update-change/SKILL.md) | 修订已有变更的规划文件 |
| [`$openspec-apply-change`](../../.agents/skills/openspec-apply-change/SKILL.md) | 按变更任务实施并记录进度 |
| [`$openspec-sync-specs`](../../.agents/skills/openspec-sync-specs/SKILL.md) | 将规格增量同步到主规格 |
| [`$openspec-archive-change`](../../.agents/skills/openspec-archive-change/SKILL.md) | 归档已完成的变更 |

## 验证结果

- `openspec list --json` 和 `openspec list --specs --json` 均识别当前仓库，变更和规格列表为空。`openspec doctor` 确认项目根目录正常，`openspec schemas` 列出 `spec-driven` 工作流。`openspec validate --all` 返回无可校验条目。
- 新启动的本地 Codex App Server 通过 `skills/list` 强制重新扫描。7 个 OpenSpec Skills 和既有 `code-review` 均以仓库级技能发现并启用，发现错误列表为空。
- 人工验收通过。验收人在新的 Codex CLI 会话中成功调用 `$openspec`，并确认其正确识别项目状态。

## 限制与后续

运行时同时发现 7 个用户级同名技能。验收时用户级与仓库级技能文件逐一比对一致。若以后两处独立更新，按名称选择技能时可能使用不同版本的指引，排查时应核对实际技能路径与文件内容。

本次覆盖初始化、CLI 项目识别、技能发现和 `$openspec` 的人工调用。项目仍为空规格和空变更，业务变更的提案、实施、校验和归档留待后续任务验证。SDD-03 尚未开始。

现有 [AGENTS.md](../../AGENTS.md) 和 [Code Review 工程规范](../code-review.md) 继续适用。本次变更限于开发工具和验收文档，未运行 Maven 测试、Docker、百炼或 MCP 服务。
