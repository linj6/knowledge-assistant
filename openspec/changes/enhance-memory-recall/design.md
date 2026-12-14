# Design

## Context

V1 的 MemoryService 和 MemoryRecallService 管理账号级条目及规则召回。TurnExecutor 使用已校验的异步任务身份，在 RAG 前加载 generationHistory 并召回。AnswerGenerator 按完整请求裁剪，已交付的可回答消息保留实际 MemoryTrace。现有 QueryEmbeddingService 已校验 text-embedding-v4、1024 维、FLOAT、SDK 零重试及无活动事务。当前最高迁移为 V19。产品范围见 [Proposal](proposal.md)，行为见 [Delta](specs/long-term-memory/spec.md)。

## Goals / Non-Goals

在 PostgreSQL 内实现有界、账号隔离的精确召回，用事务与代次保护同步生成，复用模型、取消、预算和 Trace 基础设施。向量生命周期留在 Memory 内，Conversation 仅适配输入和交付。沿用 Proposal 的非目标，保留现有导入批量 Embedding 主流程和 RAG 证据契约。

## Decisions

### D1 · 存储

在 `user_memory` 增加可空 `embedding vector(1024)`、非空 `embedding_status VARCHAR`、可空 `embedding_model VARCHAR`、可空 `embedding_updated_at TIMESTAMPTZ`、非空 `embedding_revision BIGINT`。READY 必须带合法向量、模型和成功生成时间，其他状态三项均空。NOT_REQUIRED 仅用于全局，PENDING 表示待生成，FAILED 仅用于实际尝试失败。启停独立。使用 Java 校验及必要 CHECK，无触发器及额外数据库状态。保留 owner、唯一约束和用户启用索引。账号最多 50 条，精确查询无需新增表或向量索引。普通 CRUD 和列表不读完整向量，专用 Mapper 使用 VectorSchema、VectorTypeHandler 查询和写回。生成与恢复不修改业务 updated_at。

### D2 · 共享能力与事务边界

从 QueryEmbeddingService 提取共享单文本能力，保留原入口，给历史补齐提供有限批量方法。复用 ModelConfiguration、ModelResponseChecks、ModelFailures，使用可选依赖。**F04** 模型关闭、未配置或未获得线上调用授权时，条件化 Embedding Bean 缺失不阻止应用启动，Memory CRUD 和规则召回仍可用。不发起新的 Memory 专用模型调用，未发起生成的待生成主题保持 PENDING，已有有效向量保留。账号开关开启时，全局规则召回照常执行，主题走原问题关键词降级。保持 Memory Query 和 RAG Query 独立，不引入缓存或跨模块向量协议。

输入为规范化正文。存在有效关键词时追加换行和 `关键词：`，其后按英文逗号拼接去首尾空白、去空项后的关键词。无关键词只发送正文。排除类型、ID、时间、状态等内部字段，无 Chat 改写或 Chunk 切分。校验实际客户端配置及模型标识、返回数量、批量 index、维度 1024、有限值及非零向量。复用 30 秒配置与 SDK 零重试，不设即时重试、熔断或专用线程池。

使用 TransactionTemplate 保存原始业务记录和初始状态，保留账号行锁与并发容量约束。确认真实提交且远程调用段无活动事务、连接或行锁后，再同步调用。默认传播可能加入外层事务，不能把 execute 返回当成提交证明。实施须验证实际事务边界并阻止外层事务包住远程段。调用前检查归属、总开关、单条启用、主题、生成资格、授权和 revision。远程返回后独立短事务条件写回。

### D3 · 生命周期、代次和补齐

创建 API 可选 enabled，默认 true。全局保存为 NOT_REQUIRED，主题初始化 PENDING。最终 Embedding 输入变化或全局与主题转换在业务事务内原子清除旧向量，分别进入目标范围应有状态。主题间转换且输入相同、无关字段修改及规范化后输入等价均复用有效向量。停用保留向量，重新启用 READY 复用，PENDING 或 FAILED 可按资格尝试一次。重复提交启用状态不触发。物理删除连同向量删除，历史快照保留。

- **F01** 使用短事务行锁和 revision。新建为 0，输入或范围改变、既有不可用记录分配新尝试时递增，一次修改兼生成仅分配一次。普通启停、有效复用、成功失败写回不递增。批量先在短事务确定各自代次。成功和失败均按 userId、memoryId、revision、PENDING 条件更新。禁止 INSERT/UPSERT。条件未命中正常作废，无即时重试，允许低频重复调用。
- **F02** READY 还须向量有效且模型兼容才可用。不可用时走关键词，产品显示语义不可用，显式恢复可清除旧值并分配新代次，普通读和召回不改状态。未实际调用保持 PENDING，不标 FAILED。
- 单条恢复有效 READY 幂等返回。批量限本账号已启用 PENDING 主题，每次仅一批，最多 10 且受已核实客户端和供应商上限约束。整个批次结构非法时拒绝结果，各条按代次条件处理。不开机生成、迁移生成、会话惰性补齐或启用后全量补齐，无循环及 FAILED 自动重试。

### D4 · 主题召回

MemoryRecallRequest 含 userId、query、recentUserQuestions，原 recall(userId, question) 委托统一入口，返回 List<RecalledMemory>，不依赖 Conversation、Study 或 Training 实体。复用 generationHistory，最多两条非空且不重复的近期用户问题，由近到远。以可解释、可测试的确定性规则识别指代、省略、连续学习和话题切换。输入上限沿用 800 码点，先保留当前问题并舍弃较远历史，当前问题超限则取前 800 码点。无新增历史查询、独立 Chat 意图或二次 Embedding。历史回答、Evidence、Memory 与 RAG Rewrite 均不进入此查询。

账号内先限定 owner、enabled、主题、READY、向量非空和模型兼容，再按精确余弦 similarity = 1 - distance 过滤阈值，按 similarity、updated_at、id 降序。允许最多账号容量的防御性 LIMIT，无独立 TopK。无有效主题向量时跳过 Query Embedding，否则每轮最多一次。初始可配置阈值 0.60，MEM-04 调优后冻结。

正常路径仅让无有效向量或不兼容记录参加关键词降级，低于阈值的有效 READY 保持未命中。模型不可用、无有效向量或语义路径发生已识别故障时，全部启用主题可走 V1 字面匹配，始终使用原问题。语义优先，关键词按更新时间和 ID 降序，按 ID 去重，无虚拟分数。内部区分 GLOBAL_RULE、SEMANTIC、KEYWORD_FALLBACK，模型数组仍为 type/content。

### D5 · 候选选择与注入

全局候选按回答偏好、背景排序，组内更新时间、ID 降序。先按独立全局上限选择，再让主题使用剩余总量。默认总上限 10 条/1,000 Token，全局 3 条/300 Token，无 topic 配额。全局剩余可让给主题，反向不共享。估算使用 TokenEstimator 和实际可见完整 JSON 数组，含结构、分隔及转义，复核全局子集及最终合并数组，逐条超出跳过，不摘要或截断。最终注入顺序为回答偏好、语义、关键词、背景。AnswerGenerator 维持完整预算、输出预留、History/Evidence 优先、尾裁剪和 Prompt 回退，无回填。MemoryTrace 使用实际注入结果。

在 `assistant.memory.recall` 下约束 `max-memories` 为 1～10，`estimated-token-budget` 为 1～1000，`global-max-memories` 为 0～总条数，`global-estimated-token-budget` 为 0～总 Token，`similarity-threshold` 为有限的 0～1。全局任一上限为零时无全局注入。

### D6 · 故障、核对及取消

初始账号或 Memory 总开关读取失败沿 V1 契约传播至 Conversation 轮次失败路径。已启用记忆条目查询发生可识别存储故障时返回空记忆，继续核心问答。已识别 Query Embedding 超时、拒绝、限流、非法向量及可恢复 pgvector 资源故障进入关键词路径。正常无命中保持正常。身份不存在、权限、SQL 语法、未预期映射、NPE 和不变量破坏保留原错误路径。服务负责分类，调用方保留必要兜底，禁止无条件捕获并吞错。

**F03** 选择后用一次有界查询核对开关、owner、存在性、enabled、type、content、keywords、revision 及语义候选有效兼容向量。最终核对发生可识别存储故障时丢弃全部候选并以空记忆继续，条目变化则剔除，无回填。revision 不能代理业务字段检查。入口、发请求前及末尾检查开关，采用检查点保证。已经发出的持久化请求允许按代次写回，关闭期间不参与召回。

调用前后及必要业务边界复用 Conversation 取消检查，取消优先，不吞 CancellationException，保留或传播中断。客户端、供应商在途终止及计费不作保证。每轮、每次单条和单次批量的模型调用各最多一次，无替代模型或后台重试。

诊断记录阶段、跳过和降级原因、分类型候选数、预算选择和估算、注入数、Query Embedding 次数及耗时、适用 ID/revision、模型、原异常类型、受控栈及可取得 HTTP 状态、供应商错误码和 Request ID。区分正常未命中、跳过、故障、并发失效、取消和缺陷。过滤正文、问题、向量、凭据及未经处理的供应商响应，避免重复记录。

### D7 · 管理、交付与外发

TurnExecutor 在原位置装配召回，沿用异步生命周期、RAG Rewrite、检索、Evidence 与结果持久化。仅 Conversation 接入。MemoryResponse 扩展产品语义状态，不暴露内部向量属性。候选路由为 POST `/api/v1/memories/{id}/embedding/regenerate` 与 POST `/api/v1/memories/embeddings/backfill`，MEM-02D 按现有命名规范核定。单条无请求体，复用 MemoryResponse，账号取自会话。批量 attemptedCount 等于 readyCount、failedCount、skippedCount、unconfirmedCount 之和，按实际纳入模型请求计数。remainingPendingCount 无法确认时可为空。

**F05** 业务事务成功和语义结果分别表达。以统一 Result 的 data 承载产品状态。语义写回或读取无法确认时，候选字段为 embeddingStatus=null、embeddingStatusConfirmed=false、operationWarning=MEMORY_EMBEDDING_STATUS_UNCONFIRMED。正文是已提交快照。原业务事务失败沿用原失败契约，并发删除按不存在。无需第五种持久状态。

Memory 页面保留 CRUD 和开关，增加待生成、就绪和不可用提示、简单汇总、单条及一批补齐入口。全局不显示向量状态，READY 与启停独立，不兼容视为不可用。关闭或停用时不可主动生成。使用 loading、真实文案和结果，完成后刷新，不自动循环或重发超时 POST，断网引导刷新。筛选可选。保持 Docker Desktop 中间件、IDEA 后端和 npm dev 前端方式。

**F07** 保持 chat_message.memory_trace 协议、实际 ID/type/scope/content、历史兼容，无专用迁移及逐条候选或分数。优先尝试在现有 RAG Trace 增加召回耗时、结果类型、Embedding 调用次数、语义和关键词命中、选择及实际注入数。若需大改生命周期、持久化或公共接口，改用日志和 Evaluation 并记录原因。trace-context 行为保持现行。

页面说明实际注入类型及正文可发送 Chat，主题正文和关键词、当前及必要近期用户问题可发送 Embedding。请求排除内部 ID 元数据，关闭后禁止启动新 Memory 模型调用。使用既有账号开关和模型授权。

### D8 · Evaluation 与验收

分开报告确定性工程测试、真实 Embedding、真实 Chat、浏览器与最终验收。Mock 覆盖机制，LIVE 评估质量，分别保留证据。

- 语料为隔离虚构账号，建议 32 条，回答偏好/背景/学习目标/技术偏好/学习状态/其他分别 4/4/6/6/8/4。共 36 道，历史 6 道单报，新增 30 道分 12 调优及 18 独立冻结验收。新增覆盖直接匹配 4、同义/中英文/缩写 6、指代省略 6、话题切换 4、相近干扰 4、无相关 4、无关键词 2。验收集须覆盖关键指标。REQUIRED、OPTIONAL、IRRELEVANT 的 Gold 与划分先人工核对再冻结，保护 MEM-05A/B 原文和历史 Gold。
- S0 为 V1 关键词及原预算，S1 当前问题、S2 固定历史、S3 条件历史，S4 部分向量不可用的关键词降级。调优有限比较 S1～S3 的预算前主题质量，验收比较 S0 和正式 V2，以代表性迁移样本验证 S4。用同一批向量本地扫 0.50、0.55、0.60、0.65、0.70、0.75、0.80。调优后冻结参数，首次失败留档，必要时用新独立样本，避免在验收集上反复调参。
- **F08** 分 Candidate Recall、Budget Selection、Actual Injection，报告 Macro、Micro、逐题和有效样本数。Precision 为召回 REQUIRED+OPTIONAL 除以全部召回，Required Recall 为召回 REQUIRED 除以 Gold REQUIRED。无召回时 Precision 未定义，无 REQUIRED 时 Required Recall 未定义。逐题业务 F1 在两项均有定义且和大于 0 时取调和平均，两项均为 0 时记 0，任一项未定义时 F1 未定义。有 REQUIRED 但无召回时 Precision 未定义、Required Recall 为 0、F1 未定义。Macro F1 对有定义的逐题 F1 取算术平均，报告有效样本数、未定义样本数、必要记忆完全漏召回样本数及逐题结果。No-hit Accuracy 报通过数及总数，无关注入报数量和比例，成本按实际 Memory JSON 估算。用相同语料、Gold 和口径重跑 V1，历史 54.17%/90% 仅供追溯。
- 18 道主要门禁为主题候选 Macro Precision ≥75%、主题 Macro Required Recall ≥80% 且较 V1 下降 ≤5 个百分点、主题业务 Macro F1 较 V1 提升 ≥5 个百分点、实际无关注入比例 ≤V1、无相关主题正确空结果 ≥75%。同义和多轮指代须明确改善，话题切换不得出现系统性旧主题误召回。
- 预选 8 题各做无 Memory、V1、V2，共 24 次 Chat。固定问题、History、Evidence、qwen-plus 和采样配置，说明实际 Prompt 版本差异，避免各组重复检索、Rerank 或 Rewrite。人工尽量盲评技术正确性、证据忠实、完成度、个性化、干扰及表达。V2 对 V1 至少 3/8 更好、至多 1/8 更差，对无 Memory 至少 2/8 更好、至多 1/8 更差。无 Memory 引入的严重技术错误，Evidence 与引用契约通过。小样本不作统计显著性承诺。
- 软目标为正常召回中位 ≤1s、P95 ≤3s，无模型召回中位 ≤100ms，正常单条保存 P95 ≤3s，正常单批补齐 ≤5s。记录样本数、中位、最大值和适用 P95，明显超出人工分析。异常阻塞、取消不正确、调用超限仍为工程缺陷。
- 计划上限 Embedding 100、Chat 24、Rerank 0、LLM Judge 0。MEM-04 LIVE 前重新明确范围、请求预算并获授权，浏览器 LIVE 单独核算。记录调用次数、输入数、耗时、可取得 Usage、估算 Token、可计算费用及实付核实状态，估算与实付分别报告。建议产物集中于 `evaluation/memory-v2/`，阶段报告候选 `docs/archive/memory-v2.md`，保留数据冻结、校准、逐题、人工评审、调用和验收证据，排除私人记忆、凭据、临时向量与原始供应商响应。
- 使用现有 JUnit、Mockito、Testcontainers 及前端测试体系。MEM-04 集中真实语义与三组质量对照、全量工程回归、浏览器验收、FULL、Spec Compliance、严格 Validate 和证据准备。质量未达标最多一次有依据的有限整改，仍未达标提交实测结果、限制和风险由人工决定，保留原门槛。

### D9 · 交付依赖

[Tasks](tasks.md) 按 MEM-02 管理闭环、MEM-03 正式召回、MEM-04 Evaluation 与工程验收组织。MEM-02 期间可保留 V1 关键词召回。MEM-03 只确认确定性行为。G4、同步、归档、归档后复核和合并在 Checklist 完成后另行处理。

## Risks / Trade-offs

- 同步生成增加保存延迟 → 复用有界配置与一次调用，业务成功和语义状态分开，刷新确认不自动重试。
- 远程调用期间可能编辑、停用或关闭 → 条件写回与最终核对分别保护持久数据和召回交付，开关保证限于检查点。
- 规则拼接可能引入旧主题、全局配额可能挤占主题 → 在冻结验收中单列场景，报告实际预算和注入效果。
- `docs/evaluation.md` 记载历史 2026-11-26 E2E 的 Trace 无正文。当前 MemoryTrace 已携带正文，V2 沿用当前契约并兼容历史快照，无需迁移该字段。

## Migration Plan

新增候选 V20，部署时先迁移再启动读取新字段的应用。全局 NOT_REQUIRED、主题 PENDING、revision 0，保留正文、关键词、单条启停、业务时间和历史 Trace，关闭原有账号开关，迁移无模型调用。上线说明引导用户阅读后主动开启并按需补齐。如需回退，保留先前备份并验证旧应用对新增列及关闭后开关的兼容性，不改已执行 Migration 或自动恢复外发开关。

## Open Questions

MEM-02 核实最终 Flyway 版本、字段映射、实际 SDK/供应商批次、HTTP 超时语义和前端超时兼容。现有导入配置的 10 条常量可作为本地线索，供应商与客户端实际限制仍待核实。MEM-03 验证在途取消能力及 RAG Trace 最小集成。MEM-04 冻结最终阈值，测量条件历史收益、全局预算效果、模型性能与费用。若证据要求实质调整业务、关键方案、API 或验收指标，先取得人工确认，再使用原生 update-change。
