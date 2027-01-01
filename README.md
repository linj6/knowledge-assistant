# Knowledge Assistant

Knowledge Assistant 是一个基于 Java / Spring AI 构建的个人知识库与 AI 学习助手，提供知识管理、RAG 智能问答、长期记忆和专题学习能力。用户可以导入个人资料，通过可追溯的知识问答与学习报告深入理解专题知识。

## 核心功能

- **知识管理**：支持账号隔离、知识库管理、Markdown / TXT 导入，以及固定长度和 Markdown 结构感知切分；支持原文与 Chunk 预览、失败任务重试。在启用本地 Git 接入后，可从配置允许的仓库导入 Markdown 文档。
- **RAG 问答**：支持单轮 API、多轮对话、Query Rewrite、向量检索、BM25、RRF 融合及融合后重排，提供原文引用回查、历史会话管理与取消生成。
- **长期记忆**：支持账号级手动管理、主题语义召回、关键词降级和实际注入记录。默认关闭，启用后相关数据可能发送给线上模型。
- **专题学习**：围绕指定知识库与学习主题生成带引用的学习报告，支持固定计划检索（FIXED）和受控动态探索（DYNAMIC），以及异步任务、进度查看、取消、历史报告与执行 Trace。

- **知识训练**：在「知识训练」工作台创建通用知识或本地知识库任务，确认计划、查看历史和导出 Markdown 报告。动态答题、讲解和复核默认关闭，由 `assistant.training.dynamic-enabled` 控制。[M4 工程验收](docs/archive/p6-m4-acceptance.md)

## 工程实现

项目是单 Maven 模块，使用 Java 21、Spring Boot 4.1.2、Spring AI 2.0.2、Spring Security、MyBatis 和 Flyway。Vue 3 前端由 Maven 构建并打包到同一 Spring Boot JAR，页面与 REST API 同源提供。PostgreSQL / pgvector 保存业务数据和向量，Elasticsearch / IK 提供关键词检索，MinIO 保存原文件，Redis 支持登录会话及专题学习任务协调。版本以 [pom.xml](pom.xml) 和 [Compose 配置](compose.yaml) 为准。

- **索引一致性**：Worker 构建并校验 PostgreSQL 与 Elasticsearch 的索引数据，检索以 PostgreSQL 当前发布版本为边界。
- **上下文与引用校验**：支持多轮检索配置、上下文预算控制与引用合法性校验，按文档、索引版本和 Chunk 回查证据。
- **Workflow 与 Tool Calling**：专题学习采用规划、探索、大纲、生成、校验五阶段编排，动态模式可在探索阶段调用受控的只读知识库工具。
- **可靠性与可观测性**：问答轮次幂等、持久化状态与异常恢复，专题学习任务支持取消与超时控制，并提供 RAG、Memory 和 Workflow Trace。
- **质量评估**：通过冻结检索候选、Gold 数据和人工标注记录离线指标及独立的真实模型实验，支持结果复算与质量分析。

## 快速启动

推荐在 Windows 上启动 Docker Desktop，切换到 Linux amd64 容器模式，然后在仓库根目录运行：

```powershell
.\start.ps1
```

首次运行时，输入 `YES` 显式授权在线调用及可能产生的费用，再按隐藏输入提示填写阿里云百炼 API Key。同一把 Key 用于模型、导入、重排和联网研究。使用联网研究前，在百炼 MCP 广场开通 WebSearch 和 WebFetch。输入 `NO` 也可继续部署，在线功能保持关闭。脚本会构建镜像、启动应用和基础设施、执行 Flyway 迁移、初始化 MinIO Bucket 和生命周期规则，并在健康检查通过后打开 `http://127.0.0.1:8080/`。

使用 IDEA 时，从仓库根目录启用 `local` Profile，在个人 `config/application-local.yml` 的 `assistant.bailian.api-key` 填写一次百炼 Key。授权和联网研究设置见 [本地配置样例](config/application-local.yml.example)。

完整参数、资源实测和排查方法见 [Windows 一键部署](docs/getting-started.md#windows-一键部署)。需要使用 IDEA + Vite 调试或通过 Maven 打包时，参见[开发模式的环境准备](docs/getting-started.md#环境与基础设施)和 [local Profile 启动说明](docs/getting-started.md#应用配置与启动)。

## 文档导航

| 文档 | 内容 |
| --- | --- |
| [开始使用](docs/getting-started.md) | 环境、配置、启动与排查 |
| [系统架构](docs/architecture.md) | 模块、数据存储和关键流程 |
| [核心功能](docs/core-features.md) | 权限、导入、检索、引用、会话与长期记忆 |
| [专题学习架构](docs/architecture.md#专题学习-workflow) | Workflow 编排、动态探索与工具调用 |
| [质量评估](docs/evaluation.md) | 评估方法、实验结果与复现 |
| [项目路线图](docs/roadmap.md) | 产品演进方向与后续规划 |
| [代码风格与验证](docs/code-style.md) | 格式化、变更验证和提交规则 |
| [Java 包结构](docs/package-structure.md) | 模块职责、类的归属和依赖 |
| [历史归档](docs/archive/README.md) | 阶段设计、实施记录与工程验收 |

## 当前限制

- 完整导入、问答与专题学习需要模型配置。在线模型默认关闭，须显式授权，真实请求可能计费。首次构建需为镜像、缓存及持久化卷预留资源，详见 [Windows 一键部署](docs/getting-started.md#windows-一键部署)及[镜像交付说明](infra/minio/README.md)。
- 对话历史限于单个会话；手动维护的长期记忆可在同一账号的多轮会话间复用。
- 专题学习报告会检查结构和引用合法性，但知识断言仍需结合原文核对。
- 评估工作台的 HTTP 路由在当前安全配置中禁用。

部署验证范围与已知边界见[开始使用](docs/getting-started.md)和[质量评估](docs/evaluation.md)。
