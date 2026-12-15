# Tasks

开始任何任务前核对 G3、当前实施授权范围、分支和候选状态。真实供应商请求、Docker 和浏览器 LIVE 按各自授权执行。各阶段按 [Design](design.md) 与 [Delta](specs/long-term-memory/spec.md) 验证，记录候选、实测范围、结果及缺口。

## 1. MEM-02 向量存储、生命周期与管理

- [x] 1.1 MEM-02A 核对实际 Flyway 版本，新增字段、约束与历史迁移，扩展 Entity、Repository、专用 Mapper。用现有 Testcontainers 核对新建和升级、账号开关重置、历史正文及 Trace 保留、模型不调用、普通列表不读向量及实际字段映射。
- [x] 1.2 MEM-02B 提取共享单文本及有限批量能力，保留 Retrieval 入口和导入主流程。核实 SDK 和供应商批次限制及 HTTP 超时语义，用 Stub 验证模型配置、输入、结果数量、index、维度、非零有限值、无事务及一次调用。分别验证模型关闭、未配置及模型开启但 online-authorized=false 时应用可启动、Memory CRUD 和规则召回可用、无新 Memory 专用模型调用、待生成保持 PENDING 且已有有效向量保留。
- [x] 1.3 MEM-02C 依赖 02A、02B。接入创建与更新、启停、实际提交后生成和 revision 并发写回。以定向测试覆盖外层事务、50 条并发容量、向量失效/复用、未发起保持待生成、生成失败保留原始保存、迟到成功或失败不覆盖编辑、转换或删除。
- [x] 1.4 MEM-02D 依赖 02C。核定两条恢复 API 路由和统一响应字段，实现有效 READY 幂等、不可用 READY 恢复、有限单批补齐及未确认状态。验证归属、开关、启停、批次限制、计数恒等式、非法批次、部分成功和并发删除。任何实质 API 变更先人工确认。
- [x] 1.5 MEM-02E 依赖 02D。扩展 Memory 页面并更新管理、升级和外发说明，核对同步保存与前端超时。用现有前端测试及本地阶段验收覆盖状态、权限、loading、刷新恢复和无超时自动重发，证明管理、生成和恢复闭环。阶段内 Conversation 可继续使用 V1 关键词召回。


### MEM-02A 实施与验证记录

- 2026-12-14，`enhance-memory-recall`，授权范围为 TASK 1.1 及其 Docker / Maven 定向验证。分支 `feature/memory-v2`，HEAD `40d1f0afa124166fc50748221c2e09153bef1d8a`，候选存于未提交工作区。
- 候选 SHA-256 `99e3a2089c354efee4dfd9e51b7d88df2df787615ef899356029be39e1c486be`（10 个 `src/` 文件）。复核时取 `git ls-files -z --modified --others --exclude-standard -- src` 的路径，按路径字节排序，依次拼接路径、NUL 和文件原始字节的 SHA-256 二进制摘要，对拼接结果计算 SHA-256。
- V20 增加向量字段和一致性 CHECK，按类型初始化历史状态及代次，关闭已开启的账号开关，保留历史条目及消息 Trace。Entity、Repository 和专用 Mapper 复用向量基础设施，普通查询排除向量，现有创建及类型转换兼容新约束。定向调整最新迁移断言及相关 SQL 测试数据。
- Maven Surefire 定向验证 16 项通过，0 失败、0 错误、0 跳过。范围为 `AuthBusinessHttpTests#managesExplicitMemoryWithOwnershipAndCapacity`、`AuthMigrationTests`、`DatabaseIT#migrationAndVector+upgradesMemoryFromV19AndMapsEmbeddingSeparately+generatesAndPersistsAnswersWithOnlyCurrentConversationHistoryAndEvidence+upgradesV8AndPersistsConversationsAndMessages`、`MybatisCompatibilityTests`、`MemoryRecallServiceTests`、`StudyTaskPersistenceTests#migratesEmptyDatabaseThroughV20InOneRun`。首次编译因新增测试重复注解失败，修正后上述完整定向范围通过。最终运行包含 Spotless 检查。
- Spec Compliance 自检通过，覆盖 D1 和 Migration Plan、Delta 的升级保留与开关重置场景。Testcontainers 覆盖空库、V19 升级、历史字段及 Trace 保留、模型关闭且无 Embedding Bean、普通列表投影、实际 pgvector 绑定与读回、归属和代次条件、约束、业务更新时间及现有 CRUD。严格 OpenSpec Validate 与 `git diff --check` 通过。未触发独立代码审查。
- 任务 1.1 完成。未执行全量回归、真实模型调用或部署回退。旧版应用的插入 SQL 不提供必填的 `embedding_status`，V20 后须使用配套应用写入。若回滚旧应用，需依照设计验证数据库备份恢复。生成、输入失效与完整代次生命周期仍按 1.2/1.3 推进。下一任务 MEM-02B 可在核对候选并取得独立授权后开始。

- 注释补充候选 SHA-256 `67d1f47e45acb1c6a38313a012fa343220dbaae543ce315687867850f5a97c6b`（10 个 `src/` 文件，同上算法）。仅增加 V20 的五个列注释及 UserMemory 对应字段注释。针对新候选重跑 `DatabaseIT#migrationAndVector+upgradesMemoryFromV19AndMapsEmbeddingSeparately`，2 项通过，0 失败、0 错误、0 跳过。其余定向验证沿用原候选证据。

- Mapper XML 调整候选 SHA-256 `8bed76ac983c93f357d373ff9db21dadeafdd76c2ca5a8da2de2192cb4c79bd6`（11 个 `src/` 文件，同上算法）。将专用 Mapper 的 SQL 和结果映射迁至 XML，补全状态枚举和对应实体字段注释。经 Spotless 格式化后，重跑 `DatabaseIT#upgradesMemoryFromV19AndMapsEmbeddingSeparately`，1 项通过，0 失败、0 错误、0 跳过。其余验证沿用原候选证据。

### MEM-02B 实施与验证记录

- 2026-12-14，`enhance-memory-recall`，G3 规划已确认，本轮授权限 TASK 1.2 及定向 Maven / Docker / Testcontainers 验证。分支 `feature/memory-v2`，HEAD `40d1f0afa124166fc50748221c2e09153bef1d8a`。开始时的 11 个源码和测试文件哈希与 MEM-02A 最终交接一致。最终未提交候选含 20 个 `src/` 文件，按同一算法所得 SHA-256 为 `2673b5ec96e25b0def0530e3794a06783f52b826d2181fc5949692ecb46dd3aa`。
- 共享服务支持单文本和 1～10 条单批请求，核对实际客户端模型、维度、编码和 SDK 零重试。拒绝空白输入、活动事务或线程绑定资源，按规范化 index 校验并重排，拒绝数量错误、越界或重复 index、维度不符、非有限值及零向量。保留 Retrieval 的 `embed(String)` 入口，沿用既有故障分类与脱敏日志，导入批处理流程未改。凭据校验移至实际模型配置路径，保证未获线上授权且无凭据时可启动。
- 核对实际 Spring AI 2.0.2 / OpenAI Java 4.80.0。直接 `call(EmbeddingRequest)` 将一批输入交给一次 SDK create，未见该路径附加文本条数限制或拆批。默认 30 秒配置映射到 OkHttp 整次调用超时。本地 Stub 证实响应体读取超时、10 条输入单请求和 HTTP 500 不重试，并据此修正 SDK 外层 InvalidDataException 掩盖内层超时的分类。百炼北京 OpenAI 兼容接口的 text-embedding-v4 上限为每批 10 条、每条 8192 Token。[供应商文档](https://www.alibabacloud.com/help/en/model-studio/embedding-interfaces-compatible-with-openai)
- 最终诊断及核心定向测试 45 项通过，0 失败、0 错误、0 跳过，覆盖 QueryEmbeddingTests、EmbeddingHttpStubTests、EmbeddingFailureLoggingTests、RetrievalServiceTests、RetrievalFoundationTests、RetrievalDefaultStrategyTests 和 MemoryRecallServiceTests。Testcontainers 的 DatabaseIT 三种离线配置及 V19 升级共 4 项通过，覆盖启动、模型 Bean 缺失、Memory CRUD、全局和关键词召回、PENDING 保留及 READY 完整向量保留。此前运行的 RetrievalServiceIT 3 项通过，之后的生产代码增量仅修正超时分类，已由本地 HTTP Stub 和 Retrieval 定向测试重验。此前 P3Query02Tests 因实时门禁跳过 1 项。首轮测试修正了 pgvector 字段类型和规范文本断言。
- Spec Compliance 自检覆盖 D2、F04、Delta「模型能力不可用」和 TASK 1.2。现行 Design 未定义 F06 标签，Proposal 的 G2 总括提到 F01～F08，未改写已确认 Artifact。Spotless、严格 OpenSpec Validate 和 git diff --check 通过。未触发独立审查。
- SDK 会为缺失的原始 index 回填响应位置，共享服务能核对的是 SDK 交付的 index。OkHttp 连接恢复仍启用，SDK 零重试和单次 call 不保证所有网络故障下仅一次物理 HTTP 交换。未验证真实供应商、其他兼容端点的限制及计费，也未执行全量回归。未提交、推送或合并。1.2 完成，下一步 MEM-02C 待独立授权后接入提交后生成和代次写回。

### MEM-02C 实施与验证记录

- 2026-12-14，`enhance-memory-recall`，G3 规划已确认，本轮授权限 TASK 1.3 及定向 Maven、Docker、PostgreSQL/pgvector Testcontainers 验证。分支 `feature/memory-v2`，HEAD `40d1f0afa124166fc50748221c2e09153bef1d8a`。起始 20 个 `src/` 文件与 MEM-02B 候选哈希一致。最终 24 个 `src/` 文件按 1.1 所述算法计算 SHA-256 为 `83d483c1421c8f2283b363ccf6ce24c9926911da96868a050468873e7b232320`。
- 创建和更新使用 TransactionTemplate 短事务，入口拒绝外层事务或线程绑定资源。创建保留账号行锁与 50 条容量约束，更新锁定条目并按最终输入及范围原子分配 revision、清除失效向量。提交后核对调用资格，复用共享 Embedding，独立短事务按 owner、条目、revision 和 PENDING 写回成功或失败。管理响应承载语义状态及未确认警告。
- 定向验证累计 17 项通过、0 跳过。覆盖 DatabaseIT 的四个 Memory CRUD 用例、三种离线配置及 V19 升级，AuthBusinessHttpTests 的 Memory CRUD、归属和容量用例，MemoryRecallServiceTests 及 EmbeddingHttpStubTests。首轮修正 D3 新契约下的 HTTP 启用断言，第二轮 16 项通过，迟到结果用例因测试正文碰撞触发唯一约束，修正数据后单独重跑通过。生产代码与第二轮相同。Spotless、严格 OpenSpec Validate 与 git diff --check 通过。
- Spec Compliance 自检覆盖 D2、D3、F01、F02、F04、F05。数据库验证确认调用时提交内容已独立可见且无线程绑定资源，外层事务入口被拒绝，50 条限制在竞争下生效。迟到成功和失败无法覆盖新代次，转换及删除有效，模型失败保留业务数据，语义写回失败返回未确认警告。
- 资格检查以发请求前检查点为准，在途请求仍可按代次完成写回。未执行真实供应商、全量回归或独立代码审查。候选保留在工作区。TASK 1.3 完成，MEM-02D 可在核对候选并取得独立授权后开始。

### MEM-02D 实施与验证记录

- 2026-12-14，`enhance-memory-recall`，G3 规划已确认。本轮仅授权 TASK 1.4 及定向 Maven、Docker、PostgreSQL/pgvector Testcontainers 验证。分支 `feature/memory-v2`，HEAD `40d1f0afa124166fc50748221c2e09153bef1d8a`。起始 24 个 `src/` 文件匹配 MEM-02C 候选。最终工作区候选为 25 个 `src/` 文件，按 1.1 算法所得 SHA-256 为 `9ab8b8cd6cad35162469e340a1f401531bebdbbe3ca4e357100b739d79fbb355`。
- 两条 POST 沿用 D7 路由，均无请求体，账号来自会话。单条复用 MemoryResponse，外账号或已删除返回 MEMORY_NOT_FOUND，无资格时返回已确认的条目状态。有效 READY 原样返回，不兼容 READY 可显式恢复。无法确认语义结果时按 F05 返回快照及警告。
- 批量仅发送自有已启用 PENDING 主题，调用共享 Embedding 单批能力。独立代次及条件写回复用既有生命周期。attemptedCount 为实际送入模型请求的输入数，等于 readyCount、failedCount、skippedCount 和 unconfirmedCount 之和。remainingPendingCount 统计响应时仍启用且待生成的主题，可为空。条件写回无命中计为 skipped，写回事务结果无法确认计为 unconfirmed。
- 定向验证最终累计 18 项通过，0 失败、0 错误、0 跳过。DatabaseIT 的 8 项覆盖三种离线模式、单条资格和幂等、模型不兼容恢复、批量上限、跨账号隔离、实际 pgvector 写回、并发删除、部分成功、非法响应和三个原有保存生命周期用例。EmbeddingHttpStubTests 3 项和 QueryEmbeddingTests 6 项覆盖一次调用、零 SDK 重试及响应结构校验。AuthBusinessHttpTests 的 Memory HTTP 用例通过独立重跑。先前运行分别暴露匿名请求 CSRF 测试前置条件、Long 计数序列化及测试数据清理问题，均已修正。Spotless、严格 OpenSpec Validate 与 git diff --check 通过。
- Spec Compliance 自检覆盖 D3、D6、D7、F01、F02、F04、F05 及 Delta 对应管理场景。资格以发送前检查点为准，在途请求仍可按代次独立写回。剩余条目数是读取时快照。沿用 MEM-02B 的 SDK index 补齐及连接恢复限制。未执行真实供应商、全量回归或独立审查。TASK 1.4 完成，进度 4/15。MEM-02E 须取得独立实施授权。候选保留在工作区。


### MEM-02E 实施与验证记录

- 2026-12-15，`enhance-memory-recall`，G3 规划已确认，本轮授权限 TASK 1.5 及定向 npm、Maven、Docker 和 Testcontainers 验证。分支 `feature/memory-v2`，HEAD `40d1f0afa124166fc50748221c2e09153bef1d8a`。起始及最终 25 个 `src/` 文件均匹配 MEM-02D SHA-256 `9ab8b8cd6cad35162469e340a1f401531bebdbbe3ca4e357100b739d79fbb355`。按 1.1 同一算法对 `src/`、`frontend/`、`docs/` 的 29 个已修改和未跟踪文件计算候选 SHA-256 `960a0c58ff62511e803707e18f98c6efb3fbb0e5fb3a21dd11c54c13c36c41bd`。
- Memory 页面接入无请求体的单条恢复及单批补齐，按账号开关、条目启用和实际产品状态展示资格。显示主题状态、汇总和真实批量计数，停用创建直接提交 enabled=false。正文提交成功时分别提示语义失败和状态未确认。更新管理、V20 升级以及 Chat 和 Embedding 外发说明。Conversation 仍使用 V1 关键词召回。
- Fetch 和 Vite 本地代理配置未设置前端同步请求截止时间，沿用后端默认 30 秒模型配置。同步请求显示 loading 并防重复，结果返回后刷新列表。连接中断、取消或无法确认响应时提示刷新核对，自动操作只读取列表。实际部署的代理超时仍需用目标环境配置核对。在途模型请求可能继续写回，剩余条数为服务端读取时快照。
- 前端 `node --test tests/memory.test.mjs` 通过 1 项，覆盖启停资格、停用创建、单批 loading 和防重复、结果计数、生成失败与未确认提示、断网时仅刷新与无 POST 重发。 `npm run typecheck`、`npm run build` 通过。后端定向 Maven 21 项通过，0 失败、0 错误、0 跳过。DatabaseIT 11 项覆盖 V20 新装及升级、pgvector、离线模式、CRUD 提交与代次、容量、单条和批量恢复。另有 Memory HTTP 1 项、Embedding 本地 HTTP Stub 3 项、Query Embedding 6 项。Spotless、严格 OpenSpec Validate 和 git diff --check 通过。
- MEM-02 范围自检核对 D1–D3、D7、F01、F02、F04、F05 及 Delta 的开关、手动管理与向量生命周期场景。迁移、持久化、模型桩、HTTP 契约与页面逻辑已有定向证据。浏览器人工验收待确认，TASK 1.5 保持未勾选，进度 4/15。未执行真实供应商、无关全量回归或独立 FULL 审查。
- 浏览器验收使用隔离账号和本地 Stub。确认账号开关关闭时仅可管理条目，新建停用主题只发一次 POST 并携带 enabled=false。开启账号和条目后，分别检查单条恢复与单批补齐的 loading、重复点击、统计及刷新。令 Stub 返回失败或令状态无法确认，核对正文保留与两种提示。模拟连接中断，核对提示、手动刷新和 Network 中无 POST 重发。确认全局条目不显示语义状态，页面明确当前问答按关键词匹配。人工结果通过并完成阶段评审后，MEM-03 仍需独立实施授权。

- 2026-12-15 人工浏览器验收 12/15 项通过。其余 3 项为生成失败、状态未确认及连接中断的浏览器异常处理场景，未验证。人工接受此限制，延后至 MEM-04D 补充浏览器验证。前端自动化与后端定向证据仍按上文记录。TASK 1.5 关闭。
- MEM-02 阶段 STANDARD 审查以 `40d1f0a` 为基线，覆盖 MEM-02A–E 的未暂存及未跟踪候选（审查开始时无暂存差异）。源码 25 文件及全候选业务文件 29 文件的原始字节哈希均与 MEM-02E 一致。核对账号隔离、迁移与历史保留、提交后生成、代次条件写回、恢复 API、页面状态及 V1 召回兼容。复用上述定向证据，无阻塞 Finding。阶段关闭通过。浏览器异常场景及目标代理超时留待后续验证。

## 2. MEM-03 语义召回与 Conversation 集成

- [x] 2.1 MEM-03A 依赖 MEM-02。实现 MemoryRecallRequest 及旧入口委托、确定性 Query Builder 和全局排序。验证原问题、近两条去重历史、指代、省略、话题切换及 800 码点边界，维持明确的输入数据边界。
- [x] 2.2 MEM-03B 依赖 03A。实现账号内精确 pgvector 查询、阈值、有效 READY 与关键词降级。用真实 PostgreSQL/pgvector 验证隔离、参数绑定、候选过滤和排序，用模型桩验证无有效向量跳过、最多一次调用、正常未命中和可降级故障。
- [x] 2.3 MEM-03C 依赖 03B。实现单向共享预算和注入顺序，预算后一次核对当前开关、owner、字段和语义可用性。验证边界、完整 JSON 转义、超额后继续、禁止回填及并发编辑、停用、删除和关闭。
- [x] 2.4 MEM-03D 依赖 03C。接入原 TurnExecutor 位置并验证异步身份、原问题、RAG 证据边界、调用前后取消和在途取消能力。尝试最小 RAG Trace 增强，必要时记录回退原因。验证裁剪后的实际注入、历史快照及单轮行为。
- [x] 2.5 MEM-03E 依赖 03D。更新召回与诊断说明并执行定向链路集成验证，覆盖模型关闭、开启、阈值无命中、关键词/空记忆降级、权限及程序失败和取消。分别验证初始账号或总开关读取失败进入轮次失败路径、已启用记忆条目查询故障以空记忆继续、最终核对故障丢弃全部候选并以空记忆继续。确认正式链路完整并保留可复查的确定性证据，真实质量结论由 MEM-04 验证。

### MEM-03A 实施与验证记录

- 2026-12-15，G3 规划已确认，本轮实施授权限 TASK 2.1 及定向验证。分支 `feature/memory-v2`，基线 `35764896b3941271a621ebc694b989b3b00bd913`。未提交候选含 4 个源码和测试文件，按 1.1 算法所得 SHA-256 为 `c8ce5cb5cd2e66ac4733468575458a7d70c55b50594599ebe56e4fe7500537c0`。
- 对照 D4、D5 和 Delta 的构建语义查询及全局规则场景。旧入口委托 MemoryRecallRequest，关键词仍匹配原问题。Query Builder 识别明确话题切换、指代、省略和连续学习，最多拼接两条去重的近期用户问题，合计限 800 Unicode 码点。全局候选回答偏好优先，同类型按更新时间和 ID 降序，维持本阶段主题优先和现有预算。
- `mvn -Dtest=MemoryRecallServiceTests test` 通过 8 项，0 失败、0 错误、0 跳过，包含 Spotless 检查。覆盖新旧入口一致性、历史隔离、条件拼接、去重、Unicode 边界、全局排序、原预算和故障路径。严格 OpenSpec Validate 和 diff 空白检查通过。无数据库、前端或 Conversation 接线改动，本阶段未重跑相应集成回归。规则的真实语义效果留待 MEM-04 验证。TASK 2.1 完成，进度 6/15。

### MEM-03B 实施与验证记录

- 2026-12-15，G3 规划已确认。本轮授权限 TASK 2.2 及定向 Maven、Docker、PostgreSQL/pgvector Testcontainers 验证。分支 `feature/memory-v2`，HEAD `35764896b3941271a621ebc694b989b3b00bd913`。起始四个 `src/` 文件的 SHA-256 与 MEM-03A 交接一致。当前工作区候选含 11 个 `src/` 文件，按 1.1 算法所得 SHA-256 为 `0db783ee94a343490710b128eabe772482a0895116d6f29ccbbe86c917fa3378`。
- 对照 D4、D6 和 Delta 的语义命中、正常未命中、模型不可用、存储故障及取消场景。专用 Mapper 在 SQL 中限定账号和有效主题向量资格，精确余弦相似度按阈值（默认 0.60，含边界）、业务更新时间和 ID 排定语义候选。无有效主题向量时跳过 Embedding。共享服务每轮最多调用一次，召回只读。正常路径仅对语义不可用主题匹配原问题，已识别模型或向量存储故障允许全部启用主题降级。内部保留候选来源，按 ID 去重并维持阶段预算和公共返回契约。
- 定向 Maven 测试通过 13 项，0 失败、0 错误、0 跳过，含 Spotless 检查。覆盖 `MemoryRecallServiceTests`、`MemoryRecallEvaluationTests`、`MemoryAbPreflightTests` 和 `DatabaseIT#recallsExactMemoryVectorsWithinAccountAndFallsBackOnlyForUnavailableTopics`。PostgreSQL 17.6 / pgvector 0.8.0 通过实际参数绑定、账号隔离、启停和类型资格、模型兼容性、0.60 边界及相似度／业务更新时间／ID 排序。Mock 验证调用次数、正常未命中、原问题匹配、超时及资源故障降级、认证失败、取消和程序缺陷传播。严格 OpenSpec Validate 与 diff 空白检查通过。TASK 2.2 完成，进度 7/15。
- 资格预查、向量搜索和业务快照之间仍存在并发窗口，预算后最终核对由 TASK 2.3 实现。Conversation 接线、在途取消和用户可见链路由 TASK 2.4/2.5 验证。真实模型质量、阈值校准和全量回归留待 MEM-04。本轮调用仅使用 Mock。

- 2026-12-15 阶段审查发现 P2：预查后在途写回的兼容 READY 可在低于语义阈值时误走关键词。获授权后修复。预查只判断是否调用模型，后置语义 SQL 按同一 PostgreSQL 语句快照返回所有有效向量的 ID 和阈值判定，分别形成关键词排除集合和有序语义命中。故障仍按原规则降级。保留账号、主题、启停、兼容模型过滤及最终核对。未增加往返次数或持有跨模型事务。

### MEM-03C 实施与验证记录

- 2026-12-15，`enhance-memory-recall` G3 规划已确认，本轮授权限 TASK 2.3 及定向 Maven、Docker、PostgreSQL/pgvector Testcontainers 验证。分支 `feature/memory-v2`，HEAD `35764896b3941271a621ebc694b989b3b00bd913`。起始 11 个 `src/` 文件与 MEM-03B 候选一致；最终 11 个文件按 1.1 算法所得 SHA-256 为 `9e1fe5c446cf9fbe7bd8de40e299e08f529e252e4edab15c204471be263b1c69`。
- MemoryRecallProperties 校验总量及全局上限。MemoryRecallService 复用现有候选构建和 TokenEstimator，对全局子集及合并候选的完整模型 JSON 数组估算。总上限 10 条／1000 Token，默认全局 3 条／300 Token。主题可使用全局剩余额度。超限逐条跳过，按回答偏好、语义、关键词、背景返回。公共召回契约及 AnswerGenerator 完整 Prompt 裁剪沿用现有实现。
- 专用 Mapper 和 Repository 通过一次仅针对入选 ID 的查询核对当前账号开关、归属、存在性、启停及语义向量资格。服务比较类型、正文、关键词和 revision，剔除失效条目且无回填。最终查询可识别存储故障降级为空，身份、权限、取消和缺陷沿原路径传播。
- 定向 Maven 26 项通过，0 失败、0 错误、0 跳过。MemoryRecallServiceTests 13 项覆盖配置、两个预算、单向共享、超限跳过、JSON 转义、注入顺序、字段与代次变更、无回填和异常传播。DatabaseIT 1 项用 PostgreSQL 17.6／pgvector 0.8.0 核对 SQL、账号隔离和预算后写入的编辑、停用、删除、向量模型不兼容与账号关停。AnswerGeneratorTests 10 项、MemoryRecallEvaluationTests 和 MemoryAbPreflightTests 各 1 项通过。模型使用 Mock。Spotless、严格 OpenSpec Validate 和 git diff --check 通过。
- Spec Compliance 自检通过，覆盖 D5、D6、F03 与 Delta 的优先级、预算、返回前核对和故障路径。TASK 2.3 已完成，进度 8/15。最终有效性以 SQL 读取时的快照为准，查询结束后仍可能发生并发变更。Token 采用本地估算，实际模型用量及质量留待 MEM-04。未执行真实供应商请求、全量回归及独立审查。MEM-03D 接线和 Trace 增强须取得独立授权。

### MEM-03D 实施与验证记录

- 2026-12-15，G3 规划已确认。本轮授权为 MEM-03A～C 本地提交及 TASK 2.4 实施与定向验证。分支 `feature/memory-v2`，基线及本地提交为 `f3033a0e064df036d9fcd3ba28b65e7a1a2ea75e`。提交前 11 个源码及测试文件匹配 MEM-03C 哈希，复用 TASK 2.1～2.3 已记录的 Maven 和 PostgreSQL/pgvector 证据。严格 OpenSpec Validate 和暂存内容空白检查通过。
- TASK 2.4 未提交候选含 `src/`、`frontend/` 和 `docs/` 下 10 个文件，按 1.1 算法所得 SHA-256 为 `78667804f1666af5d70fcbbeba12bbbad282b3dc2763eb152790f3ead1ddef86`。TurnExecutor 在原位置用提交时校验的账号、原问题及现有生成历史中的用户问题构建请求。Memory 页面和使用文档更新语义召回、关键词降级及可能的数据外发说明。
- 复用 Conversation 取消令牌，检查发请求前、模型返回后及降级边界。可降级故障遇到取消时优先走取消路径，身份、权限及程序错误沿轮次失败路径传播。仅在显式模型调用范围注册 Embedding 的 OkHttp 调用。本地 HTTP 桩收到请求后保持响应挂起，客户端在取消后 2 秒内结束，早于 15 秒配置超时。供应商是否中止执行及计费未验证。
- 核对最小 RAG Trace 汇总路径后采用 F07 的日志及 Evaluation 方案。召回发生在 RAG Trace 创建之前，完整汇总需在召回服务、RAG 采集及终态持久化间传递数据，并处理提前退出及取消重建。沿用现有召回和生成日志及离线 Evaluation，补充轮次召回量和交付快照注入量日志。MemoryTrace 维持实际交付快照及历史 JSON 兼容，trace-context 保持原行为。
- Maven 首轮定向 87 项通过。覆盖 TurnTraceTests、ModelCancellationTests、MemoryRecallServiceTests、RagTraceTests、AnswerGeneratorTests、ConversationApiTests、EmbeddingHttpStubTests、QueryEmbeddingTests、MemoryRecallEvaluationTests 和 MemoryAbPreflightTests。新增取消优先断言后复跑 MemoryRecallServiceTests 并补跑 RagApiTests，共 24 项通过。两轮均 0 失败、0 错误、0 跳过。Memory 页面 Node 测试 1 项和 npm typecheck 通过。Spotless、严格 OpenSpec Validate 和 Git diff 空白检查通过。
- Spec Compliance 自检覆盖 D4～D7 和 F07 在 TASK 2.4 的接线、取消、证据及快照边界。沿用 MEM-03B/C 数据库证据，本轮未重跑 Docker/Testcontainers、全量回归、真实供应商或浏览器验收。TASK 2.4 完成，进度 9/15。下一阶段 MEM-03E 需独立实施授权，验证完整链路故障矩阵。

### MEM-03E 实施与验证记录

- 2026-12-15，G3 规划已确认。本轮授权限 TASK 2.5 及必要的定向验证和小范围整改。分支 `feature/memory-v2`，HEAD `f3033a0e064df036d9fcd3ba28b65e7a1a2ea75e`。起始 10 个业务文件匹配 MEM-03D 哈希 `78667804f1666af5d70fcbbeba12bbbad282b3dc2763eb152790f3ead1ddef86`。最终候选按 1.1 算法对 `src/`、`frontend/`、`docs/` 下 12 个变更文件计算 SHA-256 为 `6744eca44d9f83a6cc478332af51cc61807a59a07034e92e003493ee5204c1bc`，任务记录另行审阅。
- 修正 DatabaseIT 的既有轮次用例仍模拟旧召回重载的问题，复用正式 TurnService、异步 TurnExecutor、MemoryRecallService、PostgreSQL/pgvector、RagService 和 AnswerGenerator。用 Mock Chat、Embedding 和定向故障注入验证原问题、历史取样、切换话题不拼接历史、阈值未命中时不走有效向量条目的关键词补偿、部分向量不可用时混合召回、账号开关和跨账号隔离。验证初始账号读取故障、账号不存在和程序缺陷进入 FAILED，条目读取和最终核对故障继续交付空记忆。确认实际注入节选、引用对应该轮 Evidence、历史 Trace 在记忆编辑、停用、删除后保持快照，取消无交付。更新 Evaluation 召回及诊断说明，沿用 F07 日志与 Evaluation 方案。
- Maven 首轮定向 140 项中 139 项通过，1 项因上述旧重载桩断言失败。修正并格式化后单独复跑该轮次用例通过。合并有效结果为 140 项通过，0 错误、0 跳过。DatabaseIT 七项覆盖离线三种模式、单条恢复、语义资格及并发核对、V19 升级与历史 Trace、异步多轮交付。RetrievalServiceIT 的混合检索轮次通过，另覆盖 AnswerGeneratorTests、ConversationApiTests、TurnTraceTests、ModelCancellationTests、MemoryRecallServiceTests、MemoryAbPreflightTests、MemoryRecallEvaluationTests、CitationValidationTests、RagApiTests 和 RagTraceTests。Spotless、严格 OpenSpec Validate 及 Git diff 空白检查通过。复用 MEM-02 的向量管理、前端与提交代次证据，以及 MEM-03D 的本地 HTTP 取消与页面证据。
- MEM-03 Spec Compliance 自检通过。D4/Delta 查询与语义资格对应 Query Builder、轮次输入及 pgvector 验证。D5/Delta 预算、注入顺序和 Prompt 裁剪分别由共享预算、AnswerGenerator 及轮次快照证据覆盖。D6/F03 的并发失效、无回填、故障分类和取消分别由候选复核、轮次终态及本地 HTTP 桩证据覆盖。D7/F07 的原 Evidence、单轮行为、历史及实际 MemoryTrace 兼容由 RAG、迁移和轮次回归验证。向量管理沿用 D1–D3 及 MEM-02 的证据。TASK 2.5 完成，进度 10/15，待 MEM-03 人工阶段评审。
- 真实召回质量与 V1/V2 对照、实际 Token、性能、模型计费、供应商侧取消、MEM-02E 的三个浏览器异常场景、目标部署代理超时、全量工程回归和最终 FULL Code Review 均待后续验证。最终有效性以核对时的数据库快照为准。模型交互仅使用 Mock 或本地 HTTP Stub。候选保留在工作区。

- P2 定向复测在 PostgreSQL/pgvector 用 latch 暂停 Query Embedding，提交两条 PENDING→READY 写回后释放。当关键词匹配时，低相似度条目被排除，高相似度条目参与语义召回。另核对由 READY 转为不兼容的主题恢复关键词资格，剩余 PENDING 可召回，每轮只调用一次模型。复跑精确召回、最终并发核对与多轮交付两个数据库用例，以及 MemoryRecallServiceTests 14 项。定向共 17 项通过，0 失败、0 错误、0 跳过。首次编译发现共用数据库读包装器仍固定返回 ID 列表，改为保留元素类型后通过。

### MEM-03 阶段审查与收尾

- 2026-12-15，按项目 Code Review Skill 执行 STANDARD 审查及整改增量复核。范围为 `enhance-memory-recall` TASK 2.1～2.5，比较基线 `35764896b3941271a621ebc694b989b3b00bd913`，分支 `feature/memory-v2`，提交前 HEAD `f3033a0e064df036d9fcd3ba28b65e7a1a2ea75e`。起始工作区与 MEM-03E 候选一致。提交候选按 1.1 算法对 `src/`、`frontend/`、`docs/` 下 16 个变更文件计算 SHA-256 为 `f035fc51145d803dd2e2ec13177ba680d09f71b2f953fcad95ce340cfd2b9796`。阶段记录随候选提交。
- P2 已关闭，无新增 Finding。复核 D4 的正常未命中、D5 的排序和预算、D6/F03 的故障降级与最终有效性核对、D7/F07 的输入及 Trace 边界。阈值判定和关键词排除共用搜索时快照，资格预查仅决定是否调用 Embedding，最终核对继续按原规则剔除变化候选。TASK 2.1～2.5 的适用场景及证据通过 Spec Compliance 复核。复用 MEM-03A～E 其余有效证据。Spotless、严格 OpenSpec Validate、阶段及提交差异空白检查通过，提交文件中未发现凭据、本地配置或实验产物。
- MEM-03 阶段关闭，OpenSpec 进度 10/15。真实 V1/V2 召回质量、实际 Token／性能／计费、供应商侧取消、MEM-02E 三个浏览器异常场景、目标代理超时、全量工程回归和最终 FULL Code Review 留待 MEM-04。MEM-04 仍须独立实施授权。

## 3. MEM-04 Evaluation 与最终工程验收

- [x] 3.1 MEM-04A 依赖 MEM-03。建立隔离虚构语料、三类 Gold、6 道历史和 30 道新增的 12/18 划分，按 D8 核对分布与独立集指标覆盖。经人工核对冻结数据、标签和划分，保护历史材料。
- [x] 3.2 MEM-04B 依赖 04A 和当次 LIVE 授权。按 D8 实际预算生成真实向量，本地校准并冻结阈值，执行独立集 S0/V2 对照及代表性 S4，用边界用例验证两项和大于 0、双零、任一项未定义（含有 REQUIRED 但无召回及无 REQUIRED）和 Macro 纳入规则，确认 V1/V2 使用相同口径。记录三阶段指标、逐题结果、有效和未定义样本数、必要记忆完全漏召回样本数、调用与成本，检查全部召回门槛和历史回归。
- [x] 3.3 MEM-04C 依赖 04B 和 Chat LIVE 授权。按 8 题三组、共计划 24 次 Chat 执行并完成人工盲评和 Evidence/引用核对，记录性能、费用及所有质量门槛。未达标保留首次结果，最多一次有依据的有限整改。需要额外 LIVE 或预算变更时先授权，仍不达标交人工决定。
- [x] 3.4 MEM-04D 在 04B、04C 的最终候选上执行全量工程回归和本地浏览器核心功能验收。Docker 在授权范围内，浏览器 LIVE 单独授权及核算。核对迁移、模型关闭、保存与恢复、召回、取消、快照及实际交付，记录通过、失败、跳过和未验证项。
- [x] 3.5 MEM-04E 依赖 04D。对完整分支执行归档前 FULL Code Review、Spec Compliance、严格 OpenSpec Validate 及完整 diff 检查。整理相关文档、证据、候选标识和剩余风险，按实际结果报告交付准备状态。

### MEM-04A 人工审阅候选

- 2026-12-15，`enhance-memory-recall`。本轮授权限 TASK 3.1 候选准备、人工审阅材料和离线校验。分支 `feature/memory-v2`，基线 `c9847ae9c4a2b91e28e2b27dc65d8a26afaea381`，起始工作区干净。本轮无提交。
- [逐题人工审阅材料](../../../../evaluation/memory-v2/review.md) 对应 `evaluation/memory-v2/` 中的 32 条隔离虚构记忆及 6 道历史、12 道调参和 18 道独立验收题。历史 MEM-05A/B 材料保持原样。两新增集合共享同一语料快照，正相关主题记忆无交集。历史三类 Gold 映射单报。
- 候选 SHA-256 为 `09984b2cd1247a14396fa17bb4742e957b887d116cc4b2c2f93f6af8931850d8`。按 `cases.json`、`corpus.json`、`review.md` 字典序计算各文件原始字节的 SHA-256，按「小写十六进制摘要、两个空格、文件名、LF」拼接 UTF-8 清单，再对清单取 SHA-256。该标识用于人工审阅，数据、Gold 和划分待确认后冻结。
- 离线 Python 断言通过，核对 JSON、条目与题号唯一性、标签闭合及引用、历史题和原 Gold 正例映射、语料与场景计数、调参与验收集的正相关主题分离、字面无关键词、预期空主题、S4 样本及逐题材料一致性。人工自检覆盖 D8 的场景语义、V1/V2 共用输入及 F08 口径。历史目录相对 HEAD 无差异，严格 OpenSpec Validate 和差异空白检查通过。
- Embedding、Chat、Rerank 和 Judge 调用均为 0。本轮验证限离线资料，真实召回、注入、质量门槛、工程回归和浏览器验收留待对应任务。TASK 3.1 保持未勾选，进度 10/15。下一步是人工确认具体候选，完成数据、标签和划分冻结后才可关闭 TASK 3.1。TASK 3.2 须独立授权实施及当次 LIVE 请求。

### MEM-04A 语义审阅整改

- 2026-12-15，按人工裁决整改候选 `09984b2cd1247a14396fa17bb4742e957b887d116cc4b2c2f93f6af8931850d8`。更新 Q02/Q03/Q05 的新增历史映射，以及 M03/M06/M16/M18/M19/M23/M27 的题意或 Gold。M27 复用现有记忆 217 作为近似干扰，其 IRRELEVANT 标签由默认改为显式，203 仍为 REQUIRED。保留 M26 的 V1 字面命中反向对照。语料、样本划分、D8 门禁和 MEM-05A/B 原始材料均保留。
- 新候选 SHA-256 为 `8fe6811f26d86a79326ccee0bab8c4c146ed5cd98135a9739e2229fdde59e1b5`，采用上节同一算法。核对受影响题的 History、语料、标签和理由。离线完整性检查通过。调参集主题 REQUIRED 题为 10/12，独立集为 12/18，V1 静态命中至少一条必要主题分别为 4/10 和 4/12。预期空主题分别为 2/12 和 4/18。审阅材料记录 M05/M09、M22/M30 的集内重复权重及专项分布限制。
- 严格 OpenSpec Validate、Git diff 空白检查和历史材料差异检查通过。定向复核未见新增实质问题。本轮无模型调用或提交，TASK 3.1 保持未勾选，进度 10/15。等待最终人工确认本候选后再冻结，TASK 3.2 仍须单独授权。

### MEM-04A 冻结与验收

- 2026-12-15，`enhance-memory-recall`。人工确认 Gold 整改验收通过，并批准冻结候选 `8fe6811f26d86a79326ccee0bab8c4c146ed5cd98135a9739e2229fdde59e1b5`。本轮授权覆盖 TASK 3.1 冻结、关闭和本地提交。分支 `feature/memory-v2`，核对基线 `c9847ae9c4a2b91e28e2b27dc65d8a26afaea381`。
- 冻结范围为 [语料](../../../../evaluation/memory-v2/corpus.json) 中 32 条隔离虚构记忆、[题目与 Gold](../../../../evaluation/memory-v2/cases.json) 中 36 题的题干、历史、三类 Gold 与划分，以及 [人工审阅证据](../../../../evaluation/memory-v2/review.md)。三文件字节与获批候选一致，采用上节原始字节 SHA-256 及 UTF-8/LF 清单算法。目录内 Git 属性确保检出仍使用 LF。

```text
d7c8e33da53e5e7b2fcf7b4d15d86a320ed5e8ef58aa3f9abccc49f78350f641  cases.json
8f19294840d149d0cd27b73c103bb42dff180438cf99be2af4ae1036a03790c2  corpus.json
961fa6b383ceebdbd6569de9bae4ab075c845eb56e692dd1cfb09583ead4dc61  review.md
```

| 划分 | 题数 | 含主题 REQUIRED | 仅含主题 OPTIONAL | 预期空主题 |
| --- | ---: | ---: | ---: | ---: |
| 历史（单报） | 6 | — | — | — |
| 调参 | 12 | 10 | 0 | 2 |
| 独立验收 | 18 | 12 | 2 | 4 |

- 复用上两节语义审阅与离线校验证据，本轮重算冻结哈希并复核统计。MEM-05A/B 原始材料与规划基线及本轮 HEAD 均无差异。保留历史二元 Gold、历史报告、V1/V2 同口径对照，以及专项分布和 M05/M09、M22/M30 对逐题宏平均的重复权重说明。
- TASK 3.1 验收通过，进度 11/15。严格 OpenSpec Validate、完整暂存差异审阅和空白检查通过。获批审阅材料的原始末尾空行按文件保留，其他空白检查照常执行。冻结范围限数据及审阅证据，D8 指标和门禁沿用已确认版本。模型调用为 0，相似度阈值待 TASK 3.2 在独立实施及当次 LIVE 授权下校准后冻结。

### MEM-04B 离线准备

- 2026-12-15，分支 `feature/memory-v2`，基线 `61bae1b6ecfa26d672997fb3784a7d137b869ea9`，起始工作区干净。当次授权仅覆盖 TASK 3.2 的离线评估器、定向验证和 LIVE 计划。冻结数据 SHA-256 原样核验通过，历史 MEM-05A/B 文件相对基线无差异。
- 测试范围内新增五个 Java 文件，复用正式 Memory 查询构建、预算、最终核对及 Prompt 裁剪。S0 逐题复现历史关键词 ID 及顺序；S1/S2/S3 仅在调参集扫描七档阈值；独立集用冻结 S3 与 S0 对照，M14 单独验证 S4。LIVE 回放使用本地 pgvector 相似度与生产预算，注入阶段使用固定离线上下文和本地 Chat 桩。三阶段分别输出逐题及分场景结果、定义样本、完全漏召回、Macro/Micro、空主题准确率和含全局的无关注入比例。
- [LIVE 实验计划](../../../../evaluation/memory-v2/mem-04b-live-plan.md) 记录请求口径、命令、冻结与失败处理。预计调参 18 次、独立验收 18 次、历史 7 次、S4 新增 0 次，共 43 次和 70 个输入条目，预计 MEM-04 余 57 次。本轮真实调用为 0，实际仍余 100 次。
- 离线候选 SHA-256 为 `0e9281870f7cee4a4cc7e3db080a4ca7edd544a6a8c6703bb9649e70465f4f31`。取本轮测试目录下 `MemoryEvaluation*.java`、`MemoryV2*Tests.java` 与 LIVE 计划共六个文件，按仓库相对路径字典序对 LF 规范化内容逐文件取 SHA-256，按「摘要、两个空格、相对路径、LF」拼接后再取 UTF-8 字节摘要。
- D8 指标边界、冻结数据回放、真实本地 pgvector 打分及现有 Recall、Prompt 和历史预检共 30 项通过。生产 Mapper 的定向 DatabaseIT 另 1 项通过。Spotless、严格 OpenSpec Validate、Git 差异及空白检查通过。未取得真实供应商向量、费用或 D8 LIVE 质量结果，计划中的相似度阈值仍待调参。TASK 3.2 保持未勾选，进度 11/15。下一步仅在当次授权下执行调参阶段，冻结策略与阈值后再进入独立验收。

## Workflow follow-up

Checklist 完成后按项目门禁申请 G4，再按授权执行 Main Spec 同步、Archive、归档后增量复核及 Git 合并。

### MEM-04B LIVE 调参预检

- 2026-12-15，授权范围限 TASK 3.2 第一阶段，DashScope `text-embedding-v4` 最多 18 次。分支 `feature/memory-v2`、HEAD `61bae1b6ecfa26d672997fb3784a7d137b869ea9`、六文件离线候选及三文件冻结数据摘要均与交接一致。
- 核对 [LIVE 计划](../../../../evaluation/memory-v2/mem-04b-live-plan.md) 所列命令和入口。计划为 3 次记忆批次和 15 次去重 Query，配置为 1024 维、FLOAT、30 秒超时、SDK 零重试。入口直接构造 Embedding 客户端，Chat 使用本地桩。项目 pgvector 镜像已在本地。
- 当前执行环境的 `DASHSCOPE_API_KEY` 缺失或为空，预检停止。LIVE 命令未运行，`target/mem-04b-live` 未生成。实际请求、成功、失败和发送条目均为 0，调参阶段余 18 次，D8 总预算余 100 次。无用量、计费确认、向量缓存或实测指标。策略和阈值待审批，TASK 3.2 保持未勾选，进度 11/15。

### MEM-04B LIVE 调参结果

- 2026-12-15，复核分支、HEAD、离线候选和冻结数据摘要，与前述预检一致。按授权从本地配置读取凭据，在同一进程中传入 Maven 子进程环境变量。
- 执行 `mvn '-Dtest=MemoryV2EmbeddingExperimentTests#runsExplicitlyAuthorizedPhase' '-Dmemory.eval.phase=tuning' '-Dmemory.eval.live-authorized=tuning' '-Dmemory.eval.output=target/mem-04b-live' test`。实际使用 DashScope Embedding 和本地 pgvector，1 项通过，0 失败、0 错误、0 跳过。运行日志在 `target/mem-04b-tuning.log`，账本在 `target/mem-04b-live/requests.jsonl`。
- 18 次尝试全部成功，3 次记忆批次共 24 条，15 次 Query 共 15 条。Usage 合计 1035 Token，调用累计 5814 ms，中位 141 ms，最大 2505 ms。Maven 耗时 47.220 s。实际计费未确认。调参余额 0 次，D8 总预算余 82 次。真实 Chat、Rerank 和 LLM Judge 均为 0。
- `target/mem-04b-live/tuning-report.json` 包含三阶段、七档阈值、逐题和分场景汇总，SHA-256 为 `daadc158d36daa2aa88ad4823fdddce5d701110efbb8aa2e10609aa1515c4888`。向量缓存 `tuning-vectors.json` SHA-256 为 `df3ca6b41acce1aef42215dcb7c7a49a1c4e6f2646db1a32c178bd351f5aea53`。
- 推荐保留 S3 / 0.60，待人工审批。在三阶段的主题 Macro P/R/F1 均为 90%/90%/100%，S0 为 80%/40%/100%。必要主题完全漏召回从 6 题降至 1 题，离线无关注入从 94/101 降至 34/46。S3 的 0.55 与 0.60 在本集主题结果相同。S2 / 0.55 补回 M05，但 M07 引入旧主题 211。S3 / 0.60 的 M10 仍误召回 211，正确空主题仅 1/2。S3 / 0.75 虽达到 2/2，Required Recall 降至 30%。D8 的业务 Macro F1 提升和空主题表现是剩余风险，独立验收尚未执行。注入证据使用空 Evidence、助手占位历史和 Chat 桩。
- TASK 3.2 保持未勾选，进度 11/15。未生成参数冻结文件。独立验收、历史组和 MEM-04C 待后续授权。

### MEM-04B 参数冻结与首次独立验收

- 2026-12-15，人工批准冻结 S3 条件式历史拼接与含边界阈值 0.60。调参 0.55 与 0.60 同表现，S2 / 0.55 在 M07 带入旧主题。已知调参风险为正式 Macro F1 增益 0 个百分点、正确空主题率 50%。在独立集调用前写入 `target/mem-04b-live/freeze.json`，SHA-256 为 `49f135d50968a23eb363c793de6d2ed3e233bbdcf186055d6719f89a0639f2c3`，并记录 `freeze-decision.md`。核对分支、HEAD、六文件候选、冻结数据、调参报告、向量缓存与原 18 次账本。
- 按 [LIVE 计划](../../../../evaluation/memory-v2/mem-04b-live-plan.md) 依次执行 acceptance 和 historical 两条 Maven 命令。同一进程从本地配置读取凭据并传给 Maven 子进程。两次定向测试各通过 1 项，均为 0 失败、0 错误、0 跳过。日志为 `target/mem-04b-acceptance.log` 和 `target/mem-04b-historical.log`。
- 原始证据位于 `target/mem-04b-live`。独立集报告 SHA-256 `bf173a51cd22cc2376980fa4c299236608856fa085bc7261947313b071199fff`，向量缓存 `fd6f4bd571023560911e47844c82ae0c7d4b57cafe5c8e4d48af9c96e5bef838`。历史报告 SHA-256 `6b27a6f3c8ad4c0e8d862922455c7eec3203acfa7e0a0db71a6d25eb69782d07`，向量缓存 `c376e625fa1fc3c07c1be3ffc815409006af808b4a2a95389860197a303a378b`。逐题与分场景保留于两份报告。
- 独立集主题候选 Macro P/R/F1 为 S0 80%/33.33%/100%、S3 81.82%/66.67%/91.67%。F1 有效／未定义为 4/14 和 8/10，Micro F1 为 47.06% 和 71.43%，必要主题完全漏召回 8 和 4 题。主题精确率、相对召回不退化、离线无关注入、正确空主题、同义与指代改善及切题均通过，召回绝对门槛和正式 Macro F1 增益失败。无关注入 S0 为 142/149（全局 141/144、主题 1/5），S3 为 55/67（全局 52/54、主题 3/13）。M16/M19/M20/M30 漏必要主题，M17/M22 附带无关主题，M27 两策略都误召回 217。S4 屏蔽 M14 的 224 向量后，关键词降级在三个阶段均保留 224，额外请求 0。
- 历史六题单报，S0/S3 主题 Macro Precision 为 60%/50%，Micro Precision 为 66.67%/60%，均无主题 REQUIRED，正式 Recall 与 F1 未定义。正确空主题 0/1 到 1/1，实际无关注入 9/18 到 9/17。
- `requests.jsonl` 记录独立 18/18 成功、18 条、392 Token、累计 5309 ms，历史 7/7 成功、13 条、256 Token、累计 3716 ms。含调参累计 43/43 成功、70 条、1683 Token、14839 ms，失败 0，D8 剩余 57 次，实际计费未确认。真实 Chat、Rerank、Judge 均为 0。
- 严格 OpenSpec Validate、冻结摘要复核及 Git diff 检查通过。证据限冻结专项样本、固定离线上下文及本地 pgvector，保留 M05/M09 与 M22/M30 重复权重。建议先人工审查真实漏召回和全局注入来源，再决定是否单独授权有限整改。D8 首次质量门禁未通过，TASK 3.2 保持未勾选，11/15。无提交，未启动 MEM-04C。

### MEM-04B 人工裁决与任务关闭

- 2026-12-15，人工验收首次独立实验与有限离线诊断，批准保留 S3 / 0.60（含边界），接受已知质量限制并关闭 TASK 3.2。D8 首次召回质量门禁仍为 FAILED，因 Required Recall 66.67% 与业务 Macro F1 91.67%（较 V1 下降 8.33 个百分点）未达门槛。V1 Macro F1 为 100%，在此集上增加 5 个百分点数学不可达。裁决只适用于本任务关闭和继续后续任务，G4 最终交付验收仍待执行。
- [正式报告](../../../../evaluation/memory-v2/mem-04b-report.md)及逐题三阶段数据、请求账本、冻结文件和证据摘要随候选保存。原始资料已迁存至 Git 忽略的 .local/evaluation/mem-04b/。诊断未发现明确实现缺陷，历史识别、全局适用性及细粒度任务相关性留待后续 Change。本轮不整改、不调参，新增模型调用 0。累计 43 次全成功、1683 Token，Embedding 余 57 次，Chat 0/24。
- TASK 3.2 已完成，OpenSpec 进度 12/15。MEM-04C 尚未启动，实施和 LIVE 调用须按其授权执行。

### MEM-04C 离线实施与验证

- 2026-12-15，G3 规划已确认，本轮仅授权 TASK 3.3 离线准备和定向验证。分支 feature/memory-v2，起始工作区干净，HEAD 5597618170682f987e1dc9395addb7b5484af92b。候选按 1.1 算法对 src/ 和 evaluation/ 下四个变更文件计算 SHA-256，得 bc830d675c25912ba3bf3273d371f396e3f92b0beebd7327b2ad4958fee5f8ab。
- 回放 MEM-04B 原始 S0 和 S3 / 0.60 候选与预算选择，冻结 8 道代表题各组共用的 Evidence 和历史，并复用 AnswerGenerator、结构化解析、引用校验及 MemoryTrace。选题、混杂因素、匿名评审、正式 D8 门禁、成本与授权后命令见 evaluation/memory-v2/mem-04c-plan.md。证据文件 SHA-256 为 6327afc6d9516d4732f1326f924e44180738cc3956bdb195eb424c066a4daeaf。离线 inputs-private.json SHA-256 为 1979b868b7f5670c5bb40ca26bacd9114abb453c204b47bd067153342d41e07e，review-example.json SHA-256 为 821cd1c6c19b121166c7e22e63758502bc6428780bb9bcb404cf5dbf02d41740。
- MemoryChatExperimentTests 两个离线方法、MemoryV2EvaluationTests 和 AnswerGeneratorTests 共 14 项通过，0 失败、0 错误、0 跳过。验证 24 组请求、实际注入、引用正反例、匿名材料、账本预算及协议错误停止。Spotless、严格 OpenSpec Validate 和 Git 差异空白检查通过。本地凭据读取以禁用 Maven 启动的方式验证。实验回放无需数据库，无 Docker 或全量验收。
- 真实 Chat 为 0/24，本轮真实 Embedding、Rerank、Judge 均为 0，累计 Embedding 43 次、1683 Token，余 57 次。首次 D8 召回质量门禁仍为 FAILED，G4 待验收，回答质量和真实账单待 LIVE 及人工评审。TASK 3.3 未勾选，进度 12/15，无提交。后续需先批准实验方案并明确授权最多 24 次真实 Chat。

### MEM-04C LIVE Chat 实验与人工评审交接

- 2026-12-15，人工验收 MEM-04C 离线准备并明确授权 DashScope qwen-plus 最多 24 次真实 Chat。分支 feature/memory-v2，HEAD 5597618170682f987e1dc9395addb7b5484af92b。启动前校验已验收候选、MEM-04A 数据、MEM-04B 归档与策略、Evidence 及冻结输入快照。目录无既有 LIVE 账本。
- 已验收离线候选 SHA-256 bc830d675c25912ba3bf3273d371f396e3f92b0beebd7327b2ad4958fee5f8ab。执行前仅补充测试执行器保存模型原始文本的能力，实际候选 SHA-256 2ced4b8a8eb384baff045e17e734267e780f5b0472a6adaf0797ae6934d8eb48，仍按 1.1 算法取 src/ 与 evaluation/ 下四个变更文件。两个离线方法复验通过。实际输入快照 SHA-256 1979b868b7f5670c5bb40ca26bacd9114abb453c204b47bd067153342d41e07e，与授权输入一致。
- 按已确认方案从本地配置临时载入凭据，在同一进程环境运行 Maven 命令：mvn '-Dtest=MemoryChatExperimentTests#live' '-Dmem04c.live=true' test。生产 AnswerGenerator、qwen-plus、温度 0.1、输出上限 1024、估算请求预算 12000、重试 0。Maven LIVE 用例 1 项通过，日志确认 24 个 HTTP 200，账本预约和完成各 24，失败、中断、重试及附加调用均为 0。
- 24 份原始模型文本与结构化答案齐全，8 个三联组完整。协议和引用校验 24/24，通过当前请求的合成证据映射，拒答 0。供应商报告模型均为 qwen-plus，Usage 可得 24/24。输入 11977、输出 1395、合计 13372 Token。生成耗时 24 项，中位 1789 ms、最近秩 P95 2731 ms、最大 3487 ms。供应商响应未提供实际金额，账单待核实。
- 本地实验归档 .local/evaluation/mem-04c/，包括原始模型文本、结构化答案、实际 MemoryTrace、用量、请求账本和复现汇总脚本。manifest.sha256 文件 SHA-256 为 a315cfe928a7ffb304f8a277e98137963d85919ca7c3f0a44b2a7aaec68832ff，已逐项校验。human-review.json SHA-256 为 34b2575041dc660305a3118c775c7b654ef83ed6a29b233f8fbb189ab584ff40。初评仅分发 human-review.json，策略映射另存 inputs-private.json。
- D8 回答质量待人工评审，机器引用通过与人工证据忠实性评价分别记录。召回首次门禁仍为 FAILED，G4 待验收。额外真实 Embedding、Rerank 与 Judge 均为 0。TASK 3.3 未勾选，OpenSpec 12/15，无有限整改、提交或 MEM-04D 实施。

### MEM-04C 回答质量辅助评审

- 本轮授权仅限两阶段离线评审与 D8 判定。分支 feature/memory-v2，HEAD 5597618170682f987e1dc9395addb7b5484af92b，LIVE 候选 2ced4b8a8eb384baff045e17e734267e780f5b0472a6adaf0797ae6934d8eb48。先校验 LIVE 归档，依据 human-review.json 固定匿名初评，再揭盲核对 24 份原始文本、引用、MemoryTrace 和账本。材料位于 .local/evaluation/mem-04c-assisted-review/，初评 SHA-256 aa8ecec917b4c903dc8293eaf4c9fa10f8b0b7fd54395dc15cf5755102074a86，揭盲报告 SHA-256 e019f147889be28da1fdc3dd5fb348a7ed000c18cc6b1c58c8d102f4293c258d。
- C 对 B 为 1/7/0，C 对 A 为 2/5/1（更好/相当/更差）。V1 对照改善数未达 3/8。机器引用契约 24/24 通过，内容忠实性存在 M17、M27 缺口。未发现 Memory 引入严重技术错误。D8 回答质量辅助判定 FAILED。M17 依实际注入的 221 从初评相当调整为更好，保留初评及理由。M27 的偏移归因与 M30 的极性歧义留待人工裁决。
- 本轮新增真实 Embedding、Chat、Rerank、LLM Judge 均为 0。生产代码、冻结输入、归档原文和正式评估规则维持原样。未运行 Maven，验证范围为归档哈希、原始文本与结构化答案一致性、账本、聚合计算、严格 OpenSpec Validate 与差异空白检查。MEM-04B 首次门禁仍为 FAILED，G4 待验收，TASK 3.3 未勾选，OpenSpec 12/15。无提交，等待人工裁决。

### MEM-04C 人工裁决与任务关闭

- 2026-12-15，人工认可八题逐题结果、盲评调整和总体统计，接受当前回答质量限制并批准关闭 TASK 3.3、允许后续进入 MEM-04D。D8 召回与回答质量门禁均保留 FAILED，生产保留 S3 / 0.60（含边界）。本次例外只适用于任务关闭，G4 仍待验收。无有限整改及重复生成。
- M17 认可实际注入的业务状态收益，具体转存队列仍缺直接证据。M27 认可 V2 对无 Memory 更差、对 V1 相当，保留两组各自缺陷及归因不确定性。M30 认可 V2 对无 Memory 更好、对 V1 相当，收益来自表达一致性。V2 对 V1 为 1/7/0，对无 Memory 为 2/5/1（更好/相当/更差）。未发现由 Memory 引入的严重技术错误。结构化协议和引用映射 24/24 通过，内容 Evidence 支持存在缺口。
- 正式报告位于 evaluation/memory-v2/mem-04c-report.md。原始资料保留于 .local/evaluation/mem-04c/，盲评和揭盲保留于 .local/evaluation/mem-04c-assisted-review/，两处均独立于 Maven target。复核了 MEM-04A 冻结数据、04B 归档及策略、04C LIVE 候选与输入、归档清单及评审哈希。复用既有工程验证，本轮检查严格 OpenSpec Validate、完整差异和空白。
- 基线 HEAD 5597618170682f987e1dc9395addb7b5484af92b，分支 feature/memory-v2。OpenSpec 13/15。累计 Embedding 43 次、1683 Token，Chat 24 次、13372 Token，Chat 授权预算已耗尽。新增真实模型调用为 0。实付费用待核实，MEM-04D 待启动。

### MEM-04D 工程回归及人工验收交接

- 2026-12-15，候选 `a1bf99803529daba762ebec0ea68a3458baa2e66`。TASK 3.4 本轮授权覆盖工程回归、隔离部署、离线性能及浏览器准备。验证结果、失败定位、复现命令及人工验收清单见 [MEM-04D 工程验收记录](../../../../docs/archive/mem-04d-engineering.md)。
- TASK 3.4 等待浏览器实测、失败用例整改授权及阶段确认，OpenSpec 保持 13/15。D8 两项首次门禁仍为 FAILED，G4 待验收。本轮新增真实模型调用 0。后续 TASK 3.5 以 3.4 关闭及另行实施授权为前置条件。

### MEM-04D 有限整改复核

- 候选仍为 `a1bf99803529daba762ebec0ea68a3458baa2e66`。两项旧断言仍要求属性绑定阶段拒绝缺密钥。生产客户端入口的非法 URL 校验另有一项已复现 Finding，异常原因链可保留凭据。按停止条件暂停，测试和生产源码均未修改，未重新执行 Maven。详见 [工程记录与浏览器清单](../../../../docs/archive/mem-04d-engineering.md)。
- 严格 OpenSpec Validate、冻结归档清单及差异空白检查通过。新增真实模型调用 0。首轮部署及离线性能证据保留。浏览器验收准备受工程回归阻断，G4 待批准，D8 两项门禁维持 FAILED。TASK 3.4 未勾选，13/15，无新提交。

### MEM-04D 授权修复与完整回归

- 基线 `a1bf99803529daba762ebec0ea68a3458baa2e66`，验收候选 SHA-256 `97b95d553cbdb0aeeea1a5ec0e9cfdc00f220965c93aba1eca3f45a6a0d38f68`。P2 异常原因链泄露 Finding 已关闭，完成两项旧断言及 LIVE 预检整改。STANDARD 增量审查无新增 Finding。定向 41 项通过，0 失败、错误和跳过。
- 同一次隔离 `mvn -B verify` 为 BUILD SUCCESS。Surefire 786 通过、0 失败、0 错误、13 跳过。Failsafe 66 通过、0 失败、0 错误、0 跳过。Spotless、严格 OpenSpec Validate、冻结与归档摘要及空白检查通过，新增真实模型调用均为 0。
- V20 部署验证通过，离线性能达软目标，独立 JAR HTTP 启动及真实端到端性能留作限制。D8 两项 FAILED 和人工裁决保持，G4 待批准。等待 [浏览器人工验收](../../../../docs/archive/mem-04d-engineering.md#浏览器人工验收清单)，TASK 3.4 未勾选，13/15，无新提交。

### MEM-04D 原开发环境功能验收与关闭

- 按收尾授权复用完整回归及增量审查。通过 npm dev 代理对现有 IDEA local 后端执行主题与全局 CRUD、启停、总开关、单条生成及批量补齐。临时记录已清理。Conversation 与 MemoryTrace 复用 MEM-03 和 MEM-04C 证据。详见 [工程验收记录](../../../../docs/archive/mem-04d-engineering.md)。
- 原库 V20 已成功应用，升级前备份未核实。本轮无迁移重放。接受剩余浏览器和性能限制，关闭 TASK 3.4，OpenSpec 14/15。

### MEM-04E 最终工程验收

- P2 规范完整性 Finding 已关闭。补回两项原有场景并逐项复核全部 MODIFIED Requirement。沿用 FULL 审查和 MEM-04D 工程证据，严格 Validate、冻结证据复核及 Git 空白检查通过。
- TASK 3.5 完成，OpenSpec 15/15。S3 / 0.60 及 D8 两项 FAILED 保留。最终交付限制和待人工裁决事项见 [MEM-04E 最终工程验收](../../../../docs/archive/mem-04e-final-review.md)。
