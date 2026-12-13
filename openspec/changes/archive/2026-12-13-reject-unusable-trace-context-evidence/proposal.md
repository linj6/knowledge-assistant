# Proposal

## Why

生成请求快照的 Evidence 数组非空但没有可用对象时，当前解析结果与明确空数组相同，界面会省略解析失败提示。区分两种输入可以让用户识别不可用的快照。

## What Changes

- 非空 Evidence 数组经现有对象判定过滤后为空时，生成请求快照返回 `invalid`。
- 保留有效对象、明确空数组及旧快照的可选字段兼容。复用现有界面提示。

## Capabilities

### New Capabilities

### Modified Capabilities

- `trace-context`：在同步建立的现行行为 Baseline 上补充无法使用的 Evidence 分类。

## Impact

实现范围为 `frontend/src/trace-context.ts` 和 `frontend/tests/trace-context.test.mjs`。复用 `TraceContext.vue` 的现有状态处理。范围限于生成请求快照，不涉及改写历史、后端接口、存储或依赖。

## 规划确认

2026-12-13。G3 规划确认为 APPROVED。用户已人工确认 Baseline、Proposal、Delta Spec、Design 和 Tasks。

本轮实施授权为 APPROVED，粒度为 TASK，仅覆盖 SDD-05C 的任务 1.1，包括实现、七组断言和首次 STANDARD 缺证审查。定向测试及补证复审属于任务 1.2。归档需另行取得 G4 授权。
