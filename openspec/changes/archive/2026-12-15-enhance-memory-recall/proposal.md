# Proposal

## Why

V1 的字面匹配会漏掉同义表达和多轮指代，全局规则也可能占用无关上下文。Memory V2 为 Conversation 增加主题语义召回，在保留显式管理、证据边界和实际注入快照的基础上，为后续 P6 复用准备稳定接口。

## What Changes

- 全局记忆仍按确定性规则召回，主题记忆使用语义检索及有限关键词降级，允许空主题结果。
- 扩展记忆管理以显示语义状态和支持单条恢复、有限批量补齐。业务写入与生成结果分别反馈。
- **BREAKING** 升级时关闭原有账号 Memory 总开关，保留条目及历史快照。用户阅读更新后的 Chat 和 Embedding 数据使用说明后主动开启。
- 对比 V1/V2 召回与回答质量，完成工程及浏览器验收。
- 范围限于手动记忆和 Conversation。排除单轮变更、P6、自动记忆和用户画像、独立 Agent 或通用框架、ANN/ES/Rerank/RRF、多模型与独立密钥、后台任务系统、完整管理控制台及会话或轮次开关。

## Capabilities

### New Capabilities

无。

### Modified Capabilities

- `long-term-memory`：升级主题召回、预算、向量生命周期、管理接口和模型数据使用边界。

## Impact

涉及 `user_memory` 的新增迁移、Memory 管理 API 与页面、共享 Embedding、Conversation、受限诊断及 Evaluation。沿用 PostgreSQL/pgvector 和现有模型配置。验证覆盖账号隔离、迁移、降级、取消及历史快照。

## 规划确认记录

| 项目 | 状态 | 范围与日期 |
| --- | --- | --- |
| G1 | APPROVED | Memory V2 产品需求及范围。2026-12-14 在 MEM-01E2 授权中重申，原确认日期未提供。 |
| G2 | APPROVED | D1～D9 和 F01～F08。2026-12-14 重申，原确认日期未提供。 |
| Memory V1 Baseline | APPROVED | MEM-01E1 的 7 条 Requirement、13 个 Scenario。2026-12-14 重申。 |
| G3 规划 | APPROVED | 2026-12-14 人工确认 OpenSpec Artifact 和 MEM-02～MEM-04 实施计划。MEM-01E3 审查及整改验收通过，FND-01～FND-03 全部 CLOSED。 |
| 实施授权 | NOT GRANTED | 2026-12-14 仅授权更新规划确认记录和提交六个规划文件至本地 Git。MEM-02A 及后续实施须另行授权。 |
| 真实模型调用授权 | NOT GRANTED | 2026-12-14 确认本轮无真实模型调用授权。LIVE 前另行确认范围和预算，浏览器 LIVE 单独核算。 |

## G4 人工验收

2026-12-15，用户正式批准交付并授权规范同步、归档及 Git 合并。两项 D8 质量门禁仍为 FAILED，已接受的限制详见 [Memory V2 最终交付](../../../../docs/archive/memory-v2-delivery.md#g4-人工裁决)。
