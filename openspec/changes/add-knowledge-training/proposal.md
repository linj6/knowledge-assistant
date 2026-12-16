## Why

用户需要跨会话检验自己对专题知识的理解，发现薄弱点，并依据实际训练证据判断掌握程度。

## What Changes

- 新增 GENERAL 和 LOCAL 专项训练、可编辑与确认的版本化计划、交互式训练、暂停恢复、历史查询与复训。
- 新增适应性出题、评估、掌握更新、历史评估纠正及报告和 Markdown 导出。
- 新增有限异步执行、持久恢复、取消、累计预算和诊断。只读接入 Memory V2。
- MVP 排除 WEB/HYBRID、自动研究、独立题库与错题本、模拟面试、在线判题、自动复习、跨任务画像和规划、Memory 自动写入、GitHub 写回、语音、PDF/Word 和通用 Agent 或 Evaluation 平台。

## Capabilities

### New Capabilities

- `knowledge-training`：任务、计划及版本、训练交互、来源控制、历史和工作台。
- `training-assessment`：评价、掌握、薄弱点、纠正与报告。
- `training-execution`：执行一致性、恢复、取消、预算和诊断。

### Modified Capabilities

无。

## Impact

新增 Training 模块、八张业务表及 Vue 工作台。增量衔接知识库删除协调、检索、发布快照、Memory V2、现有 API 与诊断基础设施。已确认的 L1/L2 和 D1～D4 约束本 Change；精确 DDL、预算参数及真实验收准备按任务落实。P6-SPEC-01D 人工批准规划。G1、G2、G3 为 APPROVED，G4 为 NOT STARTED。实施授权需单独取得。
