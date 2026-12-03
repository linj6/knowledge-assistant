# P3.5 FINAL-01 工程回归与兼容性验收

验收日期为 2026-12-02。工作分支为 `feature/p3-context-engineering`，基线为 `80fa4a7c307345aa58cc4164d20033068719658e`。本地及远端 main 均为 `1de5c242b795ec2438a8e6d32d47b8d7331fe266`，基线相对 main 落后 0、领先 24。开始时唯一未提交文件为 [P3 实施记录](p3-implementation.md)，其中包含已审核验收方案。验收补丁和报告留在工作区。

## 环境与数据

- Windows 11，Oracle JDK 21.0.10，Maven 3.9.16，Node 24.15.0，npm 11.12.1，Python 3.13.14，Docker Engine 29.9.3，Compose 5.7.0。
- 现有 Compose 的 PostgreSQL（pgvector 0.8.0／PG17）、Redis 7.4.11、Elasticsearch 和 MinIO 均健康。后端回归使用 Testcontainers；只读 SQL 用于核对现有环境。
- 本地 Flyway 最新成功版本为 V16，数据库中有 39 个 PUBLISHED 版本。MySQL BASELINE-01A 与 Spring／Redis／Java RET-05 发布清单的 28 个版本全部匹配活跃版本、文档 ID、预期 Chunk 数和内容哈希。验收会话存在且有 3 条 Trace。
- 公共默认 HYBRID_RRF，仓库 local 默认 VECTOR；本机 local 配置启用了 Git、worker、Elasticsearch、模型和 Rerank。这次未启动使用该配置的应用执行问答，未请求供应商 API。当前 POM 为 Spring Boot 4.1.2、Spring AI 2.0.2，历史规格中 Spring Boot 3.x 属于早期版本。
- 本地配置、现有 Compose 服务与数据卷、数据库内的知识库、历史会话和 Trace 均未修改。Git 中冻结产物及 `data/evaluation` 保留。首轮 Maven `clean` 删除了 `target`，违反了对该目录下既有归档的保护要求。执行前未清点该目录，无法确认有多少原始文件曾存在或被删。工作区及可搜索用户目录内未找到所查文件的副本。

## 回归结果

| 验证 | 总数 | 通过 | 失败 | 错误 | 跳过 |
| --- | ---: | ---: | ---: | ---: | ---: |
| Surefire 首轮 | 536 | 525 | 3 | 2 | 6 |
| Failsafe 首轮 | 54 | 53 | 0 | 1 | 0 |
| Failsafe 定向复验（DatabaseIT、IndexPublishIT） | 11 | 11 | 0 | 0 | 0 |
| Surefire 定向复验（AuthBusinessHttpTests、AuthMigrationTests） | 5 | 5 | 0 | 0 | 0 |
| Surefire 定向复验（MybatisCompatibilityTests） | 2 | 2 | 0 | 0 | 0 |
| 前端 Node 测试 | 7 | 7 | 0 | 0 | 0 |

按首轮与定向复验合并计，同一用例以复验覆盖，Surefire 528 通过、2 项归档缺失错误、6 跳过，Failsafe 54 项通过。前端 TypeScript 检查及 Vite 6.4.6 生产构建通过。Maven Spotless 在首轮及定向测试前检查通过。Surefire 的两项错误来自 RET-01／02 缺少原始归档。六项跳过包括两个缺少本地 Chunking 清单的验证、一个缺少历史 M4 在线检索归档的验证（`target/evaluation/m4-c02-live-bm25-v1` 和 `m4-c02-live-vector-rrf-v1`），以及本次未启用的 CTX-01、CTX-02、RET-03 实验入口。各跳过项分别影响真实样本文档切分、历史检索评分及协议核验和对应实验复验。M4 冻结离线验证单独通过。

Failsafe 的 IndexPublishIT 首轮在并行编译期间读取测试 classpath 失败。后续顺序复验通过，首轮通过的其余用例沿用首轮结果。

## 迁移与兼容性

- 隔离空库迁移 V1–V16，重复迁移无待执行版本。已有迁移文件相对 main 无改动。
- DatabaseIT 首轮 10 项通过，覆盖 V8 历史会话和消息升级、无 Trace 消息、历史读取、问答持久化、故障注入以及取消与终态竞争。新增 V15 检查点，在应用启动前验证历史数据一致和 Trace 表尚未建立，升级后核对 V16 及主键、外键、JSONB 对象检查约束，定向复验通过。V16 DDL 声明非空及删除级联。
- 旧 Query Trace 缺少可空 `skipReason` 的读取测试通过。Trace 写入失败的数据库故障注入保持问答终态。登录态自动化用例使用隔离账号和 HTTP 验证回查归属，历史真实账号的浏览器回查留待 FINAL-02。

## P3 核心审查

- Query、Retrieval、Context、Generation、Validation、Overall 六阶段由 RAG 采集。多轮在助手消息终态落库后尝试持久化，查询先核对会话归属，再按会话和助手消息关联。BASIC 记录阶段与摘要，DETAILED 补充快照；模型与候选快照各有 256 Ki 字符级上限，脱敏后按剩余容量截断并标记。相关采集、降级、脱敏和截断测试通过。
- 单轮及检索工作台显式策略优先，多轮使用服务端默认。默认及覆盖测试通过。ENV 覆盖和真实供应商四策略返回待产品验收。
- Rewrite History 和 Generation History 独立筛选并限额。拒答轮只向改写提供用户问题；Memory 以原问题召回，生成沿用原问题。Rewrite 默认关闭，空历史跳过，异常保留原检索问题。对应 RAG 与会话测试通过。
- 生产 Prompt 文件、原有迁移和 M4 冻结协议无差异。现有 Evidence 4,000 估算 Token／16,000 UTF-16 字符、生成请求 12,000／输出预留 1,024、历史 2,000 和 Memory 1,000 的配置和行为继续沿用。实验候选、运行器及结果位于 evaluation 或测试源码，生产资源与调用链未发现候选入口。

## 冻结实验抽验

| 项目 | 实际结果 |
| --- | --- |
| M4 | OfflineEvaluationRunnerTests 3 项通过。历史在线检索归档用例另有跳过。 |
| BASELINE-01 | P3BaselineRunnerTests 2 项通过，MySQL 冻结发布版本与现有活跃版本匹配。原始 BASELINE-01B 归档未找到。 |
| RET-01／02 | 用 Git 冻结逐题数据重新聚合 16／18 组的 Final、Context Recall 与 CEC，均与共享摘要一致。完整 Java 复算首个缺项为 `target/evaluation/p3-baseline-01b/P3-MYSQL-01.json`；RET-02 的本地 Rerank 原始快照也不可用。 |
| CTX-03 | 用原重放脚本的装配函数复算 12 题 × 4 组的实际 Evidence 身份、原文坐标、内容与排除结果，均一致。官方完整重放依赖 `target/evaluation/p3-ret-03/<题号>-B.json`、`target/evaluation/p3-ret-05/<题号>-B.json` 与对应 `.scores.json`；这些原始文件不可用，因此历史模型请求及原始文件哈希未复验。 |
| QUERY-02／02A | 两项预检均通过。另核对 QUERY-02A 记录的 QUERY-02 归档与冻结 Final Chunks SHA-256，以及三个共有案例的题文。此处未重放真实模型。 |

## 修复与结论

更新 AuthBusinessHttpTests 的多轮问答桩与调用校验，使其匹配分离 History 后的现行签名和省略策略参数。更新 AuthMigrationTests 和 MybatisCompatibilityTests 对迁移次数、版本序列及外键清单的预期。DatabaseIT 增加 V15 升 V16 检查点。未修改生产代码、迁移脚本或冻结数据。

首轮验收暂缓标记 READY FOR FINAL-02。 共享冻结数据已完成可复算部分；完整 RET-01、RET-02 和 CTX-03 的原始输入复算仍需已核验的备份或验收方明确接受证据缺口。真实历史会话的浏览器交互、产品冒烟、独立语义评审及账单核对属于后续验收。未提交、推送或合并。


## FINAL-01A 收尾

### 原始归档核对

- Git 中的冻结 Gold、发布清单、逐题结果、评审及已记录的原始文件哈希均保留。可达 Git 历史中未发现 `target/evaluation` 或 `data/evaluation` 下的文件。后者实际保留 3 个 M4 答案 Run 和 1 个 M4 冻结离线检索 Run，由应用的 `EvaluationRunStore` 管理。
- 本机 PostgreSQL 只读核对仍有 39 个 PUBLISHED 版本，Flyway 为 V16，现有 Trace 共 3 条（2 条 DETAILED、1 条 BASIC）。这些数据能核对当前发布状态及已有会话的 Trace，未找到与缺失归档匹配的完整候选、模型调用和评分文件。现有 Trace 无法补齐完整历史矩阵或原始文件哈希。
- `target/evaluation` 仅存 QUERY-02 的 `rewrite-independent.json` 与 QUERY-02A 的 4 份 preflight JSON，已原样移至 Git 忽略的 `.local/evaluation/`。该目录将实验原始文件与应用 Run 存储隔开。现行 Runner 和复算脚本已切换路径，冻结记录继续保留执行时的路径。
- 在可访问的 Git 历史、现有数据库及已检查的本地目录中未找到可恢复的 BASELINE-01B 十题原始包、RET-02 十题重排快照、RET-03／05 的完整原始请求、响应及配套评分、CTX-01B／02 的完整请求响应、QUERY-02／02A 的真实模型原始输出，以及 M4 LIVE 历史评分归档。RET-05 记录中仅位于 `target` 的 Java 执行入口和本地冻结脚本也未找到。首轮 clean 前无文件清单，无法逐一判定每份缺失文件何时丢失或确认删除总数。完整原始候选排序、请求与响应、评分协议和原始哈希无法按对应实验逐项复验。共享逐题结果仍支持已有数据范围内的复核。

### 测试整改与定向验证

- 首轮 Surefire XML 记录了 `p3.ret01=true` 和 `p3.ret02=offline`。两个错误均由共享的 `P3Ret01Tests.loadInputs` 读取首题 `P3-MYSQL-01.json` 时抛出的 `NoSuchFileException` 引起。保留原有显式开关和全部断言，显式执行缺档时返回失败并提示新路径和备份要求。RET-02 完整复算要求十份重排快照全部可读，缺一份即失败。M4 历史 LIVE 评分复算也有独立离线开关。入口和前置数据见[当前评估说明](../../evaluation.md#本机实验原始归档与离线复算)。
- 相对基线审查 FINAL-01 的四个测试文件。AuthBusinessHttpTests 的精确参数匹配和 HTTP 归属断言保留，测试桩适配独立改写历史、生成历史及省略覆盖参数后的现行签名。AuthMigrationTests 的旧数据比对保留，迁移次数和终版断言更新至 V16。MybatisCompatibilityTests 继续精确核对版本序列和外键集合，增加 V16 及 Trace 外键。DatabaseIT 保留原有历史行和业务断言，增加 V15 检查点、V16 终版及三类 Trace 约束断言。四个文件的验证强度未下降，工程结论沿用 FINAL-01 已通过的 Failsafe 54 项与前端 7 项、类型检查和构建。
- 隔离项目副本运行 Runner 定向 Surefire 测试，共 17 项，10 通过、7 项按开关跳过，0 失败、0 错误。通过项包含 M4 LIVE 模型桩及协议测试 4 项、M4 冻结离线 3 项、P3 Baseline 2 项、QUERY-02A 模型桩预检 1 项。第一次隔离执行漏复制 `docs/evaluation` 固定输入，补齐后复验通过。首轮通过的工程回归用例沿用原结果，未重跑全量。
- 用 Git 冻结逐题结果重新聚合 RET-01 的 16 组和 RET-02 的 18 组，Final／Context 的 Recall 与 CEC 均与共享汇总一致。CTX-03 的 12 题 × 4 组装配抽验及 QUERY-02 预检沿用 FINAL-01 记录。显式执行 RET-01／02，两项均在缺少首题 BASELINE-01B 原始包时按预期失败并打印恢复提示。4 个摘要脚本及 CTX-03 重放脚本在空归档副本均报告新路径下的首个缺项。完整 RET-01／02、CTX-03、RET-03／05 和历史 M4 LIVE 复算仍受原始输入缺失限制。
- 在隔离副本用相同 POM 执行 `mvn -o clean`，确认 `target` 哨兵被删除且 `.local/evaluation` 哨兵 SHA-256 一致。Spotless 和 `git diff --check` 通过。未清理真实实验数据、调用在线模型、重建索引或修改生产业务逻辑。
- 在另一隔离副本按默认实验开关复核 17 项 Runner 测试，9 通过、8 跳过、0 失败、0 错误。单独启用 QUERY-02 与 QUERY-02A 的模型桩预检，2 项均通过。两次 RET 显式缺档验证均以非零状态退出。隔离副本再次确认 Maven clean 保留归档哨兵。

**READY FOR FINAL-02。** 两项剩余错误已从默认工程回归中排除，完整离线复算保留显式入口。无法恢复的历史原始归档作为已知限制保留。产品冒烟、浏览器交互、独立语义评审及账单核对留待后续验收。工作区变更留待审核，HEAD 仍为 `80fa4a7c307345aa58cc4164d20033068719658e`。
