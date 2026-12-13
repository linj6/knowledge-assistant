# Trace Context

## Purpose

规范前端 Trace 上下文页签如何识别生成请求快照及提取可展示的对象条目，覆盖历史快照的可选字段兼容以及正文不可用时的状态区分。

## Requirements

### Requirement: 生成请求上下文快照分类

Trace 上下文 SHALL 区分可用、缺失、截断和无效的生成请求正文快照。可用快照须包含字符串问题和 Evidence 数组，并保留可用的对象条目与快照中的文本。

#### Scenario: 可用快照
- **WHEN** 快照包含字符串问题及有效的 Evidence、History、Memory 对象条目
- **THEN** 返回 `ready`，保留对象条目及其脱敏文本

#### Scenario: 明确空数组
- **WHEN** 快照包含字符串问题，且 Evidence、History、Memory 均为空数组
- **THEN** 返回 `ready`，三个字段均保留为空数组

#### Scenario: 旧快照省略可选字段
- **WHEN** 快照包含字符串问题和空 Evidence 数组，且未记录 History 和 Memory
- **THEN** 返回 `ready` 和空 Evidence 数组，History 和 Memory 保持缺省

#### Scenario: 快照缺失或截断
- **WHEN** 生成请求正文快照缺失或被标记为截断
- **THEN** 分别返回 `missing` 或 `truncated`，无需解析正文

#### Scenario: 无效根值
- **WHEN** 未截断快照的正文 JSON 根值为 `null`
- **THEN** 返回 `invalid`

#### Scenario: Evidence 部分可用
- **WHEN** 快照包含字符串问题，且 Evidence 数组混有对象和不可用条目
- **THEN** 返回 `ready`，按原顺序保留对象条目

#### Scenario: Evidence 全部不可用
- **WHEN** 快照包含字符串问题，且非空 Evidence 数组没有任何对象条目
- **THEN** 返回 `invalid`，上下文页签显示现有的快照解析失败提示
