# Design

## Context

`TraceContext.vue` 将生成调用的用户消息正文传给 `readContextSnapshot`，并按其状态决定是否展示快照中的正文及解析提示。现有解析先校验根对象，再用 `isEntry` 筛选数组条目。

## Goals / Non-Goals

在解析边界区分明确为空和全部不可用的 Evidence。保留既有的对象判定、状态优先级、可选字段兼容和组件渲染逻辑。

## Decisions

- 对通过根对象校验的快照复用 `isEntry` 过滤 Evidence 一次，仅在原数组非空且结果为空时返回 `invalid`。在解析器统一分类可以直接复用现有界面提示。按字段重新定义有效 Evidence 会扩大已有兼容性契约。
- 用现有 Node 定向测试覆盖七组场景，并静态追踪组件的 `invalid` 提示。先审查证据缺失，再执行测试并跨会话复审，具体顺序见 Tasks。

## Risks / Trade-offs

历史快照的 Evidence 若全部不可用，将显示现有解析失败提示。已组装 Evidence 元数据仍由组件现有回退路径展示。混合数组的条目顺序和旧快照行为由定向断言保护。
