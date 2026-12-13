# SDD-05 存量 Trace 规范驱动开发试点

## 需求与规划

选用生成请求上下文快照的 Evidence 分类验证存量能力的规范驱动开发流程。基于既有解析器、组件调用链及测试建立 trace-context Baseline，记录原 Requirement 和六个场景。Proposal 限定到生成请求快照，Delta 新增 Evidence 全部不可用场景，Design 复用对象筛选和现有提示，Tasks 约定七组断言与分阶段验证。G3 人工确认规划，以 TASK 粒度依次授权实现、验证及归档前审查。业务改动限于前端解析器和定向测试。

## 审查与工程验证

首次 STANDARD 审查无确认 Finding。定向测试按试点计划暂缓，场景标为 UNVERIFIED，任务保持 0/3。首次跨会话恢复无法独立确认候选连续性，暂缓测试。人工提供原报告后补录分支、HEAD 与两个 Blob，核对同一候选后执行测试，STANDARD 复审无确认 Finding，关闭 1.1 和 1.2。

Windows x64、Node v24.15.0 下定向测试 7/7。归档前 FULL Review 无确认 Finding 或必需验证缺口。前端回归从 frontend 运行 12/12，类型检查和构建通过。首次从仓库根目录运行全集有一项 Vite SSR 路径解析失败，从 frontend 重跑通过，伴随 Vite 关闭时依赖扫描诊断。组件提示依据已确认标准通过静态调用链验证，浏览器运行态未验证。本地证据覆盖解析契约及改写历史回归，试点未运行后端回归、Docker、真实模型或 AI 质量评估。

## G4 与归档

2026-12-13 用户确认 G4 并授权同步、归档和复核。归档前核对候选连续性，OpenSpec 2.4.1 严格校验通过 Change 和 Main Spec 两项。本轮按归档及复核均完成的条件处理 2.1，移动时保持 2/3。

原生 Archive Skill 将已验收场景同步至 Main Spec，保留 Requirement 和原六个场景。归档后复核 Main Spec、四类 Artifact 和元数据、活动列表、严格 Validate、完整 Git 差异和候选 Blob。活动列表为空，Main Spec 严格校验与归档任务检查通过，任务 3/3，既有工程证据继续适用。

[最终 Main Spec](../../openspec/specs/trace-context/spec.md) · [归档任务及候选证据](../../openspec/changes/archive/2026-12-13-reject-unusable-trace-context-evidence/tasks.md)

## 实践结果与 SDD-PILOT-01

Baseline 和 Delta 为兼容性审查提供了可逐项对照的行为契约。分轮授权让实现、验证及人工交付各自有明确完成条件，也增加了规划、人工交接及归档复核成本。此次单场景改动的本地证据无法衡量浏览器体验或 AI 质量。

首次 STANDARD 报告和候选标识仅存在于会话报告，导致首次恢复失败。人工补证后通过 Blob 核对恢复连续性，随后将候选、执行命令、验证缺口和门禁结论写入 Tasks。建议 SDD-06 评估是否将跨会话必要交接证据持久化提升为明确要求。
