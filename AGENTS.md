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

- 严守当前任务范围，遵循 KISS、YAGNI，优先复用现有组件，围绕已确认需求和业务不变量采用最简单的可维护实现。未确认的未来需求不提前引入通用框架、多层抽象、扩展接口、新状态机、持久化结构或复杂配置。保留冻结约束及必要的权限、数据一致性、并发、可靠性和安全保护。
- Java 局部变量默认显式类型，`var` 的适用条件见[代码风格](docs/code-style.md#java)。
- 主流程和重要业务判断使用准确、通俗的中文注释。
- 不提交密钥、Token 或其他敏感信息，不在日志或异常中输出敏感原文。
- 不修改已经执行过的 Flyway Migration；数据库演进新增迁移。
- 不擅自升级依赖版本。

## Spec-Driven Development

- 简单修复、文档及契约不变的局部改动使用 DIRECT。新功能、重要行为变更和复杂跨模块改动使用 SPEC。DIRECT 触及业务契约变更时转入 SPEC。
- SPEC 遵循 [OpenSpec 项目开发规范](docs/spec-development.md)，使用原生 OpenSpec Skills。
- 默认按设计与实施规划、连续实施与定向验证及自检、必要审查与整改、交付收尾推进。分别核对规划确认和本轮授权，授权内连续执行，人工裁决及正式门禁见[开发规范](docs/spec-development.md#人工确认)。
- 规范同步及归档遵循项目门禁。Git、真实模型、Docker 及其他外部操作继续遵守各自的权限规则。

## 测试与验证

- 按[影响范围与验收要求](docs/spec-development.md#验证与交付)选择最小必要验证，优先复用有效证据。Review、Fix、复审及收尾均按实际影响补测，排除无关测试。
- 完整 Maven verify 原则上集中在正式交付前。其他阶段按实际风险及明确门禁执行。纯文档检查内容、引用、完整 diff 和 git diff --check。
- 在线模型调用默认关闭。执行真实供应商 API 请求前须获得用户明确授权。启动 Docker 基础设施须在当前任务授权范围内。
- 测试报告准确说明实际执行范围、结果及未验证事项，不得将未执行的验证标记为通过。

## Code Review

- 代码审查遵循 [Code Review 工程规范](docs/code-review.md)，使用项目级 [`code-review` Skill](.agents/skills/code-review/SKILL.md)。
- 用户明确要求代码审查时默认采用 STANDARD。范围明确且风险低的小范围变更可采用 QUICK。里程碑验收及合并 `main` 前采用 FULL。其他模式升级条件按审查规范执行。
- 普通开发完成必要自检即可交付。重要逻辑、复杂业务不变量及高风险变更须独立定向审查。自检不能替代独立审查。FULL Review 不等于 Full Regression。
- 独立审查默认只读，整改须有独立授权。已明确授权的整改可连续执行。

## Git 工作流

- 在当前任务指定分支上开发。
- 开始修改前检查工作区状态，不覆盖或清理用户已有的未提交修改。
- 仅提交任务相关文件，保持提交粒度清晰。
- Git 提交使用 Conventional Commits 类型前缀及中文描述，详见[Git 提交信息](docs/code-style.md#git-提交信息)。
- 不擅自创建 PR、合并 main、推送远端或改写历史。

## 任务提示与完成报告

提示词引用现有规范，聚焦本次目标、必要约束、特殊决策、验收要求及授权边界，省略历史规则及已验收内容的重复摘录。

简述实际交付、关键修改、验证范围与结果、未验证事项及原因、剩余问题或限制、Git 状态（含已提交的 Commit SHA）及下一步。普通任务省略逐项 PASS 清单、多组候选指纹及重复历史证据。正式验收保留必要的可追溯证据。

SPEC 开发补充 Change 名称、授权范围、任务状态、规范一致性与下一建议任务。
