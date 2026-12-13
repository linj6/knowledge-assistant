# SDD-03 OpenSpec 项目级规范适配

## 基线与交付

分支为 `feature/spec-driven-development`，基线为 `c6484118699eb36f55c79ccc2474b48dd4f8c0ea`，开始时工作区干净。验证使用 OpenSpec 2.4.1、Codex CLI 0.175.0、原生 `spec-driven`、Core Profile 和 Project Skills Scope。

- SDD-03A 建立项目级开发、授权和验收规范。[开发规范](../spec-development.md)
- SDD-03B 配置项目 Context 和四类 Artifact Rules。[项目配置](../../openspec/config.yaml)
- SDD-03C 在全局开发指引中加入工作流入口、权限边界和 SPEC 报告字段。[AGENTS.md](../../AGENTS.md)
- SDD-03D 完成 CLI 与原生格式验证，本页记录阶段结果。

已确认的 L1～L7 决策落实为 DIRECT / SPEC 分流、原生 Artifact 和分层规划、G1～G4 人工确认、按 Change／任务组／任务授权实施、原生 Checklist 与跨会话恢复、按影响修订规划、交付后同步归档、历史能力增量建规，以及官方工具版本和文档维护约定。

## 验证结果

- 仓库的 Version、Doctor、Schema 与 Project List 检查通过。活动 Change 与 Main Spec 列表均为空。`openspec config list --json` 显示 `core`。
- 在独立临时项目复制实际配置并创建测试 Change。四次 `openspec instructions <artifact> --change <name> --json` 返回完整 Context，逐条比对通过。Proposal、Specs、Design、Tasks 分别收到 4、4、5、5 条对应 Rules。
- 中文 Requirement 和 Scenario 保留标准关键字。带规划确认附注的 Proposal 和带实施、验证、交接附注的 Tasks 可与原生 Artifact 共存。Status 从 Proposal 就绪变为四类产物均完成。Apply Instructions 识别任务状态从 0/1 变为 1/1。规划附注保留 PENDING 时 CLI 仍可报告产物完成，项目人工门禁由工作流参与者遵守。
- `openspec validate --all --strict --no-interactive --json` 校验 Main Spec Baseline 与包含 ADDED、MODIFIED 的 Change，最终 2/2 通过。初次样本的 Purpose 少于 50 字符，严格模式将该警告计为失败，补充实际覆盖范围后通过。
- 隔离样本的 `openspec archive <name> --json --yes` 合入一条新增和一条修改，保留未变更的原 Requirement，归档目录存在，活动列表为空。归档后的严格 Main Spec 校验及归档任务校验各 1/1 通过。更新规格时 CLI 要求非交互显式确认。项目日常采用 Archive Skill，其同步步骤由 Agent 执行。
- 工程检查覆盖完整变更、相对链接、锚点和空白。仓库级 OpenSpec Skills、references、目标标记、Code Review 规则和 Skill 与基线一致。临时验证项目已清理。

## 验证边界与后续

本次验证 CLI 解析、指令注入、静态格式和确定性归档。实际 Agent 遵从人工门禁、Propose、Apply、Agent 同步及跨会话恢复留待 SDD-05 验证。同名用户级与仓库级 Skills 的加载路径仍须在运行时核对。SDD-04 负责 Code Review 集成。

本次交付为文档与开发工具配置，未执行 Maven、真实模型评估、供应商调用或 Docker。交付等待人工验收及 Git 收尾授权。
