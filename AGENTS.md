# Knowledge Assistant 项目开发指引

## 项目定位

Knowledge Assistant 是基于 Java / Spring AI 的个人知识管理与 RAG 问答项目，支持账号与知识库隔离、文档导入、检索、单轮与多轮问答、手动管理的长期记忆及评估工具。

## 当前文档入口

- [项目总览](README.md)
- [开始使用](docs/getting-started.md)
- [当前架构](docs/architecture.md)
- [核心功能](docs/core-features.md)
- [评估](docs/evaluation.md)
- [现行代码风格与验证](docs/code-style.md)
- [现行 Java 包结构](docs/package-structure.md)
- [Code Review 工程规范](docs/code-review.md)
- [OpenSpec 项目开发规范](docs/spec-development.md)

当前实现与版本以源码、配置、Flyway 和测试为准。当前 pom.xml 使用 Java 21、Spring Boot 4.1.2、Spring AI 2.0.2。文档冲突应先报告，例如历史架构规格的 Spring Boot 3.x 与当前 pom.xml 不同。保护冻结评估输入和历史正文。

[历史资料](docs/archive/README.md)供核对早期产品需求、架构决策、开发顺序及阶段验证。工程实践以现行规范为准，历史模型报告中的默认 clean verify 说明按下述影响范围规则处理。

## 开发约束

- 严守当前任务范围，优先简单、清晰、可维护的实现，避免过度设计。
- Java 局部变量默认显式类型，`var` 的适用条件见[代码风格](docs/code-style.md#java)。
- 主流程和重要业务判断使用准确、通俗的中文注释。
- 不提交密钥、Token 或其他敏感信息，不在日志或异常中输出敏感原文。
- 不修改已经执行过的 Flyway Migration；数据库演进新增迁移。
- 不擅自升级依赖版本。

## Spec-Driven Development

- 简单修复、文档及契约不变的局部改动使用 DIRECT。新功能、重要行为变更和复杂跨模块改动使用 SPEC。DIRECT 触及业务契约变更时转入 SPEC。
- SPEC 遵循 [OpenSpec 项目开发规范](docs/spec-development.md)，使用原生 OpenSpec Skills。
- 分别核对规划确认与本轮实施授权，Apply 只执行当前授权范围。关键需求或设计变更须经人工确认。
- 规范同步及归档遵循项目门禁。Git、真实模型、Docker 及其他外部操作继续遵守各自的权限规则。

## 测试与验证

- 默认只执行本次修改影响范围内的测试，不机械执行 mvn clean verify。
- Milestone 验收、重大依赖或架构调整、合并前等关键节点才执行全量测试。
- 纯文档修改通常只需审阅文档、完整 diff 和 git diff --check，无需执行 Maven 格式化、编译或测试。
- 在线模型调用默认关闭。执行真实供应商 API 请求前须获得用户明确授权。启动 Docker 基础设施须在当前任务授权范围内。
- 测试报告准确说明实际执行范围、结果及未验证事项，不得将未执行的验证标记为通过。

## Code Review

- 代码审查遵循 [Code Review 工程规范](docs/code-review.md)，使用项目级 [`code-review` Skill](.agents/skills/code-review/SKILL.md)。
- 用户明确要求代码审查时默认采用 STANDARD。范围明确且风险低的小范围变更可采用 QUICK。里程碑验收及合并 `main` 前采用 FULL。其他模式升级条件按审查规范执行。
- 普通开发任务继续按影响范围验证，不自动触发独立 Code Review 流程。
- 审查默认只读，整改需要独立授权。

## Git 工作流

- 在当前任务指定分支上开发。
- 开始修改前检查工作区状态，不覆盖或清理用户已有的未提交修改。
- 仅提交任务相关文件，保持提交粒度清晰。
- Git 提交使用 Conventional Commits 类型前缀及中文描述，详见[Git 提交信息](docs/code-style.md#git-提交信息)。
- 不擅自创建 PR、合并 main、推送远端或改写历史。

## 任务完成报告

简洁说明修改文件及主要变更、实际执行的测试和检查、未执行的验证及原因、已知限制，以及 Commit SHA。

SPEC 开发补充 Change 名称、授权范围、任务状态、规范一致性与下一建议任务。
