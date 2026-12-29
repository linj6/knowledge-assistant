
## Context

Training 在现有 Spring Boot 模块化单体中独立编排，复用发布快照、检索、Memory V2 和现有诊断能力。KnowledgeBaseMapper 通过行锁协调知识库删除，Study 队列拒绝策略属于 Study。

## Goals / Non-Goals

交付可恢复的训练与可追溯成果。八表承载业务事实，PostgreSQL 为权威状态，Redis 只通知取消。范围见 Proposal。

## Decisions

### 计划、纠正及报告事务

- D1 用户发起草稿。确认事务检查归属、当前状态、草稿修订和活跃执行，按稳定 key 原子切换计划与合法位置。语义替换用新 key，移除点历史与成果保留但排除于当前统计。plan_version 标识快照，draft_revision 保护草稿并发，state_version 保护业务状态，run_version 隔离 Worker。
- D2 在 Turn 的版本化 assessment JSONB 保存修订历史、评估身份、有效性、纠正原因及替代关系。原答案固定，每次正式作答至多一个有效评估修订。Mastery 记录采用的有效修订标识。事务外重判，短事务校验读取的有效依据、业务版本和执行代次，原子提交评估失效或替换、有效依据、掌握、薄弱点及成果版本递增。无有效依据时回到 UNASSESSED 并移除失效归因。COMPLETED 允许纠正且保持原状态，普通训练和改计划关闭。报告失败不回滚纠正。
- D3 Task 保存成果版本，Report 保存来源成果版本、固定计划和统计；版本不匹配即过时，质量 FULL/DEGRADED 独立。普通重新生成复用当前有效统计，DEGRADED 补充使用原固定统计，纠正后的更新重算；过时报告走第三路径。生成完成按来源成果版本条件写入，失败保留旧报告及过时标记，三种路径均为 COMPLETED。
- D4 首次确认前可取消 Task。训练开始后可暂停、恢复或提前结束，正常完成和提前结束均生成报告。Execution 取消只影响本次执行。已完成点允许历史回查和纠正，完整复训新建任务并可复用计划。

### LOCAL 删除协调及 Memory

采用 KnowledgeBase → Task → Execution → Plan/Turn → Mastery/Report 锁序。只有确实依赖 LOCAL 的有限活跃执行参与删除协调。受理、恢复、检索、注入、提交、历史回查均重验权限和文档状态。删除后快照不得继续用于模型、报告、Trace 或导出。保留显式 GENERAL 降级、暂停、提前结束。复用 RetrievalService、PublishedVersionSnapshotService，参考 DocumentQueryService.publishedEvidence。Training 自行授权，按需选择快照。Study Evidence 仅在真实共享时局部抽取。

MemoryRecallService 遵守 Memory V2 开关、归属、语义与关键词降级契约，召回只用于个性化，计量新增模型调用，不写入训练成果或以记忆推断掌握。Memory V2 既有 D8 召回与回答质量均保持 FAILED，沿用人工接受的 S3 / 0.60 配置。

降级授权事实存于 Execution 已提交结果，绑定 LOCAL Task 内稳定 point_key 和适用语义；历史 Turn/Execution 记录实际来源。跨点不传播，返回及重启重新验证；换版仅保留仍适用的授权，语义替换使用新身份。授权撤销或失效时停止后续 GENERAL 降级，重新校验 LOCAL 并按资料状态等待合法决策；已完成历史保留真实来源。

Evidence、生成反馈/讲解、Trace 与模型输入输出快照、摘要和报告沿用各自记录的 JSONB 表达内容级来源依赖，派生时继承实际输入的受限来源。读取、导出及再次注入前验证来源当前可访问性，已发布历史版本按历史回查契约判定。删除或失权时，无法安全分离的条目隐藏、停用或以仍可访问的内容重建；摘要连同其派生版本不得继续注入。保留合法原答、业务历史和不含受限正文的统计；资料访问失效不自动使掌握结果失效。纠正的评估资格和内容授权分别校验，同一摘要须同时满足两项。无需句子级血缘。

### 2.1 数据模型原则与关系

- 计划采用关系型完整版本快照；DRAFT 可编辑，CONFIRMED 内容不可直接改写。Task 指向 active_plan_version；历史 Turn 永远指向当时具体版本的模块和知识点。
- module_key、point_key 为任务内稳定逻辑身份。标题微调、描述补充、排序、移动保留身份；语义替换必须新身份；删除仅从新版本移除，保留旧记录和掌握成果。模型/客户端不能任意指定其他任务身份。Java 负责生成和验证身份，语义等价性不能完全由程序判定，确认界面明确变化影响。
- `training_mastery` 按 (task_id, point_key) 关联跨版本成果；稀疏存储。未训练且无记录默认 NOT_STARTED/UNASSESSED；开始或跳过后按需创建。不是每个新计划版本复制一份掌握记录。
- 不增独立 checkpoint、event/message、point_progress、weakness、module/topic mastery、mastery history、跨任务画像或报告历史表。现有 user_memory 属共享模块，不计入八表。
- Snowflake/BIGINT ID API 字符串传输；时间使用 TIMESTAMPTZ；JSONB 使用现有处理器及 schemaVersion；关系约束和服务端验证共同保证归属、计划版本和状态。无默认 GIN。Flyway 新版本号以 Memory V2 合并后实际版本确定，不修改已应用迁移。

```mermaid
erDiagram
 TRAINING_TASK ||--o{ TRAINING_PLAN : versions
 TRAINING_PLAN ||--o{ TRAINING_MODULE : contains
 TRAINING_MODULE ||--o{ TRAINING_KNOWLEDGE_POINT : contains
 TRAINING_TASK ||--o{ TRAINING_TURN : owns
 TRAINING_KNOWLEDGE_POINT ||--o{ TRAINING_TURN : versioned_point
 TRAINING_TASK ||--o{ TRAINING_EXECUTION : owns
 TRAINING_TURN o|--o{ TRAINING_EXECUTION : related
 TRAINING_TASK ||--o{ TRAINING_MASTERY : stable_point_key
 TRAINING_TASK ||--o| TRAINING_REPORT : current_report
```

以下字段是可恢复的**最终逻辑模型**，不是正式 SQL。原讨论未确定的列名、长度、NULL、默认值、FK 删除行为、精确索引 SQL 均标记为待核对；不补造 DDL。

### 2.2 `training_task` — 任务根实体

| 字段/逻辑属性 | 类型或职责 |
|---|---|
| id | BIGINT 主键 |
| owner_user_id（owner） | 用户归属 |
| topic, training_goal | 主题、目标 |
| initial_knowledge_level, supplemental_requirements | 可选初始水平 Beginner/Intermediate/Advanced/Auto，默认 Auto；可选补充要求。用于创建、计划生成及重新规划，与目标掌握等级独立 |
| source_mode | GENERAL/LOCAL |
| knowledge_base_id, knowledge_base_name | LOCAL 知识库及名称快照；GENERAL 无知识库 |
| status | Task 状态 |
| active_plan_version | 当前生效计划版本，确认前可无 |
| current_module_id, current_point_id, current_turn_id | 当前实际训练位置 |
| state_version | 业务状态并发版本 |
| create_request_id | 创建幂等 UUID |
| target_mastery_level | L2.7 统一默认 GOOD（L1 若有更具体规定优先） |
| completion_reason | L2.7：NORMAL/EARLY_FINISH |
| context_summary | JSONB 当前有效摘要，含版本和覆盖边界 |
| 任务级预算/累计使用 | L2.4、L2.10：跨执行累计限制与用量；物理字段待核对 |
| 任务内交互序号分配状态 | L2.10：单调递增顺序；具体列名待核对 |
| created_at, updated_at 等业务时间 | 任务时间 |

约束：GENERAL 不带 kb，LOCAL 指向合法用户知识库；当前生效计划/位置均属于该任务且版本合法。创建请求 owner + create_request_id 唯一。索引候选：owner/updated_at、kb/status。Task checkpoint JSONB 仅在现有字段无法表达时考虑，FINAL-06 优先不新增。

### 2.3 `training_plan` — 计划版本

| 字段 | 职责 |
|---|---|
| task_id, version | 联合主键候选，任务内版本身份 |
| schema_version | 结构版本 |
| status | DRAFT/CONFIRMED/REJECTED |
| draft_revision | L2.8 增量：同一草稿修订并发保护 |
| objective（目标） | 计划目标 |
| change_reason | 初始/调整原因 |
| created_at, confirmed_at | 版本创建及确认 |

计划确认与 Task.active_plan_version、合法当前位置原子更新；训练中草稿不影响旧版本，拒绝候选保持原计划。已确认快照不可直接编辑；AI 结果必须基于当前草稿修订，旧修订不得覆盖新编辑。初始阶段与训练中可用草稿数量/精确约束原文缺失，不自行设定。

### 2.4 `training_module` — 版本内模块

| 字段 | 职责 |
|---|---|
| id | BIGINT 主键 |
| task_id, plan_version | 所属计划版本 |
| module_key | 跨版本稳定模块身份 |
| title, description | 模块内容（目标描述） |
| sort_order | 顺序 |

与对应计划存在合法关联；同一版本内身份、排序满足计划合法性；具体唯一约束 SQL 待核对。

### 2.5 `training_knowledge_point` — 版本内知识点

| 字段 | 职责 |
|---|---|
| id | BIGINT 主键 |
| task_id, plan_version, module_id | 所属版本及模块 |
| point_key | 任务内跨版本稳定逻辑身份 |
| title, objective | 标题及训练目标 |
| recommended_difficulty | L2.5/L2.10 计划推荐难度 |
| sort_order | 模块内顺序 |

同一计划中的 point_key 不重复；module_id 必须与 task/version 一致；历史身份不随移除丢失。精确唯一索引与 FK 待正式 DDL 核对。

### 2.6 `training_turn` — 题目及回答轮次

| 字段 | 职责 |
|---|---|
| id | BIGINT 主键 |
| task_id, sequence | 所属任务及题目顺序（task + sequence 唯一） |
| plan_version, module_id, point_id | 具体历史计划位置 |
| parent_turn_id | 追问父轮次，同任务合法关联 |
| status | Turn 状态 |
| question | JSONB：问题、难度、内部评估要点、参考说明、引用等 |
| user_answer | TEXT 原始答案 |
| assessment | JSONB：评价、有效性、综合掌握变化、薄弱点变化 |
| feedback | JSONB 反馈及讲解相关内容 |
| evidence | JSONB 实际使用的证据快照 |
| schema_version | 轮次协议版本 |
| created_at, answered_at, completed_at | 关键业务时间 |
| 展示事件序号/时间 | L2.10 增量：题目、回答、评估分别有稳定发生顺序；具体列名未冻结 |

索引候选：唯一 (task_id, sequence)，(task_id, point_id/稳定身份关联, sequence) 支持同知识点历史。父轮次、模块、点及版本一致性由约束或服务校验。每个新问题/追问新 Turn；不创建无实际问题的占位轮次；非答题交互可记录在 Execution。

### 2.7 `training_execution` — 持久化有限执行

| 字段 | 职责 |
|---|---|
| id | BIGINT 主键 |
| task_id, owner_user_id | 所属任务及用于并发控制的归属（冗余 owner 需一致性约束） |
| turn_id | 可空，相关轮次 |
| request_id | 客户端逻辑操作 UUID |
| action | 执行动作类型 |
| status | Execution 状态 |
| expected_state_version | 预期业务版本；自身提交 Checkpoint 后同步更新 |
| current_step | 当前执行/恢复位置 |
| run_version | Worker 领取代次，防过期写回 |
| retry_of_execution_id | 用户主动重试关联 |
| input | JSONB 原始请求、自由输入等 |
| result | JSONB 已提交业务结果、后续待办、必要 Trace |
| model_usage | JSONB 调用统计及已知/未知用量 |
| budget / usage | 持久预算预占、累计次数等；物理结构待核对 |
| attempt_count | 执行及恢复计数（精确区分字段待核对） |
| deadline_at | 运行截止；累计时限语义见 L2.4/L2.10 |
| cancel_requested_at | 取消请求时间 |
| error_code, error_message | 失败诊断 |
| created_at, started_at, finished_at 等 | 队列、运行、完成时间 |
| 展示事件序号/时间 | L2.10：非答题用户输入和可展示结果的稳定顺序 |

约束与索引：唯一 (task_id, request_id)；同任务、同用户活跃状态 PENDING/RUNNING/CANCEL_REQUESTED 各由部分唯一索引保障，实际定义见 V21、V22 和 4.1；(task_id, created_at) 及扫描所需索引。L2.4 原始扫描索引列顺序、部分谓词、owner FK 原文缺失。相同请求不同内容冲突；主动重试新 ID 关联旧执行。不能通过重新创建执行绕过已消耗预算。

### 2.8 `training_mastery` — 知识点处理及掌握成果

| 字段 | 职责 |
|---|---|
| task_id, point_key | 联合主键，稳定知识点身份 |
| training_status | L2.7 增量：NOT_STARTED/IN_PROGRESS/COMPLETED/SKIPPED |
| mastery_level | UNASSESSED/WEAK/PARTIAL/GOOD/PROFICIENT |
| assessment_count | 有效评估次数 |
| latest_assessment_turn_id | 最近有效评估轮次 |
| strengths | JSONB 知识优势 |
| weaknesses | JSONB 结构化薄弱点，收敛早期 gaps/misconceptions |
| assessment_summary | 当前综合掌握判断 |
| first_trained_at, last_assessed_at, updated_at | L2.7 时间增量 |

不预插全部 UNASSESSED。有效评估与掌握更新、后续动作原子提交；同轮不得重复累计。关联最近评估必须属于同任务及相同稳定知识点。已移除知识点保留但不计生效计划统计。

### 2.9 `training_report` — 当前有效报告

| 字段 | 类型/职责 |
|---|---|
| task_id | BIGINT 主键及任务关联 |
| schema_version | INTEGER |
| plan_version | INTEGER，固定报告计划版本 |
| completion_reason | TEXT，结束原因快照 |
| report_quality | TEXT，FULL/DEGRADED |
| statistics | JSONB，Java 固定统计 |
| content | JSONB，语义分析或确定性降级内容 |
| degradation_reason | TEXT，降级原因 |
| generated_at | TIMESTAMPTZ |

首次报告与 Task COMPLETED、Execution 终态原子提交，后续处理见 D3。

### 2.10 权威数据与约束汇总

| 数据 | 权威来源 |
|---|---|
| 生效计划、当前位置 | task |
| 计划内容 | plan/module/knowledge_point |
| 原始答案 | turn 或尚未识别的 execution.input |
| 历史有效评估 | turn |
| 当前处理状态和掌握等级 | mastery |
| 当前执行步骤/后续待办 | execution.current_step/result 及已提交业务事实 |
| 当前报告 | report |
| 长期记忆 | 既有 user_memory |

不重复持久化权威状态。必要跨表关系可由 FK 或服务端验证保证，正式 SQL 必须验证迁移、新库/升级、行锁和实际索引行为。全表字段长度、NOT NULL/default/check/FK cascade、精确索引命名、完整原始 DATA-01～18 逐条原文均为【证据缺失】。本节保留已知字段、关系、索引及增量，不擅自补齐物理定义。



### 3.1 Task 状态

| 状态 | 含义 |
|---|---|
| PLANNING | 初次计划生成 |
| PLAN_REVIEW | 候选计划待用户确认 |
| TRAINING | 训练过程中，可能等待用户或有限执行 |
| PAUSED | 已暂停，保留训练状态 |
| FINISHING | 结束训练，固定报告范围及生成报告 |
| COMPLETED | 正常/提前结束且报告已提交 |
| CANCELLED | 首次计划确认前取消的终态 |

可恢复主路径：PLANNING→PLAN_REVIEW→TRAINING；TRAINING↔PAUSED；合法结束→FINISHING→COMPLETED；合法取消→CANCELLED。训练期间调整计划保持 TRAINING，旧生效版本保持有效，直到用户确认；不以计划调整把任务退回初始 PLANNING。无 Task FAILED，错误由 Execution 体现。首次确认前取消进入 CANCELLED。训练开始后，PAUSED 可恢复或提前结束，禁止取消 Task。初始拒绝保持无生效计划，可重生成或取消。任务 2.1 的已确认守卫见第 4 节。

### 3.2 Turn 状态

| 状态 | 含义 |
|---|---|
| WAITING_ANSWER | 已有真实题目，等待回答 |
| ANSWERED | 原始答案已经接受，评估处置见 §12.5（PENDING 或合法 ABANDONED，后者遵守修订后的 training-execution Requirement） |
| ASSESSED | 已完成合法评估（是否为有效掌握评估单独表达） |
| SKIPPED | 跳过题目 |
| CLOSED | 依合法规则结束未继续轮次 |

主路径 WAITING_ANSWER→ANSWERED→ASSESSED。评估失败保持 ANSWERED；生成题目成功才创建 Turn；追问是新 Turn 并关联 parent_turn_id。讲解、澄清、暂停、位置浏览等不制造假答题。跳过/关闭不计错误回答或虚构掌握。CLOSED/SKIPPED 精确来源状态及复训规则原文缺失。

### 3.3 Execution 状态

| 状态 | 含义 |
|---|---|
| PENDING | 已持久化，待领取 |
| RUNNING | Worker 已取得资格 |
| CANCEL_REQUESTED | 已持久化取消请求，等待收敛 |
| SUCCESS | 本次有限操作已成功完成 |
| FAILED | 本次操作失败，保留已提交结果 |
| CANCELLED | 本次执行取消 |

主路径 PENDING→RUNNING→SUCCESS/FAILED。PENDING 可直接 CANCELLED，排队过期、累计期限届满或领取时确认来源失效可受控写入 FAILED。RUNNING 的取消经 CANCEL_REQUESTED→CANCELLED，CANCEL_REQUESTED 不参与自动恢复。遗留 RUNNING 可有界换代重领同一逻辑执行（资格见 4.4）。内部调用重试留在原 Execution，用户主动重试通过 retry_of_execution_id 关联新 Execution。活跃状态为 PENDING、RUNNING、CANCEL_REQUESTED。

### 3.4 跨状态组合及裁决

| 组合/场景 | 约束 |
|---|---|
| TRAINING + WAITING_ANSWER | 用户可答题/合法讲解、跳过、导航等；无后台等待占用 |
| TRAINING + ANSWERED | PENDING 时评估执行或待重试；不得覆盖已接受答案。K6 合法 ABANDONED 例外见 §12.5，遵守正式 Delta 的合法处置条件 |
| TRAINING + ASSESSED | 评估成果已提交，可生成追问；后续失败不回滚评估 |
| TRAINING + 候选计划 | 生效计划不变；AI 调整/编辑/确认有版本及活跃执行守卫 |
| PAUSED + 活跃执行 | 仅允许已请求取消的过渡收敛；恢复需等待终态 |
| FINISHING | 禁止新答题与计划调整；报告范围稳定 |
| COMPLETED | 允许授权回查、导出、合法删除、历史评估纠正及三种报告处理。只允许历史纠正修改相关掌握；禁止普通答题、出题、推进和计划调整 |
| CANCELLED | 不继续正常训练；历史查看/删除按合法规则，精确取消报告语义待 L1 核对 |
| 执行失败 | 不创建 Task FAILED；保存原始输入及有效 Checkpoint，提供合法恢复 |
| 任一任务 | 单活跃 Execution；客户端与模型均不能越权决定状态 |

Plan 另有 DRAFT→CONFIRMED/REJECTED 生命周期，已确认内容不可直接编辑；版本变更不抹除历史。

用户交互状态由业务事实投影。待计划确认定位 DRAFT 版本及修订，待答定位当前或该知识点未闭合的 Turn。资料不足、需澄清或需用户挑选后续动作时，把决策类型、关联计划与轮次、实际来源、允许选项及产生时的业务版本写入 Execution.result。后续提交按该决策、归属和版本校验并只消费一次。暂停和刷新保留决策，恢复时重新检查可用来源和位置。任务推进后旧决策失效。等待用户时释放 Worker。

### 3.5 Agent 节点与路径控制

候选包：training/service、agent、planning、questioning、assessing、context、reporting。使用普通 Java Service 方法组织，不引入通用图引擎、Spring Statemachine 或事件总线。

逻辑节点：Planning/Replanning、Context Building、Evidence Retrieval、Questioning、Assessing、Decision Validation、Explaining、Mastery Updating（Java）、Compaction、Reporting、Checkpoint；Intent Recognition 按需。一次有限 Execution 运行至等待用户、资源上限、取消、非法结果或报告交付等边界。

模型建议动作 FOLLOW_UP、EXPLAIN、NEXT_QUESTION、NEXT_KNOWLEDGE_POINT、ASK_CLARIFICATION；根据 `allowedActions`、当前知识点、难度范围、剩余追问及用户操作校验。Java 记录 suggested/actual action 和降级原因。用户明确操作优先；模型不直接确认计划、取消/删除任务、写 Memory、指定越权目标。非法决策受控回退而非无条件执行。

Assessing 一次 Chat 合并语义评估、掌握建议、后续动作；必要时第二次 Chat 生成追问/讲解。TR-04 的 FREE_TEXT 另经独立 Intent，显式 Action 由 Java 直接路由，详见 §12.3。

【证据缺失】AGENT-01～20 逐条原文、完整动作/状态迁移守卫表、精确追问次数等；L1 原始业务规则须恢复。



### 4.1 调度与领取

- 采用 PostgreSQL 持久化 PENDING 队列、提交后即时投递 + 定时扫描；本地独立有界线程池，与现有 Study/Conversation 隔离。队列拒绝 AbortPolicy，保持 PENDING，直到再次扫描或排队超时，不在请求线程执行模型任务。
- 事务内创建任务/执行/接受原始答案及必要业务状态；提交后投递，不能在未提交状态发起 Worker。扫描补偿漏投递。领取通过数据库行锁/CAS/唯一约束取得资格，更新 run_version；不依赖 Redis 锁作为正确性基础。
- 同任务、同用户各最多一个活跃执行。V21 的 `training_execution_active_task_uq` 和 V22 的 `training_execution_active_owner_uq` 都覆盖 PENDING、RUNNING、CANCEL_REQUESTED。服务端同时检查状态版本及动作资格。采用 KnowledgeBase → Task → Execution → Plan/Turn → Mastery/Report 锁序，锁仅覆盖短事务。
- 正式容器装配 Worker、Dispatch、PENDING 扫描、遗留维护和取消订阅。后续训练实现须提供明确声明 action/current_step 支持范围的服务端 Node。没有 Node 时不领取待执行或可恢复任务，已过期 PENDING、不可恢复 RUNNING 和超时取消仍由维护扫描收敛。领取和换代事务均重验步骤支持。已提交 Checkpoint 揭示未实现的后继时，保留提交事实，停止本次执行。真实节点经 Worker 执行上下文调用预算网关或受保护依赖更新，使用更新后的快照写回。确定性 Stub 仅在测试上下文显式注册。

### 4.2 请求幂等

- 创建使用 owner + create_request_id；操作使用 task + request_id。相同 ID 相同规范化内容返回已有结果，优先于过期版本判断；相同 ID 不同内容拒绝。不能因 HTTP 超时认为操作未提交。
- 身份协议 v1 将动作种类和原始请求封装为版本化 JSON，递归按对象键排序。保留数组顺序、字符串和原始业务前置条件，以 UTF-8 序列化内容计算 SHA-256 指纹。原始 expectedStateVersion 保存在请求 JSON，执行行的 expected_state_version 随合法 Checkpoint 更新。唯一冲突只按对应数据库约束分类，已提交结果在失败事务回滚后重查。
- 显式提交答案持久化后进入 ANSWERED；自由文本先保存 execution.input，识别为 ANSWER 才成为 Turn 答案。非答题输入不计掌握成果。
- 用户重试采用新 ID 并关联旧 Execution，继承已提交步骤和应继承的预算；内部瞬时异常重试同一 Execution。未知提交结果先查询数据库，不盲目再次写入。
- 同步额度追加在 Task 锁内保存终态 SUCCESS 回执和资源或知识点额度增量。同键同请求复用该回执，前置条件或增量不同则冲突。追加回执不投递 Worker，不占活跃名额，也不能成为续步重试源。

### 4.3 Checkpoint / Resume

Checkpoint 是**业务提交边界**。保留已经提交的成果，只恢复尚未完成的步骤。

| Checkpoint | 原子事实 |
|---|---|
| 候选计划 | 草稿及相应可观察状态 |
| 计划确认 | 生效版本、合法训练位置与必要出题续步原子提交。没有可恢复题目且需要出题时，在 Execution 持久化待生成步骤、计划版本和位置 |
| 新题目 | 真实 Turn、当前位置、相应执行状态 |
| 答案接受 | 原始答案、ANSWERED、资格快照与成果版本一次递增（自由文本先保存执行输入，TR-04 K7） |
| 有效评估 | Turn assessment、Mastery、下一动作、业务版本、执行步骤 |
| 讲解/导航 | 合法业务结果、必要位置/状态变化 |
| 报告 | 报告内容、任务 COMPLETED、执行终态 |

例：EVALUATE_ANSWER：ASSESSING→GENERATING_FOLLOW_UP→FINISHED。评估+掌握+pending continuation 原子提交；追问生成失败时保留评估，后续仅恢复出题，不重复增加 assessment_count。追问+位置+SUCCESS 原子提交。每次写回校验执行资格、run_version、预期 state_version、当前步骤、deadline 及取消状态。自身 Checkpoint 提升业务版本时同步执行的 expected_state_version。

L2.10 收敛：当前步骤在 execution.current_step；后续动作在 execution.result 中结构化表达；业务状态在对应权威表；跨执行恢复优先复用旧执行及事实。不额外创建 checkpoint 表或无必要 Task checkpoint JSONB。

确认提交后进程退出时，扫描投递待领取执行或按固定 deadline 恢复过期运行；首题失败后合法重试读取原执行已持久化续步，不重复确认计划。首题落库、当前位置与续步完成原子提交。待生成步骤未成功前无 Turn，首题已存在时复用已提交结果。换版确需重新出题时写入对应版本续步；按版本、位置、步骤、state_version、run_version 和固定 deadline 防止重复及迟到写回。

### 4.4 遗留执行、取消和重试

- 遗留 RUNNING 采用固定 deadline + run_version fencing，而非新增 lease/heartbeat 机制。应用启动不能直接假设所有 RUNNING Worker 死亡，只有满足过期资格才恢复。最多自动恢复一次，同一逻辑 Execution 从未完成步骤重领，旧代次不得写回。
- 受理通过数据库时钟固定 `deadline_at`。领取时校验排队窗口及累计期限，仅当 Runnable 运行且领取提交时才分配新 `run_version` 和 `run_deadline_at = min(deadline_at, 数据库当前时间 + 300 秒)`。换代仅在 RUNNING 的单代次期限届满、累计期限还有余量且恢复次数可用时进行。扫描发现候选及线程池拒绝均不消耗恢复次数。期限判断采用严格边界，抵达截止时刻即丧失资格。
- 主动重试在锁内确认原执行已失败或取消、续步仍适用、累计期限未过且该前驱尚无后继。同任务仅允许一个合法后继，已提交事实留在原业务表，续步保留原期限和链预算。已受理原答不可被后继覆盖。仅未答 Turn 可按动作资格跳过或关闭，已受理答案和已提交评估在暂停、失败及换代后继续保留。
- 暂停：持久化 PAUSED 和活跃执行取消请求，提交后通知；恢复等待取消终态，保留已提交评估、题目、讲解和位置，按 Checkpoint 决定是否创建新执行。执行取消、任务取消、结束训练语义不同。
- PENDING 可直接取消；RUNNING 先 CANCEL_REQUESTED，再收敛。Redis `knowledge-assistant:training:cancel` 主题，通知携带 executionId + runVersion；数据库状态是事实，广播丢失也不得提交被取消结果。复用 ModelCallCancellation/OkHttp Chat 取消能力，不保证供应商停止或零费用；Embedding/Rerank 取消能力需按实际适配器核查。
- 瞬时 429/5xx/网络错误有限重试；超时保守处理，400/401/403 不盲目重试；结构非法最多一次修复；非法动作使用合法回退。每次尝试先检查剩余时间、次数、Token。供应商 SDK maxRetries(0) 的既有配置避免隐式叠加重试（实施前核对）。已确认适用节点的瞬时重试、结构修复各最多 1 次，均计入累计限制。更细的原始错误分类仍缺乏证据。

首次报告未交付且 Task 仍为 FINISHING 时，原续步在固定期限和逻辑报告调用额度允许的情况下继续采用主动重试。原报告执行已失败或取消、固定期限或逻辑报告调用额度已耗尽、且没有活跃执行时，用户可用新请求显式发起 `RESTART_FIRST_REPORT`。受理事务校验 Task 状态版本、固定的计划与位置、成果版本、来源资格及 Task 剩余 Chat / Token 额度。新执行接续相同报告范围，拥有独立的固定逻辑期限及 Execution 预算，原执行和 Task 累计预算保留。真正发送调用前仍按实际请求预占双层预算。Task 继续为 FINISHING，首次报告与 COMPLETED、SUCCESS 原子提交。Task 额度不足时可明确追加，DEGRADED 报告由 TR-07 交付。

### 4.5 累计预算及实施配置

#### TR-02 已确认的执行初值及持久化约束

以下是任务 2.1 的实施依据。真实性能与成本仍由 TR-09 验证。

| 配置 | 初值 |
| --- | --- |
| Worker、队列容量 | 2、8 |
| 单 Task、单用户活跃执行 | 各 1 |
| PENDING、遗留执行扫描 | 5 秒、30 秒 |
| 排队、单代次运行、逻辑续步累计窗口 | 120 秒、300 秒、900 秒 |
| Chat、Retrieval / Embedding / Rerank 超时 | 120 秒、各 30 秒 |
| 取消清理窗口、自动恢复次数 | 60 秒、最多 1 次 |
| Task 累计 Chat / Token / 逻辑检索 / Embedding / Rerank | 300 / 3,000,000 / 300 / 1,000 / 1,000 |
| 逻辑 Execution 累计 Chat / Token / 逻辑检索 / Embedding / Rerank | 4 / 64,000 / 3 / 12 / 6 |
| 单节点补充检索、适用瞬时异常重试、适用结构修复 | 各最多 1 次 |

单 Chat 请求以估算输入加允许输出校验总 Token。Planning 12,000/4,096，Replanning 16,000/4,096，Intent Recognition 4,000/512，Questioning 8,000/1,536，Assessing 12,000/2,048，Explaining 12,000/3,072，Compaction 16,000/2,048，Reporting 24,000/4,096。意图、压缩、重试和修复均计入累计额度。

复用 V21 版本化 JSONB。持久化区分配置、明确追加、已结算、未决预占及未知占额，剩余额度按这些事实计算。严格校验协议、非负数值及溢出。费用区分实际、估算和未知，暂不设费用硬门禁。

调用身份关联 Task、逻辑续步链、Execution、run_version、当前步骤、调用序号和资源类型。短事务校验当前执行资格、剩余时间及各层额度，原子预占 Task 与 Execution。只有新建预占成功并提交后可在事务外发送请求，超时同时受请求配置和剩余运行期限约束。对同一身份只允许一次有效结算或释放。已知 Usage 完整入账，含失败、取消和超预占用量。明确未发送可释放，其余未知状态保留保守占额。旧 Worker 禁止迟到结算或提交成果，遗留预占由有效执行或维护事务收敛。

自动换代和主动重试保留逻辑累计期限、Checkpoint、已结算、未决及未知消耗，以及节点已用的补充、重试和修复额度。主动重试仅允许一个有效后继，沿用逻辑链调用身份，Task 不重复记账。节点、Execution 或 Task 额度耗尽后，新增调用仍须通过对应守卫。Task 保留查询、明确追加、暂停和合法推进或结束路径。

普通点最低 1、目标 1～3，重点点最低 2、目标 2～5，默认硬上限 8。正式答案受理事务按稳定 point_key 检查并计量，原始自由文本须先持久化，在合法识别并受理为正式答案时计量。按显式请求身份幂等追加正数轮次或 Task 资源，校验归属、状态和业务版本。达到点上限停止自动出题，用户可明确追加或合法结束该点。报告生成仍受预算守卫，确定性 DEGRADED 报告由 TR-07 交付。Task 无独立截止时间，固定期限属于逻辑 Execution 链，详见 §12.5。

LOCAL 运行依赖使用服务端维护的 Execution.result.requiresLocalAccess 布尔值，历史 sourceDependencies 独立保存。潜在 LOCAL 活跃执行仅可信的布尔 false 可解除依赖，缺失或异常值保守视为依赖。消费受限资料时，即使实际生成模式为 GENERAL 也仍需保护。依赖判定及变更遵循 KnowledgeBase → Task → Execution → Plan/Turn → Mastery/Report 锁序。受理、领取、恢复、重试及依赖增加须先锁有效所属知识库并重验资格。普通 Checkpoint 和事件不能写入该布尔值。删除检查只计 PENDING、RUNNING、CANCEL_REQUESTED 的实际运行依赖，并保留 Ingestion、Conversation、Study 检查。删除先提交时，后续受限访问及依赖该来源的成果写入须失败。

依赖变更推进服务端修订号，运行资格和写回同时检查当前修订。依赖先解除后重新增加时，旧快照仍无法写回。普通补丁同样不能覆盖依赖修订号。当前仍有未决预占时不得声明独立于 LOCAL。

受理的新题作答、追问作答、重答和明确表示不会都形成正式考察事实。重答以合法关联的新 Turn 保留独立原答和评估。跳过、提示、讲解、质疑和普通疑问不计考察，仍按实际调用计量资源。评估失败、失效、替代或计划换版均不撤销已受理的考察。目标次数供后续动态决策使用，用户可在合法条件下提前推进。

#### TR-02 确认条款索引

这里的 D1～D4、E1～E3 属于 TR-02 实施细则。上文计划、纠正及报告事务的决策编号保留原义。

| 条款 | 实施约束 |
| --- | --- |
| D1 | Task 和用户各一个活跃 Execution，部分唯一索引与受理守卫共同保障，见 4.1。 |
| D2 | 固定时间窗口、分层资源上限和单请求限制按 4.4～4.5 执行。费用分别记录实际、估算或未知，暂不设费用硬门禁。 |
| D3 | 未答 Turn 只按合法动作关闭。主动重试仅一个有效后继并继承累计限制。预算耗尽保留查询、明确追加、暂停和合法推进、结束路径，需要新调用的步骤仍受预算守卫。 |
| D4 | 运行期 LOCAL 依赖与历史来源独立。前置行锁按当前真实依赖裁决访问与删除，见本节。 |
| E1 | 原始请求及原始前置条件不可变，幂等优先于当前业务版本检查，见 4.2。 |
| E2 | 持久预占提交后才发送。已知用量完整结算，明确未发送才释放，状态不明保守占额，见本节。 |
| E3 | 首次报告、Task COMPLETED 和 Execution SUCCESS 同事务。COMPLETED 下的合法报告更新保持该状态，并按来源成果版本校验写回资格。详细报告算法仍由 TR-07 交付。 |

前端轮询沿用 L2.8 约定，正常 1.5 秒，异常 3～10 秒。前端接入属于后续任务。

【证据缺失】完整 ASYNC-01～24 条款原文未恢复。上文时间、预算和时间戳语义为人工确认的 TR-02 实施细则。真实性能、成本及 LIVE 预算仍待对应评估与授权。

### 5.1 节点组织与调用参数

统一复用现有 ChatModel、配置及模型基础设施，不硬编码供应商/模型，不新增独立凭据、在线 Judge、模型路由或通用 Prompt 平台。每节点独立版本化文本 Prompt，稳定角色/契约/安全规则置于 SystemMessage，动态业务数据使用 JSON UserMessage，不将不可信文本拼接为 System 指令。普通节点不带 tools/tool_choice；复用已验证的显式调用模式及严格解析能力。模型调用前校验权限及预算，调用后检查空响应/截断/结构/业务语义；模型取消和日志沿用公共能力。

| 节点 | Prompt 候选文件（resources/prompts） | Temperature | 总请求预算 | 输出预留 |
|---|---|---:|---:|---:|
| Planning | training-planning-v1.txt | 0.2 | 12000 | 4096 |
| Replanning | training-replanning-v1.txt | 0.1 | 16000 | 4096 |
| Intent | training-intent-v1.txt | 0.1 | 4000 | 512 |
| Questioning | training-questioning-v1.txt | 0.4 | 8000 | 1536 |
| Assessing | training-assessing-v1.txt | 0.1 | 12000 | 2048 |
| Explaining | training-explaining-v1.txt | 0.2 | 12000 | 3072 |
| Compaction | training-compaction-v1.txt | 0.1 | 16000 | 2048 |
| Reporting | training-report-v1.txt | 0.2 | 24000 | 4096 |

请求总 Token 和输出额度采用 4.5 的确认初值，涵盖 System、序列化业务输入及输出预留。Prompt 文件及 Temperature 仍是节点实现候选，供应商实际窗口另行验证。普通核心链路 1～2 次 Chat，独立意图可能达到 3 次；整个 Execution 硬限 4 次（含压缩、重试、修复）。预算耗尽保留已提交成果。

### 5.2 各节点输入输出职责

| 节点 | 输入 | 输出/约束 |
|---|---|---|
| Planning | topic、trainingGoal、sourceMode、initialDifficulty、相关 Memory、LOCAL 知识上下文提示、计划约束 | schemaVersion、objective、modules（title/objective/points，含知识点目标及推荐难度）；Java 分配身份，草稿待用户确认；不虚构资料覆盖 |
| Replanning | 当前计划/草稿、调整请求、相关掌握记录、目标及约束 | 完整候选快照、existingModuleKey/PointKey 或 null、变更理由；稳定身份由 Java 验证，保留历史，确认后生效 |
| Intent | 当前题目/位置、用户原始自然语言、允许动作、可信目标候选 | §12.3 已确认十种逻辑意图、目标建议及理由；不虚构置信度，Java 绑定实际身份和资格；计划调整继续走既有独立入口 |
| Questioning | 主题/目标/点、难度、已有掌握/薄弱点、近期题目、追问时前答、Evidence | question、expectedKeyPoints、commonMisconceptions、referenceExplanation、evidenceIds；先生成并保存再展示；内部评估依据未答题前隐藏 |
| Assessing | 当前题目、原答、评估依据、掌握及相关历史、弱点、Evidence、allowedActions、剩余追问、难度约束 | 单轮评价、综合掌握建议、弱点变化、反馈、决策、grounding；Java 校验及原子更新 |
| Explaining | 当前目标、疑问、实际回答、错误认知、难度、Evidence | summary、principle、example、misconceptionCorrection、keyTakeaways、grounding；按需独立调用，不虚构答题或掌握 |
| Compaction | 上一摘要、连续且稳定的新增交互 | schemaVersion、summary、knowledgeObservations(pointKey/understood/unresolved)、recentTrainingFocus；覆盖边界由 Java 决定 |
| Reporting | 固定计划/Java 统计/掌握/代表性评估及摘要 | 定性总结、优势、薄弱点、建议、合法引用；不生成或改写权威数值 |

Questioning 模式候选：INITIAL、NEXT、FOLLOW_UP、REVISIT、DIFFICULTY_ADJUSTED。D1～D4 对应由浅入深的知识训练（基础概念、原理、场景、综合）；精确 L1 定义未恢复，不把示例当最终枚举说明。近期同知识点问题及 focus、规范化完全重复检查用于减少重复，不为此新建向量或独立模型审查。

### 5.3 Assessing 协议与意图边界

早期候选输出的逻辑结构（字段命名需与 L2.7 最终协议收敛）：

```json
{
  "schemaVersion": 1,
  "intent": "ANSWER",
  "assessment": {"result": "PARTIALLY_CORRECT", "summary": "...", "strengths": [], "missingPoints": [], "misconceptions": [{"userClaim": "...", "correction": "..."}], "feedback": "..."},
  "masteryAssessment": {"proposedLevel": "PARTIAL", "reason": "...", "remainingGaps": []},
  "decision": {"action": "FOLLOW_UP", "reason": "...", "focus": "..."},
  "grounding": {"basis": "LOCAL_EVIDENCE", "evidenceIds": []}
}
```

该早期示例仅用于历史背景，正式 TR-04 候选及持久化协议见 §12.2。Java 从真实状态补充 previousLevel，记录 proposed/applied 差异。用户显式按钮直接由 Java 路由；FREE_TEXT 独立 Intent，正式答案受理后执行 Assessing，非 ANSWER 不执行正式评估。自由输入先持久化，只有确认答题才落原答。混合意图以明确用户操作优先，无法裁决则澄清。评估和掌握提交遵循 Checkpoint 原子边界。

评估必须区分知识遗漏与错误认知、当前答案与累计掌握、用户明确不会与信息不足；接受合理替代表达，拒绝奉承和无依据评级。内部参考说明只是辅助评估依据，不是技术事实绝对权威，Evidence/实际技术语义可纠正它。模型建议动作、focus、难度由 Java 校验，不允许直接执行敏感操作。

### 5.4 来源与结构化验证

GENERAL/LOCAL 共享业务 Prompt，通过结构化来源及证据状态控制。GENERAL 不伪造引用；LOCAL 优先实际注入证据，资料不足按 L1 显式降级。候选 grounding：LOCAL_EVIDENCE、GENERAL、INSUFFICIENT_EVIDENCE；混合输出按陈述区分依据，不能以整段一个引用冒充全部有据。降级范围及派生内容授权按本章 LOCAL 规则。

采用 Prompt JSON + 严格 Java 解析，不假定供应商支持原生 JSON Schema。三层校验：

1. 响应完整性（非空、未截断）。
2. Schema（字段、类型、枚举、长度、重复键、尾随内容、必要字段，严格反序列化）。
3. 业务合法性（身份、权限、动作、状态、证据实际注入、评估资格）。

不通过正则从任意文本截取 JSON 作为常态；最多一次结构修复，预算内执行；非法动作与格式错误分开处理。引用身份合法不等于语义支持。

Trace 记录 task/execution/node、prompt/schema/model 版本、参数、估算/实际 Tokens、耗时、finish reason、验证、证据、建议及实际决策、失败；普通日志不输出完整输入输出，授权 LIVE 产物单独保护。在线不增加强制 Judge，离线按 L2.9。

【证据缺失】AI-01～24 编号对应完整原文、独立 L2.5 确认记录、完整 DTO/Schema 与字段边界；本节来自可恢复设计摘要及后续阶段收敛。



### 6.1 Context Model / Builder

七类上下文：State（任务、计划、位置、题目）、Knowledge（知识点/目标/Evidence）、Mastery（等级/弱点/错误认知）、Interaction（问题/回答/评估/讲解）、Summary（压缩历史）、Memory（用户背景与偏好）、Control（允许动作/难度/追问/预算）。State、原始答案、有效评估及掌握等级是权威业务事实；摘要、Memory、Evidence 等提供辅助语义，不能覆盖权威状态。

统一 TrainingContextBuilder 按节点组装结构化输入，复用共享 TokenEstimator、检索及证据能力，不直接使用 RAG ContextBuilder 或 Study ExplorationContext，不建设 Provider 注册中心、Context DSL 或巨型长期 TrainingContext JSON。

| 上下文 | 规划 | 调整计划 | 出题 | 评估 | 讲解 | 报告 |
|---|---|---|---|---|---|---|
| 主题与目标 | 必需 | 必需 | 必需 | 必需 | 必需 | 必需 |
| 完整生效计划 | — | 必需 | — | — | — | 必需 |
| 当前知识点 | — | 按需 | 必需 | 必需 | 必需 | — |
| 当前问题及答案 | — | — | 按需 | 必需 | 按需 | — |
| 当前掌握 | — | 按需 | 必需 | 必需 | 按需 | — |
| 全部掌握 | — | 按需 | — | — | — | 必需 |
| 近期相关历史 | — | 按需 | 必需 | 必需 | 按需 | 按需 |
| 长期摘要 | — | 按需 | 按需 | 按需 | 按需 | 按需 |
| Evidence | 按需 | 按需 | LOCAL 按需 | LOCAL 按需 | LOCAL 按需 | 按需 |
| Memory | 按需 | 按需 | 按需 | 按需 | 按需 | 按需 |
| 允许动作 | — | — | 按需 | 必需 | 按需 | — |

State/Mastery/History 持久化整个任务；Summary 跨执行；Evidence 保存相关轮次/执行实际使用快照；Memory 原始记录由共享模块持久化，召回结果仅当前适用范围；允许动作和组装 Prompt 动态生成，默认不保存完整 Prompt。

### 6.2 历史选择

优先当前题目与答案（不可丢弃）、当前追问链、当前知识点近期有效评估、相关讲解/题目、必要近期全局交互、长期摘要。按稳定 point_key 跨版本定位，不对全部历史向量化。候选：当前点有效评估 5 条、近期出题 5 条、最近全局交互 3 条；追问链受已有上限；重要错误优先从 Mastery，摘要 1 份。数量筛选后再按 Token 预算裁剪。历史展示与语义选择不同，最终稳定顺序见 L2.10。

### 6.3 Token 分配与裁剪

总预算 + 软配额 + 优先级裁剪；不用严格不可借用配额。Assessing LOCAL 示例：12000 总请求，2048 输出，9952 输入。其中 System/控制 1800、当前题答 2000、状态/掌握 1200、历史/摘要 1800、Evidence 2000、Memory 800、余量 352。GENERAL 未用 Evidence 空间可借给相关上下文。

System 核心契约、当前题目、当前用户原答、合法动作/约束不可静默截断；优先保留评估依据、掌握及必要追问链；按相关性选择 Evidence；先减全局无关历史、非必要 Memory，再缩非关键摘要。对象层裁剪并重新序列化估算完整请求（不 substring JSON）。核心信息自身超限明确输入错误。不能用残缺答案作正式评估。

### 6.4 Context Compaction

采用相关历史选择 + 近期窗口 + 按需增量压缩。候选触发：未压缩有效轮次达到 12 或历史估算达到 6000 Tokens；节点历史预算明显超出且不能合理裁剪时按需处理。是否执行还需检查剩余时间/Chat 次数，优先核心训练。当前 Execution 内按需压缩，计入最多 4 次 Chat；不独立建表或建设后台摘要系统。

上一摘要 + 新增稳定历史→新摘要。原始记录不删除；重要错误、等级、位置、计划、Evidence、预算权威事实不由摘要决定。早期示例字段 schemaVersion、summaryVersion、summaryThroughSequence、summary、unresolvedIssues(pointKey/description)、updatedAt；L2.10 最终覆盖字段逻辑语义 `summaryThroughInteractionSequence`，覆盖连续已稳定处理的交互，包括非 Turn 讲解及自由交互；不得跳过未稳定事件推进水位。覆盖边界由 Java 记录而非模型自报。摘要输出候选上限 2048 Tokens。

失败保留旧摘要及原始相关历史，允许核心训练继续；预算不足延期压缩，不因此阻止有效评估。摘要漂移及遗漏进入专项 Evaluation。

### 6.5 LOCAL 选择性检索与 Query

GENERAL 不检索。LOCAL Java 按需控制，可接受模型提出一次有限补充需求；不复制 P5 自由探索循环。首次进入点、缺少适用证据、回答涉及新技术概念、讲解范围变化、切换点、索引变化时判断检索；同点出题、评估、追问和讲解优先复用当前证据；报告优先已有训练成果。

| 场景 | Query 构造 |
|---|---|
| 首次出题 | 主题 + 当前知识点 + 目标 |
| 评估 | 知识点 + 当前题目 + 必要答案要点 |
| 追问 | 知识点 + decision.focus + 错误认知 |
| 讲解 | 知识点 + 用户疑问 + 错误认知 |
| 调整计划 | 主题 + 新范围 |

不默认额外 LLM Rewrite。模型提出补充 query/reason 时 Java 校验 LOCAL、范围、长度和预算；如需新证据重新评估，在有效评估提交前完成，不重复更新 Mastery。复用 RetrievalService 及已验证的检索配置/PublishedVersionSnapshotService，不新增训练专用向量/BM25/RRF/Rerank 算法，不默认启用 P4.5 未证明质量收益的补偿策略。

### 6.6 Evidence 模型、复用、充分性

参考现有共享证据 record：id、source、content、local/web metadata。Training MVP 仅 LOCAL 知识来源 Evidence；快照保留实际注入原文、知识库/文档/索引版本/Chunk/标题路径/原文位置等，不保存全部候选。身份去重使用 knowledgeBaseId/documentId/indexVersionId/chunkId，不把 E1 当全局主键；Java 构建当前调用合法引用集合。

三个层级：同调用去重、同 Execution 优先复用、同任务相关轮次条件复用。不跨用户共享。相邻知识点仅实际相关才复用；同模块不等于适用，技术版本差异须考虑。历史结果保留当时快照及版本；新调用检查知识库归属、文档删除、当前发布索引适用性、访问权限和新知识依据。已失效权限证据不得注入，历史回查仍遵守权限/生命周期。无任务级永久索引锁。

Java 检查基本可用性，Questioning/Assessing/Explaining 自身判断语义充分性；不新增独立 Evidence Grader。每业务节点最多一轮补充，Execution 逻辑检索初始最多 3 次，Chat 4 次、时间/Token 总预算不变。仍不足显式标记资料不足/通用知识补充；不能可靠评估时不更新掌握。切换到 GENERAL 必须先取得用户明确决定，保留跳过或暂停选项。

### 7.1 产品原则与四层评估

继承 L1.7：LLM 综合判断 + 程序约束；每次有效评估更新；模块/专题确定性统计 + 等级分布 + 定性分析；程序统计 + LLM 报告；掌握按任务保存。训练完成不等于掌握；进度、覆盖率、目标达成率分开；掌握可升降；正常和提前结束均可报告。单轮回答/知识点综合掌握在 Assessing 合并，模块/专题不另行每轮调用模型；Java 实时汇总，报告定性总结。

| 单轮结果 | 语义 |
|---|---|
| CORRECT | 核心原理、结论及题目要求正确 |
| PARTIALLY_CORRECT | 部分核心正确，存在遗漏/错误 |
| INCORRECT | 核心结论或原理明显错误 |
| UNKNOWN | 明确表示不会、不了解，可能构成有效知识缺口 |
| INSUFFICIENT | 信息不足以可靠判断，不能直接判掌握不足 |
| NOT_ASSESSED | 业务状态，表示非评估交互；不属于模型内容评价枚举 |

请求讲解不等于答题；明确不会与请求讲解需按意图区分。模型调用成功、合法可展示评价、有效掌握评估是三个不同概念（FINAL 收敛）。INSUFFICIENT 可展示，不自动计入有效评估/覆盖率或降低等级。

持久化 assessment 候选协议：

```json
{
  "schemaVersion": 1,
  "result": "PARTIALLY_CORRECT",
  "summary": "理解 MVCC 基本作用，但混淆 Read View 创建时点",
  "correctPoints": ["Undo Log 保存历史版本"],
  "missingPoints": ["未区分一致性读与当前读"],
  "incorrectPoints": [{"userClaim": "RR 在事务开始时创建 Read View", "correction": "普通 RR 一致性读通常在首次一致性读时建立 Read View"}],
  "masteryAssessment": {"previousLevel": "PARTIAL", "assessedLevel": "PARTIAL", "reason": "关键规则仍需验证"}
}
```

previousLevel 由 Java 补充；保存 proposed/applied、有效性及弱点变化，具体 Schema 在正式规划收敛。无百分制/固定积分/权重评分。

### 7.2 掌握等级及更新

Execution 记录提示、讲解、答案展示及其关联 Turn、交互序号。受理回答时按已展示辅助事实将回答方式和辅助状态快照与原答原子提交。恢复和导航按 Turn 关联及序号还原；同题重答继承已展示辅助事实，不能靠新 Turn 清空辅助状态。后续辅助事件不反写既有回答资格。评估分别表达内容正确性和独立掌握依据：提示后仅属辅助，复述仅支持初步理解，纯讲解和跳过没有有效答题证据，讲解后新题的独立回答可提供新依据。明确 UNKNOWN 可产生知识缺口证据，按内容无法判断的 INSUFFICIENT 单独处理。

普通训练可增量更新。纠正的权威输入为原题、原答、评估修订与证据资格，当前等级、薄弱点、综合结论、统计与摘要均为派生。按实际影响范围筛查相关知识点及跨点消费，将使用的评估修订和摘要版本标识与派生结果一同记录在 Turn/Execution、Mastery、Task 摘要或 Report 的现有结构中，按这些标识和稳定顺序定位后续判断；无法证明隔离时保守扩大重建范围。即使后续修订仍标记有效，也要重新核验受影响部分或排除无法确认的依据。以干净的剩余依据重建，不以旧 Mastery 或旧摘要为初始状态。无有效依据回到 UNASSESSED 并清理无依据薄弱点归因，正式考察历史保留。

纠正命令定位目标修订，重复幂等请求返回旧结果。事务外计算，短事务复核修订、成果与业务版本、执行代次及全部相关依据，同时提交评估有效性、掌握、薄弱点、有效依据、成果版本和受影响摘要失效。报告随版本差异原子变为过时。候选重建失败或版本竞争不提交部分结果，迟到写回拒绝；报告后续失败不回滚已提交纠正。重建后的摘要仅消费已核验有效依据。

| 等级 | 含义 |
|---|---|
| UNASSESSED | 尚无足够有效信息 |
| WEAK | 核心知识有明显错误或原理未理解 |
| PARTIAL | 主要内容部分理解，仍有明显缺口或错误 |
| GOOD | 可独立回答，满足主要训练目标 |
| PROFICIENT | 可独立处理复杂问题，解释原理与适用边界 |

难度 D1～D4 与等级有关但不一一映射；不把枚举映射固定分数。模型综合当前训练目标、答案、已有等级、相关历史评估、弱点、问题难度提出新等级；Java 校验有效评估资格、等级及点身份、变更理由、幂等。允许有依据跨级，非每次最多一级；不得仅按当前回答覆盖全部成果。无有效评估/讲解/跳题不更新等级；INSUFFICIENT 不直接降级；已评估不因普通结果重置 UNASSESSED；同有效评估仅更新一次。等级语义合理性通过 Prompt/Evaluation 验证，程序不假装能理解全部技术事实。

### 7.3 薄弱点管理

三类：知识缺口 Knowledge Gap、错误认知 Misconception、尚未验证 Unverified Knowledge。状态 OPEN（待强化）、UNVERIFIED（已讲解纠正、待验证）、RESOLVED（有效独立验证解决）。OPEN→UNVERIFIED→RESOLVED；有效自主纠正可直接解决；验证失败回 OPEN；已解决再次暴露可重开。讲解不等于掌握，解决需有效训练证据。

统一 `training_mastery.weaknesses` JSONB 替代早期 gaps/misconceptions 分离字段；不独立建表。

```json
{"weaknesses":[{"weaknessKey":"W01","type":"MISCONCEPTION","description":"混淆 BEGIN 和 Read View 创建时点","status":"UNVERIFIED","firstDetectedTurnId":"10008","lastEvidenceTurnId":"10008","resolvedTurnId":null}]}
```

weaknessKey Java 分配、点内稳定，首次发现信息不得被模型覆盖；模型可建议变更（例如 existingWeaknessKey W01、action REOPEN、reason），Java 校验身份、完全重复、状态迁移及证据。将已有弱点及标识供 Assessing 语义去重，不增向量或独立语义去重模型。历史变化存 Turn assessment。讲解涉及的弱点更新不产生虚假有效评估。

### 7.4 进度、统计及版本

处理状态独立于 mastery_level：NOT_STARTED、IN_PROGRESS、COMPLETED、SKIPPED；存 `training_mastery.training_status`。未训练默认 NOT_STARTED/UNASSESSED；开始或跳过按需创建；已完成点在原任务只开放历史回查及纠正。完整复训创建新任务，可复用计划但不继承旧处理状态。完成/跳过的精确守卫继承 L1，原文待核对。

- 处理进度 = (已完成知识点 + 已跳过知识点) / 总知识点。
- 评估覆盖率 = 已有效评估知识点 / 总知识点。
- 目标达成率 = 达到目标掌握等级知识点 / 总知识点。
- 目标等级统一默认 GOOD（L2.7 方案 A；若 L1 另有具体定义按 L1）。
- 分模块/专题汇总等级分布、目标达成及弱点，不将等级转数字平均，不独立维护模块/专题等级表。
- TrainingStatisticsService 统一计算，工作台基于当前生效版本，移除点不计分母但历史保存，稳定 point_key 不重复计数，移动或排序不重置掌握。报告固定生成时计划版本及统计，不因后续查询或导出重算。

示例：V1 20 点完成 10；V2 加 5 移 2 个已完成点，当前 23 点、完成 8，进度由 50% 变 34.8%，不是训练成果丢失。处理完成 100% 也可仅 40% 达到目标。

### 8.1 技术栈与页面组织

沿用 Vue 3.5、TypeScript、Vite 6、Vue Router 4、Element Plus、Lucide Vue、markdown-it、DOMPurify、highlight.js、原生 Fetch 封装、Composition API、Session/CSRF。复用 App.vue、Markdown.vue、http.ts、auth.ts、feedback.ts；参考 Study/Chat、StudyReport、StudyTrace、study.ts 与已有 Controller。不把 Training 功能继续堆入 Study.vue/Chat.vue，不新增 Pinia 或 UI 框架。版本以最新项目实际依赖为准。

继承 L1.9：训练首页/创建/计划/工作台/报告；直接编辑+AI 调整；对话主区+目录+可展开详情；默认顺序推进、主动切换/恢复；真实阶段反馈+校验后正式展示；复制和 Markdown 导出。不支持 PDF/Word。页面退出或路由变化不自动暂停、取消、恢复后台任务。

| 路由 | 页面职责 |
|---|---|
| `/training` | 独立导航入口、任务列表、创建/继续训练 |
| `/training/new` | 主题、目标、来源、LOCAL 知识库、初始难度 |
| `/training/:id/plan` | 生成、编辑、确认候选计划 |
| `/training/:id` | 训练工作台 |
| `/training/:id/report` | 报告展示、复制与导出 |

PLANNING/PLAN_REVIEW 默认计划页；TRAINING/PAUSED 工作台（暂停时恢复入口）；FINISHING 工作台或报告生成状态；COMPLETED 报告；CANCELLED 只读任务详情。保留现有 `/study` 及专题学习导航，不重构无关模块。任务列表按关键词、状态、分页查询；展示主题、来源、当前模块/点、状态、处理进度、目标达成率、最近更新时间和合法操作。创建页不暴露 Temperature/RRF/Token 等工程参数。

### 8.2 REST API 候选契约

前端统一前缀 `/api/v1/training/tasks`，后端沿用 `/v1/training/tasks` Controller 及现有 `/api` 配置。资源 REST + 受限统一交互入口。Controller 候选：TrainingTaskController、TrainingPlanController、TrainingInteractionController、TrainingExecutionController、TrainingReportController、TrainingEvidenceController；实际可合并相近职责，非硬性六类要求。

下表相对统一前缀。路径、DTO 名称为已确认的候选设计，正式 SPEC 核对后固定。原 L2.8 未逐一给出执行重试/取消的精确 URL，不将惯用路径补为冻结契约。

| Method | Path | 职责 |
|---|---|---|
| POST | `/` | 创建任务及规划执行 |
| GET | `/` | 分页任务列表 |
| GET | `/{id}` | 任务详情 |
| GET | `/{id}/workspace` | 一致的聚合快照 |
| GET | `/{id}/state` | 轻量轮询状态 |
| POST | `/{id}/pause` | 暂停 |
| POST | `/{id}/resume` | 恢复 |
| POST | `/{id}/finish` | 结束并生成报告 |
| POST | `/{id}/cancel` | 取消任务 |
| DELETE | `/{id}` | 合法条件下删除 |
| GET | `/{id}/plans` | 计划版本摘要 |
| GET | `/{id}/plans/{version}` | 指定版本 |
| PUT | `/{id}/plans/{version}` | 完整草稿保存 |
| POST | `/{id}/plans/adjust` | AI 生成候选计划 |
| POST | `/{id}/plans/{version}/confirm` | 确认 |
| POST | `/{id}/plans/{version}/reject` | 不采纳 |
| POST | `/{id}/interactions` | 受限交互 |
| GET | `/{id}/history` | 稳定历史游标分页 |
| GET | `/{id}/points/{pointKey}/mastery` | 掌握详情 |
| GET | `/{id}/turns/{turnId}/evidence/{evidenceId}` | 轮次引用证据 |
| GET | `/{id}/executions/{executionId}/evidence/{evidenceId}` | 执行引用证据 |
| GET | `/{id}/executions/{executionId}/trace` | 执行诊断 |
| GET | `/{id}/report` | 持久化报告 |
| POST | `/{id}/report/regenerate` | 三种报告处理按 D3 裁决；路径与请求协议为候选 |
| GET | `/{id}/report/export` | Markdown 内容/文件信息 |
| 执行查询、取消、重试 | 精确路径待核对 | 由 TrainingExecutionController 职责覆盖 |

创建请求候选：

```json
{"clientRequestId":"UUID","topic":"MySQL 原理专项训练","trainingGoal":"理解核心实现原理","sourceMode":"GENERAL","knowledgeBaseId":null,"initialDifficulty":"ADAPTIVE","initialKnowledgeLevel":"Auto","supplementalRequirements":"重点训练锁机制"}
```

ADAPTIVE 是候选表达，D1～D4 与难度 API 精确契约按原确认需求。GENERAL 禁止 kbId，LOCAL 必须为当前用户合法知识库；owner 从认证主体获取。创建 HTTP 201 + Task ID、PLANNING、stateVersion、PENDING GENERATE_PLAN Execution；不代表计划已经成功。继续使用 `Result<T>`（code/message/data/requestId）；异步受理 HTTP 202 + taskId/stateVersion/executionId/executionStatus，同步操作 HTTP 200。ID 及 BIGINT 版本字符串传输，前端不得用 Number 破坏精度。既有 API 错误规范不变。

### 8.3 计划编辑、草稿版本、差异

用户直接编辑完整草稿（新增/删除/修改/排序），一次保存，短事务保存关系型快照；不逐操作发 API、不使用通用 JSON Patch。已确认版本不能 PUT 改写，基于生效版本编辑需创建新草稿。AI 调整异步生成完整候选；旧生效版本仍有效。用户确认或拒绝；Java 按稳定身份确定新增、删除、调整、移动、排序差异，AI 理由不能代替真实差异。

四类版本：plan_version 业务版本、draft_revision 同草稿编辑并发、state_version 任务并发、run_version Worker 资格。AI 基于 revision 3 生成时 revision 4 已保存，禁止旧结果覆盖。MVP 可在 AI 调整期间禁止保存同草稿，但服务端版本校验仍必须有效。

### 8.4 交互请求及意图

```json
{"clientRequestId":"UUID","expectedStateVersion":"12","interactionType":"ANSWER","turnId":"10009","content":"三级缓存需在 Bean 实例化之后暴露早期引用。"}
```

候选交互类型：ANSWER、FREE_TEXT、REQUEST_EXPLANATION、REQUEST_EXAMPLE、NEXT_QUESTION、SKIP_QUESTION、COMPLETE_POINT、SKIP_POINT、NAVIGATE、ADJUST_DIFFICULTY。具体可用集合以 L1/状态机为准；NAVIGATE 可携 targetPointKey。明确按钮由 Java 直接路由，自然语言先持久化再识别；不把所有输入当有效答案。计划确认、任务取消/删除等独立 REST 重要操作，不开放为任意 Agent Command。

### 8.5 Workspace 与轻量状态

短只读一致性事务构建快照（候选 PostgreSQL REPEATABLE READ），事务内无外部模型或网络请求。聚合数据及详情按需查询，不每次返回所有历史/Evidence/Trace，不由前端分别拼装不同版本的资源。

```json
{
  "task":{"id":"10001","topic":"MySQL 原理专项训练","status":"TRAINING","sourceMode":"LOCAL","activePlanVersion":2,"stateVersion":"18"},
  "position":{"moduleKey":"M2","pointKey":"K04","turnId":"10009"},
  "statistics":{"totalPoints":20,"completedPoints":7,"skippedPoints":2,"assessedPoints":10,"achievedPoints":6},
  "currentTurn":{"id":"10009","sequence":18,"status":"WAITING_ANSWER","difficulty":"D3","question":"RR 下 Read View 何时创建？"},
  "currentMastery":{"pointKey":"K04","level":"PARTIAL","assessmentCount":3,"summary":"创建时点仍需验证"},
  "activeExecution":null,"pendingPlanVersion":null,
  "availableActions":["ANSWER","FREE_TEXT","REQUEST_EXPLANATION","SKIP_QUESTION","NAVIGATE","PAUSE","FINISH"]
}
```

可含轻量目录。availableActions 后端依据三层状态计算，前端控制按钮，不重写 Java 状态机；所有请求仍重新校验。等待回答可答/讲解/合法跳过/暂停，评估中仅合法取消/暂停和查询，失败提供重试/恢复，待计划确认可编辑/确认/拒绝，暂停可恢复及查看，完成可报告、导出、纠正和按 D3 处理报告。细粒度动作守卫由 TR-02 核定。

轻量 state 示例：

```json
{"taskStatus":"TRAINING","stateVersion":"19","activeExecution":{"id":"10010","action":"EVALUATE_ANSWER","status":"RUNNING","currentStep":"ASSESSING","startedAt":"..."},"latestHistorySequence":"38","availableActions":["PAUSE"]}
```

FINAL-05：不能仅比较 stateVersion，Execution 身份、状态、步骤变化及终态也可能独立发生，前端应识别并刷新。无冗余 Workspace 表。

### 8.6 训练工作台、导航与展示

默认双栏：左目录显示模块/点、处理状态、掌握等级、当前位置、弱点提示；中间对话主区结构化 Question Card、User Message、Assessment Card、Explanation、Follow-up、System Event、Execution Progress；右侧按需 Element Plus Drawer 展示 Mastery、Evidence、Trace。处理进度与掌握视觉独立（已完成可仍 WEAK）。不把整个历史渲染为单段持续增长 Markdown，不默认三栏调试界面。

浏览其他点或历史详情不改变训练位置；点击开始该点才 NAVIGATE，服务端验证目标属于生效计划、当前合法动作、未完成轮次处置、保留掌握、持久化位置及按需出题。活跃评估不能直接覆盖；未回答题目、失败离开等按 L1 确切规则处理；前端不指定任意 resumeFromStep。

Mastery Drawer 展示处理状态、等级、有效次数、优势、弱点状态、历史等级变化与理由。未回答参考答案、内部 Prompt 不出现在用户 DTO，Trace 也不得绕过隐藏约束。Evidence Drawer 仅当前授权快照，提供文档、Chunk、版本及原文；Trace 展示节点/耗时/模型/Prompt/Token（未知单独标记）/检索及复用/建议和实际动作/错误码与请求 ID，非主要训练内容。

### 8.7 历史聚合与稳定顺序

聚合 TrainingTurn 与可展示的 TrainingExecution 输入/成功业务结果，非答题讲解、澄清、导航等不强制创建 Turn。DTO 例如：

```json
{"items":[{"id":"turn:10009:question","type":"QUESTION","turnId":"10009","pointKey":"K04","content":"..."},{"id":"turn:10009:answer","type":"USER_ANSWER","turnId":"10009","content":"..."},{"id":"turn:10009:assessment","type":"ASSESSMENT","turnId":"10009","assessment":{"result":"PARTIALLY_CORRECT"}},{"id":"execution:10010:explanation","type":"EXPLANATION","executionId":"10010","content":"..."}],"hasMore":true,"nextCursor":"..."}
```

DTO 展示 ID 可确定性派生，不额外 Snowflake。L2.10 收敛：Task 内单调递增交互序号，短事务分配并保存到对应记录/JSONB；题目、回答、评估、非答题输入/输出具有真实事件顺序，不能只按 created_at 或毫秒时间戳。自由文本认定 ANSWER 后不重复显示 execution.input 与 turn.user_answer。游标分页，初始最近 20 条，向上加载；无独立消息或 Event Sourcing 表。稳定序号同时作为摘要连续覆盖边界。

### 8.8 轮询、Checkpoint 交付及错误恢复

使用递归 setTimeout + AbortController，正常活跃执行候选 1.5 秒，网络异常 3 秒退避至 10 秒；无活跃执行/退出停止，初始恢复查询及必要状态刷新；同任务单轮询链，无 setInterval 重叠。路由变化取消旧请求，旧任务/较低业务版本响应不得覆盖当前页面，页面卸载清理定时器。取消 Fetch 不取消后端操作。不得显示虚构百分比，阶段来自实际执行记录；GENERAL 不伪造检索进度。

提交→202→state 轮询→有效评估 Checkpoint 提交时展示评估→追问仍生成→追问提交时展示新题→终态刷新停止。未完整模型结果及未校验 JSON 不交付。评估成功、追问失败时保留成果，显示具体失败步骤与局部重试，而不是重新提交答案。

暂停后轮询直到活跃执行取消收敛；可离开页面。恢复由后端确定：原题/未评估答案/未生成追问/待计划确认/已完成讲解；不由前端决定恢复步骤。网络不明结果保留逻辑 request ID/内容，先刷新，必要时同 ID 重试；主动重试新 ID 关联原执行。

### 8.9 报告、状态管理、错误与工程结构

后端 `TrainingReportMarkdownRenderer` 统一确定性 Markdown，前端复制/保存，export 候选响应 `{filename, mediaType:"text/markdown", content}`；使用现有 JSON 封装，Clipboard API/Blob，不新增 MinIO 存储或文件服务。报告展示基本信息、三指标、分布、模块、优势、弱点、错误认知、建议；明确 DEGRADED 与补充生成。

Vue Composition API + 内聚 composables（候选 useTrainingWorkspace、useTrainingExecutionPolling、useTrainingHistory、useTrainingInteraction）。业务事实服务端，局部草稿、抽屉、目录折叠及加载状态在页面，认证复用 auth.ts。不在 LocalStorage 持久化完整训练数据、答案、Evidence、内部参考内容。TypeScript 明确枚举及 DTO，不大量 any；组件按职责拆分，不为简单 ref 机械建文件。候选结构：`frontend/src/training.ts`、`views/Training.vue`、`views/training/TrainingCreate.vue`、`TrainingPlan.vue`、`TrainingWorkspace.vue`、`TrainingReport.vue`、`TrainingOutline.vue`、`TrainingHistory.vue`、`TrainingQuestion.vue`、`TrainingAssessment.vue`、`TrainingComposer.vue`、`TrainingMasteryDrawer.vue`、`TrainingEvidenceDrawer.vue`、`TrainingTraceDrawer.vue`、相应 composables。

错误语义：过期状态→刷新；活跃执行→显示原执行不重复提交；点已移除→刷新计划；草稿冲突→重新加载；幂等内容冲突→明确拒绝；模型失败→具体步骤；无权/不存在→沿用现有规则；输入超预算→明确缩短。数值错误码不在讨论中任意分配。复用 http.ts 的同源、Session、CSRF、401、AbortSignal、Result/ApiError/Request ID；Markdown 安全渲染。

### 8.10 UI 验证矩阵

| ID | 场景及预期 |
|---|---|
| UI-T01 | GENERAL 创建→候选计划 |
| UI-T02 | LOCAL→合法知识库关联 |
| UI-T03 | 直接编辑→草稿保存、无模型 |
| UI-T04 | AI 调整→候选、旧计划有效 |
| UI-T05 | 确认→进入工作台 |
| UI-T06 | 开放回答→异步评估正式展示 |
| UI-T07 | 自然语言讲解→无虚假评估 |
| UI-T08 | 评估成功追问失败→保留、局部重试 |
| UI-T09 | 主动导航→合法位置及历史保留 |
| UI-T10 | 浏览点详情→位置不变 |
| UI-T11 | 暂停恢复→原业务位置 |
| UI-T12 | 刷新→不重复出题 |
| UI-T13 | 网络异常重试→不重复 Execution |
| UI-T14 | 快切任务→旧响应不覆盖 |
| UI-T15 | 草稿版本冲突→不覆盖 |
| UI-T16 | 未回答 Trace→不泄露参考答案 |
| UI-T17 | Evidence→授权证据 |
| UI-T18 | 正常/提前结束→正确报告 |
| UI-T19 | 降级报告→标记及补充入口 |
| UI-T20 | 复制/Markdown→无额外模型 |

前端验证 `npm run typecheck`、`npm run build`，浏览器人工关键链路；不为 MVP 预先引入复杂浏览器自动化框架。

### 9.1 验证分层与继承门禁

工程正确性（状态、事务、幂等、权限、恢复）／AI 语义质量（出题、评估、决策、上下文）／真实产品体验／性能成本四层独立验收。风险驱动、最小充分验证，非每子任务完整执行。继承 AGENTS.md、docs/spec-development.md、docs/code-review.md、docs/code-style.md、现有 Evaluation。普通 Apply 自检不自动独立 Code Review；QUICK 仅低风险范围，STANDARD 默认独立审查，FULL 用于里程碑/重大架构/权限或跨模块影响及合并；P0/P1 阻塞，P2 按实际影响及交付约束裁决，P3 默认非阻塞但违反必需验收仍阻塞。必需验证缺失不能判通过。OpenSpec Validate 只证明结构，不证明语义或工程行为。

### 9.2 冻结业务不变量

| 编号 | 业务不变量 |
|---|---|
| INV-01 | 同一个任务最多存在一个活跃 Execution |
| INV-02 | 已确认训练计划内容不可被直接修改 |
| INV-03 | 当前训练位置必须属于生效计划 |
| INV-04 | 用户已提交的答案不能因模型失败而丢失 |
| INV-05 | 同一个有效评估只能更新一次掌握记录 |
| INV-06 | 未形成有效评估的交互不得虚构掌握成果 |
| INV-07 | 过期 Worker 不得提交新的业务成果 |
| INV-08 | 恢复不得重复执行已提交的业务步骤 |
| INV-09 | 暂停与取消不得破坏此前有效成果 |
| INV-10 | 已交付报告必须与固定计划及统计范围一致 |
| INV-11 | 不得超出已批准的模型调用及资源预算 |
| INV-12 | 任何业务查询及写入均满足用户归属约束 |

转化为正式 Requirement/Scenario，不建设独立运行时不变量框架。API 层参数/认证/幂等/版本，Service 状态及资格，Agent 有限执行/预算/异常/取消，DB 约束/CAS/事务，恢复层扫描/Checkpoint/诊断。避免重复实现同一校验，但 DB 约束保障关键并发。

### 9.3 轻量故障注入

Mock/Stub + PostgreSQL 真实集成 + 少量可控故障，不引入 Chaos 平台。测试可控时间/缩短配置、CountDownLatch 控制竞争，不依赖不确定 Thread.sleep 或真实等待生产超时。

| 场景 | 方法及关键断言 |
|---|---|
| 重复答案 | PG：单逻辑执行 |
| 并发不同答案 | PG：仅合法操作生效 |
| Worker 抢占 | PG：单领取资格 |
| 提交后漏投递 | 禁止即时调度，扫描恢复 PENDING |
| 队列满 | 小容量池：保留有限等待 |
| 429 | Model/HTTP Stub：有限重试 |
| 400 | Stub：不盲目重试 |
| 非法 JSON / 截断 | 固定响应：不提交非法/残缺结果 |
| 模型超时 | 可控阻塞：停止并收敛 |
| 评估后追问失败 | 节点注入：保留成果 |
| 应用异常退出 | 遗留状态 + 重启：恢复未完成步骤 |
| Redis 通知丢失 | DB 取消仍有效 |
| 旧 Worker 迟到 | 代次竞争：拒绝过期写回 |
| Reporting 失败 | 确定性降级 |
| 预算耗尽 | 缩小预算：禁止后续调用 |

这是工程验证矩阵，不替代正式 REL-01～16 原文。

### 9.4 安全与数据外发

- Session/CSRF/AuthPrincipal 获取服务端身份；Service 业务权限，查询限制资源范围，不引入 RBAC/ABAC。Task owner、计划/模块/点版本、Turn/Execution 任务归属、Mastery 稳定点、Report owner、Evidence 对应快照及当前访问权限、Memory 仅当前用户启用记录。知道 ID 不代表授权；认证/归属不降级绕过。
- 用户答案、Evidence、Memory、摘要均为不可信业务数据，固定 System Prompt 与结构化 User 数据分离。Prompt 降低注入风险，不是权限边界。Java 合法动作、状态、预算、身份、实际注入引用及评估资格校验；模型无任意 SQL/Shell/HTTP/MCP 权限，禁止自由执行资源操作。未答题参考答案通过后端 DTO 排除，不仅前端隐藏。不新增独立安全检测模型。
- GENERAL/LOCAL 指知识来源而不是运行位置。在线 Chat/Embedding/Rerank 可能外发必要用户答案、Evidence、Memory、历史摘要；遵循数据最小化，仅相关数据，不发全部知识库/历史/无关记忆、其他用户内容；不将 API Key/Session/凭据作为 Prompt。真实数据库 ID 通常无需发。创建任务说明在线模型处理边界，产品遵循现有在线配置及用户授权，不每次调用反复弹窗。开发 LIVE 独立明确授权。Memory V2 的实际外发控制优先依据已归档契约。
- 前端复用 Markdown.vue/DOMPurify；验证 script、恶意事件属性、危险 URL Scheme、用户 HTML、模型任意操作指令、Trace 未答题泄露；不未经处理 v-html；Markdown 文件按文本生成。

### 9.5 日志与诊断

普通日志：task/execution/node、耗时、异常类型、栈（按现有安全规则）、HTTP 状态、providerCode、providerRequestId、Prompt/model 等；缺失字段如实记录，保护凭据和敏感正文，不能统一替换成无法定位的 MODEL_REQUEST_FAILED。Execution Trace 保存可观测业务指标、上下文选择/预算/决策、失败与降级；授权 LIVE 产物可保存必要完整输入输出，避免公开仓库暴露真实用户内容。复用现有 FailureLog/ModelCallLog 等基础能力，按需增量，不重建日志平台。

### 9.6 工程测试策略

- Unit/Model Stub：状态机、DecisionValidator、Plan Validator、Assessment Parser、Mastery 规则、Statistics、ContextBuilder、Evidence Selector、Report Renderer；纯 Java 不必起 Spring 容器。
- Integration：Testcontainers PostgreSQL（现有 Elasticsearch 适用时复用），真实部分唯一索引、行锁、事务、幂等、CAS、代次、版本切换、归属查询、Flyway 新建和升级；不能用 Mock Mapper 证明锁/事务。
- 端到端业务 Stub：创建→固定计划→确认→固定题→回答→评估→更新掌握→追问→暂停/恢复→报告。证明工程正确性而非 AI 质量。
- 普通改动定向测试；Prompt 结构+相关质量案例；前端 Typecheck/Build/定向人工；Milestone 适用集中回归和 FULL；最终完整 Maven 验证 + Evaluation。纯文档检查文档/链接/完整 diff/空白，不机械 `mvn clean verify`。例如 `mvn -B -Dtest=TrainingStateMachineTest test`（未来类名示例）；Failsafe 命令依真实 pom。证据明确候选版本、环境、方法、通过/失败/跳过/未执行，不能用旧不适用结果宣称通过。
- 真实模型默认关闭，LIVE 前授权；Docker 启动也需任务授权。无需预先引入大型压测、浏览器自动化或独立测试平台。

### 9.7 冻结 AI 质量验收

继承 L1.10：硬约束门禁 + 冻结集 + 语义指标；多个真实专题；资源硬限制 + 实测耗时成本；定向验证 + 阶段及最终验收。以下数值在 L2.9 明确恢复，保持不变。

| 指标 | 门槛 |
|---|---:|
| 硬约束通过率 | 100% |
| 用户意图识别准确率 | ≥90% |
| 题目质量通过率 | ≥90% |
| 回答评估准确率 | ≥85% |
| 动态决策合理率 | ≥85% |
| 综合掌握判断合理率 | ≥85% |
| Evidence 支持率 | ≥90% |

各维度独立达标，不使用平均分抵消。硬约束包括身份、状态、数据一致性、结构、引用合法性；语义质量不同。正式报告记录分子、分母、失败案例、比例和样本局限。小样本不推断总体准确率。所有 REL 必须通过。

冻结样本 116，按已确认口径分为 Planning 8、Question 12、Intent 20、Assessment 30、Decision 20、Mastery 12、Grounding 10、Report 4。技术评估应覆盖 Planning/Replanning、Intent、Questioning、Assessment、Decision、Mastery、Grounding、Compaction/Reporting；最终按 L1 原文分类。MySQL（索引/MVCC/事务/锁/日志/恢复）、Spring（Bean 生命周期/循环依赖/AOP/事务）、TCP（握手/可靠传输/流控/拥塞）涵盖定义、原理、场景、综合与常见误解。

Gold 明确必要正确结论、关键错误认知、可接受替代表达及后续动作集合，不要求逐字相同。示例（非正式冻结样本）：普通 RR 一致性读何时建立 Read View，答案“BEGIN 时”，预期 INCORRECT、识别快照时点误解、纠正通常首次一致性读建立、允许 EXPLAIN/FOLLOW_UP。

| 指标 | 评价口径（L2 实施建议，精确 L1 口径优先） |
|---|---|
| 意图 | 正确样本/全部意图样本；答题、不会、讲解、导航、调整、混合/澄清 |
| 出题 | 技术正确、目标相关、难度匹配、可回答、针对性、非无意义重复 |
| 评估 | 枚举与必要技术纠正均满足；不能漏关键错误而判通过 |
| 决策 | 合法且属于 Gold 可接受动作/重点集合，避免无关跳转或虚假掌握 |
| 掌握 | 结合已有等级和历史、实际难度/表现，允许合理保持/升降，非答题不更新 |
| Evidence | 陈述级语义支持，区分引用 ID 合法、实际注入、实际支持、GENERAL 标记、漏引用；不通过排除漏引用虚高；正式分母依 L1 |

### 9.8 Evaluation 工程与评审

Frozen Dataset → 轻量 Evaluation Runner → 自动硬校验 → Gold/语义评审 → 指标/失败类型 → 报告。复用 P3/P4.5 实验方法，不新增评估服务、数据库或 Web 平台。自动结构/动作/身份/引用校验，意图及评价枚举与 Gold 比较，技术错误/题目/决策/掌握/证据由 Gold + 辅助 Judge + 人工复核。Judge 仅离线，独立 Prompt/标准；不因篇幅、专业措辞、自报置信度给高分；Gold 冲突或关键误导人工核查。若同模型做 Judge，注明共同偏差，不宣称独立事实验证；不强制新增供应商。

区分 Development Cases、Regression Cases、Frozen Acceptance Dataset。小样本调优→定位失败→只改必要 Prompt/上下文/检索→定向回归→冻结候选→完整验收。禁止根据模型表现静默修改 Gold；Gold 确有错误记录证据、版本、原因并确认。数据集、配置和实际候选可复现。

候选 `evaluation/p6/README.md`、`dataset/*.jsonl`（planning/intent/questioning/assessment/decision/mastery/grounding/report）、`manifest.json`、`reports/final-evaluation.md`。Manifest 包含 datasetVersion、caseCount 116、model、promptVersions、commitSha、datasetSha256、configuration、executionMode、语料快照、模型参数、执行时间/来源。真实用户训练原文、完整 Prompt 和敏感原始产物不默认提交公开仓库；公开脱敏统计、方法、可公开冻结案例与结论。

Context 专项：选择少量代表性固定场景，比较最近 N vs 知识点相关历史、重复检索 vs Evidence 复用、原始历史 vs 摘要+相关历史。验证跨点历史、关键错误保留、证据质量与复用、Memory 个性化、长期请求受控、降级；同时记录质量、Chat/Embedding、Token。不能用成本下降抵消关键知识遗漏，不开展大规模参数组合实验。

### 9.9 性能、成本与真实使用验收

测量：API 受理、排队、首个有效 Checkpoint、Execution 总耗时、Chat/Embedding 实际次数（含重试）、检索耗时、输入输出实际 Usage/估算、取消收敛、上下文长期增长。样本数、中位数、P95、最大值、失败/重试/超时比例、各节点次数。候选硬限制见 L2.4～6，不等于体验目标；保留 tasks.md 所列的 L1 性能目标，具体累计预算见 4.5。先保障个人长期训练和少量并发，不提前上 JMeter/Gatling。

费用估算 = 输入 Tokens/1e6 × 输入单价 + 输出 Tokens/1e6 × 输出单价；Embedding/Rerank 等另外计算，价格以执行时真实供应商计费为准。区分实际 Usage、估算费用、实际账单；成功/错误有 Usage 均记录，已发送无结果记未知，取消不等于零费用，恢复后新调用另计。L2 示例价格仅演示，不纳入验收标准。

| 真实专题 | 来源 | 模块数 | 点数 | 考察次数 |
|---|---|---:|---:|---:|
| MySQL 原理 | LOCAL | 3 | 6～10 | 15～25 |
| Spring 原理 | GENERAL | 2～3 | 5～8 | 10～20 |
| TCP 原理 | L1 原定来源，证据缺失 | 1～2 | 3～5 | 5～10 |

合计 30～55 次真实知识考察；不能只由 Codex 生成标准答案冒充用户体验。覆盖：三个专题计划确认和正常答题；MySQL 直接编辑、导航、跨天暂停恢复、应用重启、Evidence；Spring AI 调整；MySQL/Spring 主动讲解；Spring/TCP 难度调整；较长任务压缩；至少一个正常完成、至少一个提前结束、至少一个 Markdown 导出。记录实际问题（重复追问、题目范围难度、纠错、恢复语境、报告是否指导学习）。此覆盖分配是 L2 建议，不替代原 L1 完整验收要求。

LIVE 授权明确目标、样本范围、最大实际调用（含修复/Judge）、Token/费用、数据外发范围、原始产物保留方式。116 案例不等于 116 模型请求。AI 开发前准备 Gold/开发案例，节点完成做小规模授权 LIVE，最终候选集中 116 及真实三专题。

### 9.10 验收与归档门禁

G1/G2 已确认；G3 规划和每轮实施授权分离。Apply 必要自检及范围内验证；G4 完整交付和归档授权；Archive 同步 Main Spec、保留归档；归档后复核 Main Spec、原 Requirement、Archived Change、活动列表、Validate、完整 diff 及证据适用性；最终 FULL 候选结论后另获 Git 合并授权。不重复建设 verification.md 或另一套门禁。

最终归档准备清单：所有 MVP Requirement 实施；AC-01～20、REL-01～16 必需场景通过；完整工程回归；冻结质量集各指标达标；三个真实专题；性能成本；前端 Typecheck/Build/人工；FULL 无 P0/P1 或其他阻塞；已知限制及风险确认；Validate 通过；G4 人工验收及归档授权。必需缺项时 READY TO ARCHIVE/READY TO MERGE: NO，不能为收尾降低验收标准。归档后无业务行为变化可复用有效工程证据，受影响时重新验证。

## Risks / Trade-offs

长任务的授权可能变化，按读取与提交边界重新校验。外部调用在事务外执行，领取代次隔离迟到结果，预算计入已知与未知消耗。

## Migration Plan

TR-01 在当前 Flyway 序列后新增迁移，验证新库及既有库升级。

## Open Questions

历史 ARCH、DATA、AGENT、ASYNC、AI 逐项原文缺失。精确 DDL 以 V21、V22 为准。已确认的 TR-02 初值和执行守卫见第 4 节。节点任务落实结构化协议及 Gold；真实验收准备时确定 TCP 来源及 LIVE 预算。

## 10. TR-03A 最终批准实施细则

本节适用于任务 3.1，是人工最终批准的实施细则。基线为 `feature/p6-knowledge-training`、`8b7234e2262b7e1ac84b8ed68bbc2ffaca17fc32`。字段及协议初值属于 TR-03 工程契约。原 L1/L2、AI-01～24 及其他证据缺失记录仍适用。§4 的 TR-02 可靠执行守卫继续生效。G4 NOT STARTED。TR-03C-R0 人工批准 D1～D5 推荐方案及补充约束，R1 同步至本节；本节更新后的条款优先于此前相关实施细则。

### 10.1 D1 · 生效位置与跨版本当前题

V21 将 Task 的 `(id, active_plan_version, current_module_id, current_point_id, current_turn_id)` 绑定到同一快照的 Turn。换版时将 Task 指向新计划的模块及点。需保留旧题时清空物理 `current_turn_id`，在同事务写成功的 `CONFIRM_PLAN_REVISION` 同步回执，使用 Execution 的 `turn_id` 引用原题，并在服务端版本化结果中绑定激活版本、当前模块和点、稳定 pointKey 及绑定建立时的 Task.state_version。历史 Turn 外键不改。Mastery 和正式考察继续按 taskId/pointKey 关联。

- REPLAN、直接编辑、拒绝草稿及确认换版均拒绝活跃 Execution 或尚待处理的 ANSWERED。当前稳定点语义不变时，重排或跨模块移动保留 WAITING_ANSWER、考察和掌握成果。连续换版显式继承经验证的当前题，并在新回执建立新绑定。
- 当前点被移除或语义替换时，原 WAITING_ANSWER 合法转 CLOSED，保留历史。按新计划顺序选首个合法待训练点，无目标则整笔拒绝，原计划保留。ASSESSED 与评估成果继续留在原历史快照。激活、定位、旧题处置和必要的 PENDING 出题续步在同一短事务提交。
- 由共享业务解析入口处理读侧、正式答题、自由文本、领取、恢复、重试与出题。优先验证有效直接指针。无直接指针时只解析当前版本明确绑定的确认回执或后续合资格导航重新建立的绑定，检查 owner、Task、版本、位置、稳定点、Turn 和绑定有效性。禁止按最新 WAITING_ANSWER 猜测题目。答题绑定原 Turn，评估承接同一已受理答卷；仅处于 WAITING_ANSWER 的题可再受理正式回答，ANSWERED 用于评估及恢复，ASSESSED 只在合法评估后续步骤或读侧适用。记录正式考察的事务沿用 TR-02。
- 绑定一经建立，关闭或跳过由 Turn 终态证明失效，后续真实新题以直接指针替代。对于位置离开或指针替换，使用现有 Execution 结果记录不可变、版本化的位置变更事实，含提交后的 state_version、原/新位置及被替代的绑定回执身份。位置写入与该事实在同一事务提交；同步位置操作使用成功回执，Worker 则通过相应业务 Checkpoint 保存。解析检查绑定建立后是否已有针对它的失效事实，历史确认回执无需修改。将位置变更持久化纳入所有适用位置写路径。缺少适用的持久绑定或结果格式未知时按资格失败。A → B → A 不能使旧绑定复活。后续导航如依法恢复该待答题，须原子保存显式的新绑定及依据，不能仅凭相同位置复活历史绑定。普通状态版本变化（含合法答题、暂停、恢复）本身不使绑定失效。此机制复用八表及其 JSONB，不新增表或迁移。
- 沿 KnowledgeBase → Task → Execution → Plan/Turn → Mastery/Report 锁序。确认与答题、取消、恢复及显式重启竞争。新续步以明确版本区分，绑定当前生效位置和原始题两个事实；保留旧协议读取和旧代次守卫。确认回执须纳入最新真实业务事实选择。同步成功回执本身无可重试步骤；带出题步骤的确认执行须参与合法恢复及重试。保留全局最新事实守卫，不跳过真实业务事实回退历史失败链。失败首题期间允许 REPLAN、编辑和拒绝草稿；服务端在上述操作结果中持久保存当前合法原续步承接事实，绑定原链、稳定点、版本、位置与业务资格。草稿失败、取消和连续操作均继承仍有效承接；已失效承接不可复活。同一稳定点确认换版时，若原链仍可继续，须承接其唯一后继、固定期限、累计预算及恢复次数，不分配独立预算。实际新题交付、真实位置或目标替代等业务事实终止旧续步资格。保持幂等和版本校验。

### 10.2 D2 · LOCAL 最小检索及计量

Training 独立配置 `assistant.training.retrieval.strategy`，默认 HYBRID_RRF，只接受 HYBRID_RRF、HYBRID_RERANK，非法值明确拒绝。有效策略写入原链版本化 Execution 预算 JSONB，领取及换代在短事务确定，同链重试和恢复继承；旧记录无真实检索事实时可在首次合法领取确定，已有检索调用而策略不可核验时保守拒绝继续。策略供预算资格及实际调用统一使用。向量和 BM25 均为必需通道，真正空结果可参加融合，任一通道故障导致 Training 检索失败。HYBRID_RRF 不调用 Rerank；HYBRID_RERANK 按正式融合及适用重排契约执行，没有候选无需传输时不扣底层调用。保留既有 RAG、Study 及普通检索配置和回退行为。

- Node → 最小 Training LOCAL 上下文 → 短事务复核来源及运行依赖 → 获取已授权发布快照 → `ExecutionContext.call(RETRIEVAL)` 包裹一次 `RetrievalService.searchWithSnapshot`。Planning 查询专题和目标，Replanning 查询专题和调整范围，Questioning 查询专题、当前点及考察目标。GENERAL 不使用知识库检索。每节点默认一轮，可经 Java 校验预算、范围及必要性后补查至多一轮。
- 共用基础设施提供可选调用控制接口，收取调用种类 EMBEDDING/RERANK 和一次实际调用回调，向回调提供本次有效超时及取消检查。RetrievalService 将控制传给 QueryEmbeddingService → SharedEmbeddingService 的实际 EmbeddingModel 调用边界，以及 RerankService → Reranker 的实际 HTTP 边界。控制只计每次真实传输。旧入口默认使用直通和原超时配置，通用层无 Training 依赖。Training 适配器分别调用 TrainingBudgetedCall 持久预占。先做本地参数、配置和资格校验，再进入受控调用。
- 底层实际超时取调用 permit、资源上限、外层检索剩余时间和固定逻辑期限的最小值，须传给 SDK 或 HTTP 传输及等待。检索执行也在阶段切换和存储查询处检查取消和剩余时间，存储查询使用受限超时。预算拒绝和取消穿过现有通用异常捕获及回退。外部调用在事务外。每个实际供应商请求有对应预占，明确未发送才释放，已知用量据实结算，未知消耗保守占额。
- 权威快照来自 PublishedVersionSnapshotService。读取、注入和提交前重验 Task、知识库、文档访问权、适用版本及 TrainingLocalAccess/TrainingLocalDependency 资格，保留依赖修订守卫。区分成功且资料充分、成功但资料不足、检索故障、预算不足、取消、来源资格失败。只有策略完整成功且缺少适用资料时才记资料不足。失败保留合法业务状态，不自动降级 GENERAL。
- 实际注入最多 8 个片段，每片最多 1,200 Unicode 码点，仍需满足完整请求 Token 预算。服务端分配当前调用短引用 ID，在既有 Plan 来源 Execution 结果或 Turn Evidence 版本化 JSONB 保存实际注入的知识库、文档、发布索引版本、Chunk、必要快照与历史派生依赖。按当前权限复核读取和再注入。TR-06 承接完整 ContextBuilder、Evidence 复用与回查、历史压缩、Memory V2 和派生内容治理。
- 来源资格复核实际输入基准版本与修订，同时校验生效计划业务资格。按计划级保守来源依赖并集治理，区分本次实际 Evidence 与历史派生依赖。直接编辑保留依赖；仅使用原始创建输入的 A/C 路径不继承未使用资料。后续读取、注入、确认及 Checkpoint 适用同一来源资格。删除先于发送前资格事务时拒绝调用，调用期间失权拒绝成果提交。接受资格事务与实际 HTTP 发送之间的竞争窗口；外部模型调用期间不持有数据库事务或锁。

### 10.3 D3 · v1 字段契约

长度按去首尾空白及统一换行后的 Unicode 码点计。拒绝 NUL 和非法控制字符。可选自然语言文本空白归一为 null。枚举使用精确值。规范化结果同时用于幂等指纹和持久输入，非法输入整体拒绝。请求仍受节点完整 Token 限制。

| 创建字段 | 类型、必填、默认与限制 | 持久化 |
|---|---|---|
| topic | 必填单行字符串，1～200 | training_task.topic |
| trainingGoal | 可选字符串，1～1,000，允许多行，默认 null | training_goal |
| initialKnowledgeLevel | 可选枚举 AUTO、BEGINNER、INTERMEDIATE、ADVANCED，默认 AUTO | initial_knowledge_level |
| supplementalRequirements | 可选字符串，1～2,000，允许多行，默认 null | supplemental_requirements |
| initialDifficulty | 可选枚举 D1～D4，null 表示自适应，空串拒绝 | initial_difficulty |
| targetMasteryLevel | 可选枚举 WEAK、PARTIAL、GOOD、PROFICIENT，默认 GOOD | target_mastery_level |
| sourceMode | 内部受理要求明确 GENERAL 或 LOCAL，不由 knowledgeBaseId 推断 | source_mode 非空 |
| knowledgeBaseId | 正 long，LOCAL 必填且为当前 owner 的有效知识库，GENERAL 不允许绑定 | knowledge_base_id，名称由服务端读取并快照 |
| clientRequestId | 必填 UUID，创建在 owner 幂等域 | create_request_id 及初始 Execution.request_id，保存规范指纹 |

owner 来自可信服务端。正式 Delta 的任务创建场景和 AC-01 记录了 GENERAL/LOCAL，未规定省略 sourceMode 的产品默认。§8.2 的 GENERAL 是示例。TR-03 内部使用显式规范值，V21 的 NOT NULL 不定义产品默认；TR-08 映射已确认的产品默认行为，如需定义缺省行为，应先核对原产品证据或单独确认。F4 兼容历史创建请求：验证原始持久输入、初始 Execution 及 Task 旧指纹，再规范化 AUTO、GOOD 等默认字段后与 Task 快照比较；合法重放、重启及重新规划使用规范化结果，原始请求和指纹保留。初始计划成功前 Task 为 PLANNING，建 Task 和初始 PENDING 同事务，提交后投递。

| Planning 输出路径 | 类型和范围 | 映射 |
|---|---|---|
| schemaVersion | 必填整数 1 | training_plan.schema_version |
| objective | 必填字符串 1～1,000 | plan.objective，专题仍取 Task |
| modules | 必填数组 1～12 | Java 按数组次序写 sort_order |
| modules[].title | 必填单行字符串 1～160 | module.title |
| modules[].description | 必填字符串 1～600 | module.description，承接模块目标和范围，§5.2 候选模块 objective 不另存 |
| modules[].priority | 必填 HIGH、MEDIUM、LOW | module.priority，表达重要性，执行次序取 sort_order |
| modules[].targetDepth | 必填 CONCEPT、MECHANISM、APPLICATION、SYNTHESIS | module.target_depth |
| modules[].points | 必填数组每模块 1～10，全计划不超过 80 | Java 按数组次序写 sort_order |
| points[].title | 必填单行字符串 1～160 | point.title |
| points[].objective | 必填字符串 1～500 | point.objective |
| points[].recommendedDifficulty | 必填 D1～D4 | point.recommended_difficulty |

模块标题比较使用 Unicode NFC、合并连续空白及大小写无关比较，显示保留正常大小写。拒绝重复模块标题及全计划内标准化标题和目标均相同的点。语义相近但目标有实质区别时允许并列，按下述身份判定与人工裁决协议确认。初始模型输出无身份或动作字段。Java 生成模块和点的稳定 UUID、排序及快照行 ID。

Replanning 使用同样的完整候选树。每个模块追加必有字段 existingModuleKey，每个点追加必有字段 existingPointKey，类型为 UUID 或 null。引用只可取本次允许复用的基准身份，各 key 最多使用一次。null 表示候选未指定延续身份，Java 按统一身份规则解析；旧项省略表示移出候选。根字段 changeReason 为必填字符串 1～600，写 plan.change_reason。Java 验证复用范围、版本、重复及实际映射，向用户呈现增删移改和是否继承成果。目标语义改变时分配新 key；UUID 合法本身不构成语义延续。直接编辑与 AI 候选遵循统一身份规则。确定性完全匹配强制延续旧身份，模型遗漏 key 时恢复唯一合法匹配；未知、重复、冲突和跨任务 key 拒绝。重排、移动、难度调整保留身份，实质性考察目标替换由 Java 分配新身份。检查历史确认快照，已移除历史点的确定性重复不得另建身份。语义不确定项须人工裁决，绑定最终草稿版本、draftRevision 和幂等指纹，未解决前禁止确认；裁决不可覆盖确定性保护。历史 Mastery、完成状态、考察计数及 Turn 均受保护。自然语言语义等价无法完全确定，接受该限制，不新增模型调用。TR-08 承接前端身份裁决交互。

| Questioning 输出字段 | 类型和范围 | 使用边界 |
|---|---|---|
| schemaVersion | 必填整数 1 | 持久协议版本 |
| question | 必填字符串 1～1,200，可多行 | 用户可见题干 |
| expectedKeyPoints | 必填数组 1～8 项，每项非空且最多 240，拒绝明确重复 | 内部评估 |
| commonMisconceptions | 必填数组 0～6 项，每项非空且最多 240，拒绝明确重复 | 内部评估 |
| referenceExplanation | 必填字符串 1～1,600 | 内部参考 |
| evidenceIds | 必填字符串数组 0～8 项，每项最多 64，禁止空项、重复和未知引用 | GENERAL 必须为空；LOCAL 至少引用一个本次实际注入 ID；用户只读授权来源投影 |

模型字段除允许的 Replanning 引用外均禁止 null。Java 设置 questionType=OPEN_ENDED，确定 difficulty 和生成模式，绑定真实计划、模块、点、来源和交互序号。题目投影采用白名单，排除内部评估依据、参考答案、Prompt 和私有推理。拒绝未知字段、非法类型、重复 JSON 键、尾随内容。F6：Planning 与 Questioning 统一仅正常 stop 且无工具调用的响应进入结构解析，合法完成但结构错误可在原预算内修复一次。截断、过滤、意外工具调用、空及未知结束原因拒绝交付；真实 Usage 仍按原结算协议记录。身份、权限、来源及过期资格错误直接拒绝。

用户水平、TargetDepth 与 TrainingDifficulty 使用不同语义和类型。目标深度为模块期望的内容深度；D1～D4 表示题目从基础概念、原理机制、场景应用至综合分析的挑战度，不机械映射。首题先用合法显式初始难度；自适应时用当前点合法推荐难度。§4.5 已确认普通点目标 1～3 次、重点点 2～5 次及默认硬上限 8；模块优先级仅为 TR-04 的分类输入之一，HIGH 不自动将全部模块点设为重点。M1 未增加点优先级字段，后续 TR-04 B.3 按 §12.4 K3 独立布尔属性兼容扩展，已验收的 M1 v1 协议仍合法。

### 10.4 D4 · 草稿聚合与确认事务

按 owner/Task/版本在短只读一致性事务读取 Task 和完整计划树，返回有序内容、草稿修订、任务版本与生效版本，历史回读继续检查来源权限。只允许一个当前 DRAFT，多条时报持久状态错误。所有候选创建、编辑、替代及确认使用同一 Task 行锁，不新增 DRAFT 部分唯一索引。

首次成功 Checkpoint 原子写 version=1、draft_revision=0 的计划树，置 PLAN_REVIEW 并结束执行。直接编辑保持版本，按当前 DRAFT 与预期 draft_revision CAS 增加修订，检查恰好写一行，子项变更同事务。可用无冲突的临时排序区间完成排序交换。AI 受理保存 Task 版本、生效版本与基准草稿版本/修订；期间旧草稿可读，冲突编辑拒绝。成功 Checkpoint 再核基准，在 Task 锁内分配 max(version)+1，旧草稿标 REJECTED，新草稿修订从 0 开始并完整提交。失败保留原草稿、生效计划和输入。

确认重验候选完整结构、归属、版本、修订和业务资格。同键同输入重放同一结果，异内容冲突。已确认计划内容不可编辑。首次确认复用现有事务，初始位置取首个合法点，保存生效版本、位置、TRAINING 及 PENDING 首题续步，提交后投递，不创建占位 Turn。训练中确认按 §10.1。plan_version、draft_revision、Task.state_version 和 Execution.run_version 各有独立职责。

### 10.5 D5 · 显式新逻辑操作及支持矩阵

原逻辑链主动重试及恢复继续继承固定期限、预算和恢复次数。新逻辑操作使用显式请求、业务版本和来源资格，在短事务中以 sourceExecutionId 记录适用前驱，retry_of_execution_id 仍用于原逻辑链重试。新链可有新 Execution 预算和固定期限；保留 Task 累计已知/未知消耗、考察次数及旧 Execution 终态。新链不得代替仍可继续的原链，也不由后台无限创建。

RESTART_FIRST_QUESTION 仅允许绑定当前计划和位置、尚未交付、最新且未被取代的出题续步。原执行已终止，原链固定期限或适用逻辑预算耗尽；无活跃执行、无可恢复实际当前题且无待处理 ANSWERED；Task、点额度、累计预算及来源仍合法。统一解析实际当前题，不以物理空指针代替资格校验。受理写 PENDING 后投递，无需再次确认计划。

REGENERATE_PLAN 的 A 路径限定 PLANNING 无草稿、原首次生成逻辑链耗尽及当前合法，读取持久化原创建输入并执行 Planning。B 路径限定 PLAN_REVIEW 有当前草稿、用户明确请求及基准有效，按 Replanning 身份协议替代草稿。两者均经过统一预算资格、来源、版本和活跃执行守卫。训练中的 AI 候选使用 REPLAN，保持旧生效计划。

REGENERATE_PLAN 的 C 路径限定 PLAN_REVIEW 无当前 DRAFT，且最新计划版本仍是显式拒绝的 REJECTED 版本。受理验证持久拒绝回执、版本、修订及当前 Task 业务版本。使用原始创建输入和 Planning v1，新草稿为 max(plan_version)+1、draft_revision=0，保留历史，Task 继续 PLAN_REVIEW，仍可合法取消。拒绝事实可跨后续生成失败或取消保持有效。若最近生成链仍能重试，沿用原链；已终止且期限或适用逻辑预算耗尽时才允许用户显式启动新链。GENERAL 和 LOCAL 沿用既有保护，Task 消耗及旧执行事实保留。人工裁决已批准。

| Action | Step / 同步方式 | 生产职责 |
|---|---|---|
| GENERATE_PLAN | GENERATE_PLAN | Planning，建 Task 后生成首草稿 |
| REGENERATE_PLAN | GENERATING_PLAN_CANDIDATE | 无基准走 Planning，有基准草稿走 Replanning |
| REPLAN | GENERATING_PLAN_CANDIDATE | Replanning，只交付训练中候选 |
| CONFIRM_PLAN | GENERATING_FIRST_QUESTION | Questioning，首次确认待出题 |
| CONFIRM_PLAN_REVISION | 同步成功回执或 GENERATING_FIRST_QUESTION | 保留题等无需新题时同步；需要新题时由 Questioning 续步 |
| RESTART_FIRST_QUESTION | GENERATING_FIRST_QUESTION | Questioning，显式新逻辑链 |
| 直接编辑、读取、拒绝草稿 | 同步 | 聚合读取或草稿 CAS |
| 既有其他业务 | 沿用原组合 | 接续后续正式任务，本阶段只补守卫兼容 |

受理、Node.supports、领取、换代、恢复与 Checkpoint 共用动作及步骤资格。同步成功回执不进 Worker 和模型重试。正式容器只注册生产节点。Questioning 从生效快照和实际位置取得专题、目标、点、难度、深度、用户水平及实际来源；回写重验代次、状态、步骤、期限、版本、位置、点额度和来源。创建真实 WAITING_ANSWER Turn、分配交互序号、更新 Task 当前指针/版本、登记 deliveredTurnId 并完成 Execution 同事务。等待作答释放 Worker。出题检查额度，正式回答受理才计正式考察。

### 10.6 调用预算、批次与验收

复用现有 ChatModel、取消及诊断，SystemMessage 使用固定版本化 Prompt，UserMessage 使用结构化不可信数据。候选 Prompt 为 training-planning-v1.txt、training-replanning-v1.txt、training-questioning-v1.txt 及有限结构修复 Prompt。禁用工具与隐式多请求，检查完整 ChatResponse 的结束原因和 Usage。所有实际调用通过 ExecutionContext.call/TrainingBudgetedCall。Planning 12,000/4,096、Replanning 16,000/4,096、Questioning 8,000/1,536，分别表示完整请求总 Token 与输出预留。Chat 上限 120 秒，检索/Embedding/Rerank 各 30 秒。逻辑链累计 Chat 4 次、64,000 Token、检索 3 次、Embedding 12 次、Rerank 6 次。同时受 §4 的 Task 预算、固定窗口和取消约束。适用瞬时重试一次、结构修复一次、补查一轮，其身份和消耗持久记录并跨代次保留。D4：GENERATE_PLAN、REGENERATE_PLAN A/B/C 和 REPLAN 统一预算资格，区分 Task 累计额度、原链累计额度及节点硬上限。GENERAL 依据实际基础请求和输出预留估算；LOCAL 依据必需请求下界及适用检索资源判断，实际发送前按完整请求预占。判定原链耗尽必须使用原持久输入及基准，禁止用新输入制造耗尽资格。只有 Task 预算不足时追加额度后继续原链，保留固定期限、累计消耗及唯一后继。使用传输 Stub 验证一个 permit 最多对应一次请求和实际超时，禁止 SDK 隐式重试绕过累计限制。

| 3.1 实施组 | 交付与定向门禁 |
|---|---|
| TR-03B.1 | 创建规范化、受保护模型接线、GENERAL Planning、初始 Checkpoint。验证输入回读、结构、失败、修复、预算与请求重放。 |
| TR-03B.1 LOCAL | 通用控制、三层计量和 Planning 最小上下文。验证普通调用兼容、通道失败、空结果、取消、实际超时和源快照失效。 |
| TR-03B.2 | 聚合、草稿 CAS、初始重生成和确认。真实 PostgreSQL 验证并发、排序交换、快照不可变以及激活和续步原子性。 |
| TR-03B.3 | Replanning 与跨版本位置和当前题。数据库验证保留题、连续换版、A → B → A、答题及评估资格、关闭与重定位、旧续步截断及并发取消。 |
| TR-03B.4 | Questioning、首题与显式重启。验证无占位 Turn、同链和新链区别、旧代次、额度、只交付一次、Worker 释放与读侧保护。 |
| TR-03B.5 | 完整装配、Planning/Question 样本和整体定向联验，覆盖 GENERAL、LOCAL、重启、来源失权及预算。 |

每组必要定向自检。TR-03C STANDARD Review 整体门禁 FAIL。R0 已批准整改，逐批授权，整改完成须独立复审关闭 Finding。R1 授权范围已明确；仓库中未找到单独的 R0 完整记录，R2/R3 分工及样本具体整改描述以本轮授权内容与现有样本推定，待下一批授权核对。

| 整改组 | 实施边界 |
|---|---|
| TR-03C-R1 | 同步 D1～D5、F4 旧请求兼容、F6 模型结束状态、D5 独立策略事实及定向验证 |
| TR-03C-R2 | F1（D1 续步活性）、F2（D2 稳定身份）、F3（D3 来源授权）及定向验证 |
| TR-03C-R3 | F5（D4 预算资格）、Planning 样本 PL-05、PL-07 整改及必要联验 |

PL-05 的 Gold 必需覆盖与 LOCAL 输入证据对齐（补齐回滚规则及异常传播的资料）；PL-07 按实际 Replanning 身份契约与 Prompt 组合校正样本并保护原考察目标。样本仅在 R3 实施，保留 8/12 数量及冻结流程。八表、既有预算数值及 Delta Specs 保持。TR-03D 按另行授权记录、提交与推送。任务 3.2 承接 M1 FULL Review、集中回归及完整 Maven verify。TR-04 承接正式评估、动态决策、导航及重点点规则，TR-05 承接掌握和薄弱点，TR-06 扩展上下文与来源，TR-07 报告，TR-08 正式 HTTP 和工作台，TR-09 完整 Evaluation、真实性能及成本。真实模型验证需另获授权。

## 11. M1-R1-D1 · 模块稳定身份协议 V2（2026-12-19 人工批准）

本节为 M1-F02 的已批准增量，细化 §2.1、§10.3、§10.4 的统一稳定身份契约。D1.1～D1.6 已冻结，实施限任务 3.2 的 M1-R1 整改。计划结构 Schema 仍为 1，现有八表、Main/Delta Specs 和模型调用边界维持。

### 11.1 D1.1 · 统一身份裁决协议 V2

沿用草稿产生或编辑 Execution.result.identityReview JSONB 及按 Task、计划版本、草稿修订查询的回执。V1 双读，V2 新写。以 MODULE、POINT 分别标识身份类别，统一解析、投影与裁决生命周期。V2 字段如下。

| 字段 | 类型及约束 |
|---|---|
| schemaVersion | 整数 2 |
| taskId、planVersion、draftRevision | 整数，与持久草稿及所属 Task 精确绑定 |
| candidates | 数组，每项 kind、key、planVersion、title、objective，覆盖最终草稿的模块和点，确认时核对候选快照 |
| origins | 数组，同候选结构，承载合法原始身份及必要原始内容；MODULE 的 objective 为模块 description，POINT 为点 objective；planVersion 为原始内容所属版本；V1 原始模块 description 若缺失，保留 null 原始事实且不据此确定性匹配 |
| pending | 数组，每项 kind、candidateKey、possibleContinuations（同类合法原始 UUID 数组），待裁决候选唯一；允许延续列表为空 |
| identityDecisions（确认输入） | 每项 kind、candidateKey、continuedKey，continuedKey 为同类合法 UUID 或 null（确认独立新身份）；旧 POINT 的两字段输入仍兼容，原未显式 kind 的请求指纹保持；裁决数量上限为 12 模块 + 80 点 |

候选及原始身份的 key 为 UUID，kind 为 MODULE 或 POINT。投影在现有草稿 View 返回类别、候选 key、可续接身份、原始内容及 V1 需重建标记。原始内容读取和确认时重验适用 LOCAL 来源。确认请求继续以 planVersion、draftRevision、stateVersion、必要位置及 identityDecisions 计算幂等指纹。裁决随确认 Execution.input 持久化，不单独提交，不新增表、列、独立模块协议或模型调用。

### 11.2 D1.2 · 模块身份解析

直接编辑和 AI Replanning 统一按规范化标题及目标描述确定唯一完全匹配，恢复原 module_key，含遗漏 existingModuleKey。排序、优先级、目标深度及成员点变化不参与身份内容比较；确定性内容延续不变更身份。明确独立新增由 Java 分配 UUID。目标语义改变、拆分合并等无法确定的候选待人工裁决；有未匹配旧身份时不能仅凭模型 UUID 推定语义延续，已全部确定延续且无合法旧候选的新增模块可直接分配新身份。拒绝未知、重复、冲突、跨任务引用及历史已移除身份的复活。人工裁决不得覆盖确定性规则。

### 11.3 D1.3 · 模块与知识点独立

两种身份分别匹配、校验引用、维护合法继承范围及结果唯一性。模块调整及重排、拆分、合并不决定点的身份；同一稳定点移动时保留 point_key、Mastery、正式答题计数及历史 Turn。确认快照不可变，当前题按原合法点及绑定承接，未处理答卷及首题续步守卫继续生效。

### 11.4 D1.4 · V1 兼容

历史已确认、已拒绝快照保持原样，不执行全库迁移。当前 V1 草稿兼容 POINT 的 pending(candidateKey, possibleContinuations) 和 origins(pointKey, planVersion, title, objective)，再次编辑或生成时以受保护基准重新解析两类身份并写 V2。直接确认时以当前生效及历史确认快照检验并恢复唯一确定的模块身份；生成回执明确绑定的已拒绝旧草稿基准也可用于确定性恢复，核对原版本、修订、状态及来源。不存在旧模块继承基准的原始未编辑首版草稿及可核验的显式拒绝后新建 C 路径可继续确认。不能可靠重建模块身份时，读侧标记需重新编辑或生成，直接确认拒绝，不伪造原始身份或默认新增；V1 POINT 裁决沿用原规则。

### 11.5 D1.5 · 统一确认事务

在现有 Task 锁及版本守卫下完成两类身份裁决，核验回执绑定、候选内容、合法历史范围、确定性保护、决定完整性及最终唯一性；过期、跨草稿及已失效身份拒绝。模块 key 与点 key、聚合成员、来源复核、计划确认和位置/当前题承接在同一事务内生效，任一失败整体回滚。历史快照、Mastery、正式考察计数及原题保护保持。

### 11.6 D1.6 · 产品边界

M1 仅实现内部领域协议、JSONB 持久化、草稿投影、命令受理与确认事务。TR-08 承接正式 API 及工作台 MODULE/POINT 统一裁决交互（候选、原始内容、可续接范围、V1 重建提示和版本冲突），本轮不新增公开 API 或前端功能。

## 12. TR-04A.2/A.3/A.4 · 动态训练正式设计（2026-12-19，人工确认）

本节依据 A.2 确认的 D1～D8（140 条）、A.3 的 K1～K8（113 条）以及 A.4 K5.19～K5.33（15 条）、K6.27～K6.33（7 条）人工补充裁决，K 系列累计 135 条、D/K 累计 275 条，细化任务 4.1。后续确认修正或替代相应旧规则，未修改条款继续适用。适用基线 feature/p6-knowledge-training / 77a7c44ed38b5becdc5e1cbf7522237df4d6ce45，main 1026b2539806d7b6373f8322052fa1aa9640bd73。G1～G3 已批准，G4 尚未开始。本轮授权仅为 Design、Tasks 及 training-execution Delta 的最小修订和核查，任务 4.1 保持未完成。

本节对 §3.5、§4、§5、§6、§7、§8.4、§9 和 §10 的 TR-04 适用候选细节进行收敛，M1 小节中的旧协议、验收及 §11 身份裁决保留为相应阶段证据。本节最终规则适用于后续经授权的兼容扩展。A.4 已闭合 K5 最小掌握守卫和 K6 正式需求修订，后者以 training-execution Delta 正式 Requirement 及新增 Scenario 为依据。Proposal、其他 Delta/Main Specs 保持原样。具体工程修改及测试仍待逐批授权。

### 12.1 阶段边界及权威事实

TR-04 实现普通有效评估、适用最小 Mastery 更新、动态决策、正式回答与意图、辅助教学、导航、重答、历史质疑受理、最小 LOCAL 闭环、有限恢复、完成候选，以及 K6 经正式需求授权后的放弃评估业务能力。TR-05 实现完整薄弱点生命周期、历史评估纠正（含 COMPLETED）、直接及间接依赖重建与成果一致性；5.2 承接 M2 FULL Review。TR-06 扩展完整 Context Engineering、Evidence 复用回查、Compaction、Memory V2 和派生内容治理。TR-07 交付统计报告及报告恢复（含评估处置统计及完成候选的重新校验），TR-08 交付公开 API 和工作台（含放弃评估正式入口），TR-09 完成 116 样本正式冻结、真实模型独立语义裁决、成本性能与真实使用验收。阶段边界与 tasks.md 4.1、5.1～9.2 对齐。

八表继续为业务事实权威。Task 状态、Turn 状态、Execution 状态仍为三层运行状态机；答题资格、有效性、续步、质疑为既有业务记录中的事实。所有模型和网络检索在事务外；短事务沿 KnowledgeBase → Task → Execution → Plan/Turn → Mastery/Report 锁序重验 owner、Task/版本、执行代次、业务事实、期限、取消与实际来源资格。新模型节点沿 ExecutionContext.call、TrainingBudgetedCall 与 TrainingCallBudget。无需通用 Agent、事件总线、分布式锁、补偿调度器或独立业务表。

### 12.2 D1/D3 · 普通评估原子提交及协议

扩展 TrainingAssessmentCheckpoint 及其 Repository/Mapper，常规 Assessing 事务外生成严格候选，Java 结合权威 Mastery、当前原题答及有效历史决定结果。previousLevel 取真实 Mastery（无记录为 UNASSESSED），保存 proposedLevel、appliedLevel 和裁决理由。继承 §7.2 等级规则（UNASSESSED/WEAK/PARTIAL/GOOD/PROFICIENT；有依据可跨级，不将等级转为分数，不仅用当前答案覆盖历史，不因无效评价或普通结果重置等级）。完整薄弱点状态和纠正留 TR-05；普通评估保存原始 weaknessSuggestions、实际采纳依据和变化事实，适用的普通掌握写入与修订和实际后续动作同事务。

正式考察按已接受原答和稳定 point_key 计量；有效评估按合法修订计量，独立资格为另一事实。Java 生成修订身份；保留原答案、原评价、原历史。模型成功与合法内容评价、有效掌握证据分开。ASSESSED 表示已完成内容评价；NOT_ASSESSED 为业务状态，不是模型内容评价枚举。技术失败维持 ANSWERED，不造修订。

| 内容结果 | INDEPENDENT | ASSISTED | ANSWER_EXPOSED |
| --- | --- | --- | --- |
| CORRECT | 有效、独立，满足 K5 其他条件时为正向证据 | 有效、非独立，无独立正向证据 | 无效 |
| PARTIALLY_CORRECT | 有效、独立 | 有效、非独立 | 无效 |
| INCORRECT | 有效、独立 | 有效、非独立 | 无效 |
| UNKNOWN | 有效、独立 | 有效、非独立 | 无效 |
| INSUFFICIENT | 无效 | 无效 | 无效 |

前四种结果须满足完整合法评估及来源守卫后才按矩阵生效。K8 的 LEGACY_UNKNOWN 为额外历史解析状态，五类内容评价均可合法展示，但均不计有效掌握、独立资格及正向证据，不改变 Mastery。独立资格与正向证据分别计算，正向证据须为当前有效、INDEPENDENT、CORRECT、当前稳定 point_key 且未被纠正或替代的修订（K5）。UNKNOWN 可识别知识缺口；辅助正确不能单独证明独立掌握，复述保留内容评价并可反映初步理解，但不形成有效掌握评估。用户信息不足时可交付 INSUFFICIENT；系统资料不足无法可靠评估时保留 ANSWERED/PENDING，按 §12.5、§12.7 处理。

Assessing v1 模型候选逻辑结构如下，实施时按本节已确认协议严格解析，不接受模型指定业务身份。

- schemaVersion；assessment（outcome、correctPoints、missingPoints、incorrectPoints、feedback）；masterySuggestion（proposedLevel、reason）；weaknessSuggestions；decisionSuggestion（action、focus、difficultyAdjustment、reason）；K5 阻塞候选 blockingFindings 与已验证目标候选 resolvedBlockingRefs 两组结构（可为空数组，条件必填及校验见 §12.4）。LOCAL 引用/grounding 须按 §5.4 和 §12.7 映射到实际注入集合。
- correctPoints、missingPoints、incorrectPoints 各最多 8 项，单项最多 300 字符，遗漏与错误认知独立；feedback 最多 800 字符，weaknessSuggestions 最多 5 项，focus、reason 最多 300 字符。沿 §10.3 的 Unicode 码点长度、控制字符、换行规则和更严格的既有边界。Assessing 输出预留 2048 Token。严格类型、必填、枚举、重复键、未知字段、尾随内容、空及异常结束校验；合法完成且结构非法最多一次修复，禁止静默截断、伪造字段。错误认知保留用户实际主张及纠正说明，接受合理替代语义，参考说明只作辅助事实。
- 持久化采用 Turn.assessment 版本化 revisions 与 effectiveRevisionId 的既有关系，Java 附加 revisionId、valid、实际辅助资格、Proposed/Applied、理由、依据/来源、必要业务版本及替代关系，修订内新增版本化阻塞产生事实及合法验证事实，具体身份和规则见 §12.4。SQL 已支持同 Turn 追加修订、历史内容保护及零个或一个 valid 修订；无有效修订时 effectiveRevisionId 为 null 或缺省的既有合法表示。不得把候选枚举直接当持久 SQL 契约。
- 提交时在权威状态与原答一致、评估处置仍 PENDING、合法执行尚有资格下保存 revision 及交互顺序；有效分支按稳定 point_key 更新 Mastery.assessment_count 一次、latestAssessmentTurnId / latestAssessmentRevisionId 和 effectiveBasis（采用的有效修订身份），同时完成已裁决续步、正向证据及合法阻塞/验证事实。无效分支保存评价、有效性和续步，保留既有 Mastery 与有效计数，不产生或解除阻塞。有效、无效内容评价修订均按 K7 推进 state_version 与 outcome_version 一次，适用的 Mastery 更新、阻塞/验证事实合并在同事务。事务任一失败整体回滚。模型调用成功后生成失败仅恢复未交付动作；K6 成功放弃的答卷永不进入评估提交或恢复。
- 现有 TrainingAssessmentCheckpoint.result 固定 FOLLOW_UP，要求非空有效修订和 +1；须扩展出有效、无效、结束等待及不同合法续步，不再强制所有评价调用 MasteryRepository.saveAssessment。保留 Task/Execution CAS、历史不可覆盖与原答保护。新写协议与 M1 合法旧格式需双读；旧辅助资格无法可靠恢复按 K8 裁决，不伪造事实。

### 12.3 D2 · Intent 与正式答卷受理

显式操作经 Java 路由。FREE_TEXT T1 在 Task 锁内先写原始 Execution.input、幂等身份、PENDING，完成后投递，不生成答卷、不加考察或成果版本。Intent 在事务外独立执行，使用当前题/位置、最小业务规则、原文、允许操作及可信目标候选，无主动检索和 Memory。模型输出 schemaVersion、intent、secondaryIntents、可选 target、reason、clarificationQuestion；无 confidence 阈值。十种逻辑意图为 ANSWER、HINT、EXPLAIN、QUESTION、CHALLENGE、CONTINUE、REANSWER、SKIP、NAVIGATE、CLARIFY。单次交互仅一个主要动作，次要意图作诊断。

K4 目标协议：target.type 为 MODULE、KNOWLEDGE_POINT、TURN、ASSESSMENT_REVISION，selector 为 CURRENT、NEXT、PREVIOUS、CANDIDATE、UNRESOLVED；candidateRef 仅为本次 Intent 的服务端候选短引用，mention 为供解释或澄清的自然语言，均不能直接作为实体身份。候选 JSON 版本采用现有严格数字 schemaVersion=1（K4 示例字符串仅为逻辑示例），例如 target={"type":"KNOWLEDGE_POINT","selector":"CANDIDATE","candidateRef":"P1","mention":"MVCC"}。候选由 Java 在合法归属、当前计划、位置、明确提及及最近相关历史内确定性选取，按完整请求预算裁剪；无全历史注入、无语义召回或额外目标识别调用。保留当次候选绑定（含实际身份、适用计划版本、Turn/Revision）与请求/执行关联，模型候选结果与发送集合关联，T2/业务动作提交重新验证 owner、Task、版本、当前位置、目标、来源及动作资格；目标不唯一、缺失或 UNRESOLVED 则澄清，伪造/跨任务/过期引用拒绝，不产生目标写入。显式动作由可信请求直接校验。

| Intent | 目标约束 |
| --- | --- |
| ANSWER / HINT | ANSWER 为当前合法待答题；HINT 默认当前题 |
| EXPLAIN / QUESTION | 当前题或合法明确讲解目标；QUESTION 为当前训练上下文 |
| CONTINUE | Java 裁决下一合法动作 |
| REANSWER | 当前题或明确合法历史题 |
| SKIP | 当前知识点或既有规则允许的明确目标 |
| NAVIGATE | 合法模块或知识点 |
| CHALLENGE | 明确的 Turn 及对应 Revision，冻结实际身份，后续修订不能静默改指向 |
| CLARIFY | 无目标业务写入 |

B.1 闭合目标协议、候选及验证，B.3 闭合具体业务动作。不得因目标识别成功绕开导航、跳过、恢复及其他守卫。

混合意图优先级：显式操作优先；自由文本明确非回答请求优先于附带内容，实质回答并询问是否正确仍属 ANSWER；单独“不知道”受理正式答案并评价 UNKNOWN；“我不会，直接讲解吧”路由 EXPLAIN；不可靠则 CLARIFY，不增加考察次数。V1 独立 Intent 与 Assessing，不做关键词路由。T2 对 ANSWER 重验当前题、计划/位置、版本、额度、执行资格，从原始请求取原文，原子保存答案、answer_snapshot 版本化资格、ANSWERED/PENDING、已受理的计数事实、state_version/outcome_version 各一次递增及下一评估 Step。显式 ANSWER 在受理事务完成同样的业务提交，跳过 Intent。T1 失败或识别失败无正式答卷，T2 后失败保留原答和计量；不修改已有指纹和历史输入。沿 M1 F01 保护未交付首题及所有仍 PENDING 的待评估答卷，普通 FREE_TEXT 不抢占恢复资格。K6 的 ABANDONED 例外仅在正式 Delta 约束和 §12.5 全部条件满足时适用。

### 12.4 D4 · 动态决策、训练难度与重点点

Assessing 同时输出决策建议，Java 产生 allowedActions 并记录 suggested/applied action、focus、难度及原因；无独立 Decision 或 Mastery 模型。逻辑动作 FOLLOW_UP、NEW_QUESTION、EXPLAIN、CLARIFY、NEXT_POINT、NEXT_MODULE、WAIT_USER、COMPLETE 与难度调整 INCREASE/KEEP/DECREASE 分开。业务非法建议确定性回退，无额外 LLM；没有安全替代时 WAIT_USER。严格结构非法才适用结构修复。

| 评价/资格 | 可考虑的业务动作 | 难度 |
| --- | --- | --- |
| CORRECT（独立） | 新题验证、合法推进、深入追问 | KEEP 或单级 INCREASE |
| PARTIALLY_CORRECT | 针对遗漏 FOLLOW_UP、NEW_QUESTION、EXPLAIN | 优先 KEEP |
| INCORRECT | 优先 EXPLAIN，可继续训练 | KEEP 或单级 DECREASE |
| UNKNOWN | 优先 EXPLAIN，可降低难度 | 优先 DECREASE 或讲解 |
| INSUFFICIENT（用户信息不足） | CLARIFY、NEW_QUESTION、WAIT_USER | KEEP |
| ASSISTED 正确 | 保持难度，结合真实历史进行验证 | 不自动 INCREASE |
| ANSWER_EXPOSED 复述 | 优先实质不同 NEW_QUESTION 验证 | 不自动 INCREASE |

每次最多调整一级 D1～D4，守住上下界；当前训练难度独立于原学习目标、计划推荐难度及历史题。连续追问链最多三次（初始题不算），以 parent_turn_id 区分，独立新题开启新链；新题与追问须实际生成并保存后展示。达硬限禁止自动新增考察，可讲解、等待、按既有追加或合法结束，硬限不自动证明掌握。

K3 重点属性由 Planning/Replanning 根据用户目标、主题核心原理、知识依赖及训练范围提出，Java 校验严格布尔并持久化。B.3 经授权在 training_knowledge_point 新增布尔列（候选 is_key_point BOOLEAN NOT NULL DEFAULT FALSE，实际 Migration 依项目序列），保持八表、模块 priority 及身份规则。新计划候选协议使用新版本（建议 schemaVersion=2），新增点属性 isKeyPoint 必填，缺失/非法结构拒绝；合法 v1 旧协议缺失属性视为普通，新模型按 v2 契约不能缺属性退回 v1。旧计划字段默认 FALSE，既有确认快照不被原地重写；新版草稿编辑/重新规划/确认投影保留属性，仅能随新生效版本调整，不纳入稳定 point_key 身份比较，不重置考察次数、硬上限、有效评估、Mastery 或历史。无独立分类模型或重点比例约束。

| 点类别 | 最低正式考察 | 目标次数 | 最低独立正向证据 | 默认硬上限 |
| --- | ---: | --- | ---: | ---: |
| 普通 | 1 | 1～3 | 1 | 8 |
| 重点 | 2 | 2～5 | 2（实质不同题目） | 8 |

K5 正式考察、Mastery、处理完成状态各自权威。独立正向证据计量只从当前有效评估修订（valid 且有效指针匹配）、INDEPENDENT、CORRECT、当前稳定 point_key、未纠正或替代的事实获取；同题重答不能重复计入实质不同验证，沿 retry_of_turn_id、实际题目及 D7 新题约束做确定性检查，Gold 验证语义局限。独立 PARTIALLY_CORRECT、INCORRECT、UNKNOWN 仍可能有效，均非独立正向证据；辅助、复述和 LEGACY_UNKNOWN 均不满足。用户主动推进、跳过及导航不自动代表掌握，具备自动推进资格也可以选择继续合法训练。

自动推进必须同时满足表中最低正式考察和独立正向证据数、Task 权威 targetMasteryLevel（默认 GOOD，按 §7.2 等级语义）、当前无未解除的阻塞性掌握事实、合法计划及目标位置、无 PENDING 评估、状态/来源及其他守卫。后续有效负向评估必须进入当前 Mastery 裁决，历史正确次数不可掩盖当前阻塞性错误认知。A.4 K5.19～K5.33 冻结以下最小守卫，沿用 §7.2/7.3 已确认等级及后续 TR-05 完整薄弱点职责。

#### K5 · 最小阻塞性掌握守卫（A.4 最终规则）

| 评价情况 | 阻塞产生 |
| --- | --- |
| 有效 CORRECT | 不产生 |
| 有效 PARTIALLY_CORRECT，仅非核心遗漏 | 不产生 |
| 有效 PARTIALLY_CORRECT，核心遗漏或实质性错误认知 | 产生 |
| 有效 INCORRECT / UNKNOWN | 必须产生 |
| INSUFFICIENT、ANSWER_EXPOSED 或 LEGACY_UNKNOWN 下无效评价、其他无效评价、技术失败 | 不产生，亦不得解除 |

模型依据当前问题考察目标、知识点学习目标、合法参考要点及 Evidence、用户实际答案提出阻塞候选。Java 校验结构、身份、候选与实际评价内容/范围、有效性和资格，裁决是否采纳。不得扩大考察范围。有效 INCORRECT/UNKNOWN 必须生成至少一项合法阻塞；必需字段缺失、结构非法按既有有限修复（最多一次且受原预算）处理，仍不满足时拒绝该评价候选并保留原待评估义务，禁止提交可被误认作无阻塞的有效负向修订。合法 PARTIALLY_CORRECT 由模型在评价内区分核心遗漏及实质性误区，再由 Java 按上述实际目标和事实校验候选，无法可靠裁决则不得无依据自动推进。没有独立审核模型，也不增加模型调用轮次或文本相似度匹配。

最小兼容持久化协议（字段名为工程映射，模型不能分配可信业务 ID）：

| 记录 | 扩展内容及约束 |
| --- | --- |
| Assessing v1 候选 | 根字段 blockingFindings 数组（修订内短 findingRef、type、content、focus），resolvedBlockingRefs 数组（本次问题已冻结验证目标的短引用）。各项严格类型、非空/唯一及既有文本和 Token 边界；无适用项时为空数组。候选可参考 MISCONCEPTION、核心遗漏及实际 UNKNOWN 等业务语义，身份由 Java 决定。 |
| Turn.assessment.revisions 的单个修订 | Java 加入版本化 blockingFindings 产生事实及 resolvedBlockingFindings 合法验证事实，绑定 task/稳定 point_key、sourceTurnId、sourceRevisionId、findingRef、实际验证目标与真实来源。局部 ref 只能和所属 Turn/Revision 共同定位，验证事实关联本次验证 Turn/Revision。保存可验证的评价依据，与当前 revision、适用 Mastery、续步、交互顺序和 outcome_version 同事务追加。历史有效性修订保护继续适用，禁止回改旧产生或验证事实。 |
| Questioning 候选 | M1 v1 六字段结构及旧 Prompt 保留。针对性动态 Questioning 采用兼容新版本（建议 schemaVersion=2），在既有字段基础上提出本题实际覆盖的 verificationTargetRefs（仅本次合法候选短 ID）；Java 校验集合、对应稳定点、当前仍未解除事实、目标/题目实际关系及来源，形成可信目标映射。普通新题无目标时可为空，不通过猜测补绑定。 |
| Turn.question 版本化 JSONB | 生成真实新题时冻结 verificationTargets（可信稳定点、原 Turn/Revision/findingRef 及必要来源），与实际问题、证据和位置一并提交；旧 v1 题缺该字段按无冻结目标读，新版本严格读写，不能回填历史已交付题。answer_snapshot 继续冻结原答资格，不存可被后续更新的验证目标；评估从原题冻结目标及真实资格读取。 |

新题候选仅消费 Java 当次提供且仍合法未解除的阻塞事实，短 ref 解析到具体真实身份，不采用模型生成数据库 ID，不自动匹配历史文本。Questioning 结果必须确实覆盖考察目标并通过合法独立新题的业务关系及已有确定性重复检查；目标关系不清时不冻结该绑定。Assessing 对已冻结目标结合实际内容提出 resolvedBlockingRefs，Java 校验引用、当前稳定 point_key、原有效修订、实际覆盖及资格；引用不存在、越权、跨知识点/版本不适用或无冻结绑定时拒绝非法解除，不能清除其他历史错误。题目语义相关性及评价是否支持目标得到验证由现有 Prompt、实际业务事实及 Gold 联合验证，禁止将模型自报引用本身认作解除依据。关系不明确保留阻塞。

解除必须同时满足同一稳定 point_key、发生在原阻塞之后、实质不同新题（非同题重答或复述）、INDEPENDENT、CORRECT、有效评估修订、实际覆盖原阻塞及 Java 校验真实身份/验证关系合法。讲解、辅助正确、暴露答案复述、同题重复、无关正确、无效评价及技术失败均不能解除。新题与评估提交分别重验版本、真实冻结目标及原修订仍有效，撤权独立于有效性，禁止读/注入/诊断泄露旧受限内容。

ACTIVE/RESOLVED 为从当前有效修订的不可变产生及验证事实按稳定交互顺序计算的逻辑结果，不独立持久化状态机或业务表。已有合法旧修订不批量补造阻塞或验证；按实际已知、合法评价事实判断，不能凭缺失值推断已有阻塞得到解除。后续再暴露错误时追加新阻塞事实，旧已解除历史原样保留。TR-05 后续纠正使修订有效性变化时按真实剩余有效产生/验证关系重算并承担完整薄弱点聚合、去重及生命周期。TR-04 只实现最小自动推进限制，用户主动导航/跳过、合法讲解、继续考察或退出仍按原守卫，均不清除阻塞。

| 条件 | 行为 |
| --- | --- |
| 存在阻塞且有考察额度 | 合法针对性追问、新题、讲解 |
| 存在阻塞且达到硬上限 | WAIT_USER 或合法非考察操作 |
| 验证关系不明确 | 保留阻塞 |
| 阻塞解除但 Mastery 未达标 | 禁止自动推进 |
| 阻塞解除且全部推进条件满足 | 允许自动推进，仍可合法继续 |
| 用户主动导航/跳过 | 按既有规则，不清除阻塞 |

B.2 实现评估候选、不可变产生及验证事实的协议和 Checkpoint、有效性及版本原子保护，预先识别真实题目验证目标，测试装配可使用合格的已冻结目标题夹具。B.3 提供正式 Questioning 目标候选/冻结及完整自动推进守卫。B.2 在 B.3 完成前不得临时绕过阻塞或正式开放评估链路；B.4 实际 LOCAL 受限来源保护，B.5 全链启用门禁仍适用。K5-T11～T20 验证见 §12.11，不新增 Evaluation 样本。

最后一个点满足推进条件后检查整个 Task 完成资格，TR-04 保存版本化完成候选（Execution.result 内绑定计划版本、成果版本、处理状态、必要待处理事实及候选身份），当前 Execution 合法终止，不开报告运行、不新增 Task 生命周期枚举、不据候选置 COMPLETED。TR-07 消费前重验计划/成果版本、待处理事实、状态及完成资格；继承 §3.1、§4.3、§4.4 的 FINISHING→COMPLETED 和报告原子交付，合法提前结束规则不变。

### 12.5 D5 · 续步、恢复及失败边界

已完成 Assessing 后将已裁决的续步随评估原子保存，Execution.result 中版本化表达 sourceTurnId、sourceRevisionId、action、targetPointKey、focus、difficulty、status、必要执行链身份、当前位置/状态与成果版本、实际来源依赖。PENDING、DELIVERED、SUPERSEDED、ABANDONED 为业务事实。失败或取消不自动改变 PENDING，交付成功与实际业务结果原子置 DELIVERED；合法替代或放弃与新操作受理同事务置终态。后继必须唯一，已交付、替代、放弃不可复活。依据源 Execution/评估修订这一稳定目标核验，不能按最近失败记录猜测。拟复用既有 result.continuation 与 continuationSchemaVersion 兼容扩展，保留 M1 continuation、assessedTurnId、assessmentRevisionId、deliveredTurnId 的历史含义；新的业务状态字段在版本化嵌套对象中表达，避免覆盖 M1 旧事实。

原链资格仍有效时沿 TrainingRetry，继承原固定 deadline_at、账本（预占/已结算/未知、重试修复及检索策略）、恢复次数和唯一后继。原链固定期限或必要逻辑预算确实耗尽时，才允许用户显式 RESUME_ASSESSMENT / RESUME_CONTINUATION；新逻辑链拥有独立单链预算及新的合法 Execution 期限，原 Task 累计预算、已发生计数、旧执行及原答不可重置。K2 最终明确 MVP 无独立 Task 截止时间，Task 管累计资源、生命周期、状态及考察额度，逻辑 Execution 链管固定期限、共享调用预算及有限重试，单次模型调用管请求超时、节点预算及剩余资源。允许合法跨天训练与恢复，不增期限字段、过期调度器或延期机制。Task 单独资源不足沿既有追加规则，禁止新增模型消耗，仍允许无需模型的合法退出/处置，不能以换链绕过预算。原链 Retry、新逻辑恢复及 K6 放弃评估互斥，Task 锁内检查最新业务事实、评估处置、当前绑定、源终态、请求幂等、已存在后继或已交付结果；旧代次、业务位置变化及不合法来源拒绝。新链通过 sourceExecutionId 等版本化结果关联原目标，retry_of_execution_id 保留原链语义；原链续步跨多个暂停恢复时根据真实最新事实验证，禁止简单按旧状态版本猜测。

| 组合 | 恢复及业务操作 |
| --- | --- |
| TRAINING + WAITING_ANSWER | 允许合法原题回答、辅助、导航；尚未交付首题沿原续步 |
| TRAINING + ANSWERED/PENDING | 恢复原始正式答卷的 Assessing；禁止普通新训练绕过，符合 K6 阻断条件可显式处置（遵守正式 Delta 约束） |
| TRAINING + ANSWERED/ABANDONED | 保留原答及正式考察历史，不再形成待评估阻塞；后续普通训练仍须重验全部原守卫，旧评估不可恢复（须有可信 SUCCESS 处置回执） |
| TRAINING + ASSESSED + PENDING continuation | 仅恢复具体已裁决动作，或合法放弃/替代；不重复评估或 Mastery |
| ASSESSED + DELIVERED/SUPERSEDED/ABANDONED | 旧续步不可恢复 |
| PAUSED + 活跃取消处理中 | 等待取消终态后再恢复，原题/答卷/已提交成果保留 |
| COMPLETED | 仅允许合法质疑受理和后续 TR-05 纠正等既有合法操作 |

应用重启沿补扫、固定期限 + run_version、最多一次自动恢复；不自动建立新逻辑链、不增加调度器。后续生成失败保持评估、原有成果及未交付续步，应用退出、取消竞态、重复交付、来源失权均复核。正常等待用户不占 Worker 或活跃资格。跨链并发使用 Task 锁、active Task/owner 唯一索引、原业务事实 CAS 和幂等回执；现有 hasRetry 只检查 retry_of_execution_id，需要兼容跨逻辑目标判定。原可继续链不得因新请求内容或重启人为制造耗尽。

#### K6 · 评估处置事实及显式放弃（A.4 最终规则及正式 Delta 已修订）

阻断分类：瞬时技术异常优先原链 Retry 或显式恢复；系统证据不足有限补查后保留待评估义务；来源不可访问停止受限执行；Task 资源耗尽停止模型调用但允许合法确定性退出/处置。系统不自动判定阻断永久性、不主动新增后台来源恢复探测。合法出口包括评估恢复、符合既有来源规则的显式降级、暂时停止等待（沿现有 PAUSED 等行为）、显式放弃评估、原规则下的结束或取消；Task CANCELLED 仍仅限首次确认前，开始后合法提前结束，结束须按原报告原子契约交付。K6 不改变 Task、Turn 主状态及已有 PAUSED。

| Turn 状态 | 评估处置 |
| --- | --- |
| WAITING_ANSWER | 不适用 |
| ANSWERED | PENDING（仍有评估义务） |
| ANSWERED | ABANDONED（合法放弃、不再阻塞普通训练） |
| ASSESSED | 不适用，保留已提交评价 |

其他既有 SKIPPED/CLOSED 为未答处置，不适用评估处置。评估处置与已评估后的 continuation.status 分别管理。采用八表内 Execution.result 版本化业务回执承载 ABANDONED；拟固定字段 assessmentDisposition、reasonCode、userConfirmed、schemaVersion、taskId/turnId、原 answerExecutionId、阻断来源执行/判定事实及提交版本等。PENDING 从真实 ANSWERED 且没有合法 ABANDONED 回执推导（新受理可同步表达 PENDING，不能重复建立权威处置）；只有同 Task/Turn/原正式答卷、ABANDON_ASSESSMENT、SUCCESS、协议合法的唯一回执能解除义务。历史 ANSWERED 缺字段、异常或不可信回执默认 PENDING，评估及普通操作均保守拒绝非法处置。无需新表、无需改 answer_snapshot、assessment JSONB 不制造空修订。使用已提交的来源/预算/失败事实，必要时在处置受理事务复核当前阻断，不要求证明永久性。

ABANDON_ASSESSMENT 为新增确定性 Java Action，同步 SUCCESS / FINISHED，不投 Worker、不调用模型。Task 权限、TRAINING/合法暂停下的处置资格、Turn=ANSWERED/PENDING、未提交任何评价、真实合法阻断、用户明确确认、无仍可合法提交成果的活跃执行、请求幂等及版本须全部成立。普通瞬时失败仍可正常恢复时优先提供恢复，不默认放弃。运行中须先沿取消/终态机制结束执行。Task 不可访问知识库时，沿 owner 与 Task 锁及来源安全守卫允许不消费受限正文的合法处置、记录仅非敏感阻断事实，不为此放宽生成资格。

持有合法 Task 锁，依约定顺序检查并锁定相关 Execution 后锁 Turn，校验原答身份与阻断，统一判断处置 PENDING；保存唯一终态回执及状态、state_version/outcome_version 各一次递增、解除待评估义务原子提交。现有 SQL hasUnprocessedAnswer、TaskMapper.activateRevision 的直接 ANSWERED 谓词、QuestionCheckpoint 直接状态判断、评估提交 saveAssessment、PendingQueue.currentAnswer、Retry/Recovery 与当前绑定须共享可信处置判断及写入 CAS；现有 advanceOutcome 只允许 TRAINING，合法暂停下处置须专用受状态和版本约束的更新，不能无条件放宽原评估更新。任一失败回滚保留义务；同键重复返回原回执，无额外版本或计量；异键竞争不重复提交。恢复/放弃/评价提交互斥；ABANDONED 直接拒旧代次、迟到评价及进一步恢复，即使来源恢复也不自动重新激活。若 Task 或来源不满足后续训练规则仍不能出新题，放弃不自动跳点、不改变位置、不退还正式考察、不更新 Mastery、有效评估次数、独立正向计数，也不生成评价修订。用户继续、导航、跳过、新题或合法退出均重验既有守卫。M1 TrainingReportCheckpoint.admit:79–94 的合法提前结束可保留未评价的 ANSWERED，仅关闭 WAITING_ANSWER；K6 不强制提前结束前把 PENDING 改 ABANDONED，后续报告统计必须如实区分。TR-07 报告区分有效评估、无效内容评价、待评估和合法放弃四类；TR-04 只交付处置能力，TR-08 产品入口。正式需求已按 A.4 授权修订，见 §12.10。尚未提交内容评价才可放弃；已提交有效或无效内容评价而反馈、追问或其他续步未交付时，适用已评估后的续步恢复/处置规则，拒绝 ABANDON_ASSESSMENT。所有生产实施仍需独立授权。

### 12.6 D7 · 辅助事实、重答、导航及质疑

按实际交付的内容确定 NONE/PARTIAL/FULL，模型可建议，Java 执行最低及保守裁决：重复题目或澄清题意 NONE；提示、当前题相关原理讲解至少 PARTIAL；展示参考答案或完整解题过程 FULL；模型建议更高时取高；无法可靠区分部分辅助与答案展示时 FULL。仅成功提交且用户可获取的成果形成辅助事实，无需证明实际阅读。辅助事件沿用 Execution.result.events 及 Task 统一交互序号，单向累积；受理回答时 T2/显式受理事务冻结答题资格与原文及关联事件序号。NONE→INDEPENDENT，PARTIAL→ASSISTED，FULL→ANSWER_EXPOSED。后续反馈或讲解不得反改旧快照。对评估反馈已经揭示答案的同题重答也继承辅助事实，包括参考说明与其他交互实际揭示内容。

同题重答使用新 Turn 的 retry_of_turn_id，追问使用 parent_turn_id，同 Task/稳定点外键约束继续有效；独立新题无同题重答关系，改变场景、推理条件或应用方式。V1 用 Prompt、确定性规范化文本重复检查和 Gold 验证；可复用已有文本规范化能力，跨题重复检查仍待实现。不增加语义重复检测或独立审核模型，承认不能完全识别语义等价伪新题。

导航、跳过、完成语义独立。所有操作校验 Task、当前生效计划、目标点、合法来源、状态版本、活跃执行及 PENDING 评估；K6 合法 ABANDONED 不构成该阻塞，仅接受符合正式 Delta 及 §12.5 的合法回执。导航离开保留合法 WAITING_ANSWER 和辅助事件，返回时优先显式承接原题，不改历史 plan_version、point_key 和题干。扩展当前题绑定与位置变更回执，延续 §10.1：原/新位置、稳定点及旧绑定失效事实同事务，跨版本物理指针不可指向旧快照，允许合法新回执承接历史题；不存在合法恢复题时仅提交合法待生成位置及续步，新题交付失败不能产生虚假 current_turn_id。跳过依原合法规则处理，保留已受理原答，不制造错误回答或掌握；有效跳过状态变化按 K7 递增成果版本。完成须正式资格判断（K5）。

历史质疑受理保存目标 Turn、目标 Revision、原始质疑及 PENDING_REVIEW，使用终态成功的受理回执表达仍待处理业务事实，释放活跃名额；重复请求复用回执，身份/状态/目标修订守卫。TRAINING 与 COMPLETED 按 §3.4 和 REL-15 资格合法受理，不开启普通训练、不修改原答、修订、Mastery、弱点及正式考察计数。TR-05 承接重新评价、替代和重建。TR-08 承接公开投影及交互。

K8 历史答题资格解析：新受理 answer_snapshot 应采用与合法 M1 旧请求/辅助事件协议可区分的新版本，保留可验证原请求身份与实际冻结资格、交互序号及辅助依据。正常资格保持 INDEPENDENT、ASSISTED、ANSWER_EXPOSED。解析状态 SNAPSHOT（合法冻结快照）、LEGACY_RECONSTRUCTED（旧格式依据当时实际支持业务、真实辅助事件及答题前交互序号可靠还原）、LEGACY_UNKNOWN（无法可靠还原）分别表达。不能只凭未找到辅助事件推断独立回答。新版本缺字段、非法资格或快照与真实历史冲突严格拒绝并报告一致性异常，不能落入旧版兼容。旧格式合法但缺资格时才走还原；不可还原不伪造正常资格。B.1 完成解析，B.2 在新评估修订记实际解析状态及可确定的正常资格；未知允许内容评价、不增加有效计数或独立正向证据、不提升 Mastery，仍可新题补独立验证。历史已提交修订、Mastery、原始 answer_snapshot 及计量不批量重算、补写或覆盖；历史资格不改变 K6 处置权限。

### 12.7 D6 · LOCAL 最小完整闭环及上下文

声明 Task sourceMode 与实际来源独立，沿用 §4.5、§10.2 的 requiresLocalAccess 和历史 sourceDependencies/派生来源协议。复用 TrainingLocalContext、TrainingModelGateway、TrainingCheckpoint、RetrievalService 与发布快照；不调整现有 RAG 算法/参数。Intent 不主动检索，其余节点按需，Assessing 优先当前题合法 Evidence、必要时有限补查；Explaining 优先题目和评价，Questioning 按当前点、范围及 Focus 按需检索。Matched 为检索候选，Injected 为实际发送片段，Cited 为输出真实引用；引用仅限当前调用实际注入 ID，Java 根据全部实际受限输入和派生内容保存真实来源（短 ID 不跨调用当全局身份），保留实际来源快照及当前历史合法依赖，不持久化所有非必要候选正文。沿既有每次最多 8 片、每片最多 1200 Unicode 码点及完整请求预算。历史题目、参考、反馈、讲解、提示、Focus、Trace、实际输入输出快照等的来源依赖随实际消费传播，缺失非法保守拒绝；普通 patch 不绕过专用依赖保护（现有 commitStep 排除 sourceDependencies、requiresLocalAccess、localDependencyRevision）。

区分回答不足、系统证据不足、检索故障、来源不可访问及资源耗尽。系统无法可靠评价时保持 ANSWERED/PENDING，不造评价或负向掌握。Explaining、Questioning 失败保留已提交评估及续步。LOCAL 禁止隐式 GENERAL，显式降级按 Delta 的稳定点和适用语义范围保存授权、撤销、实际来源；Task 声明 LOCAL 保持，用户同意降级不替代来源授权。原题、参考答案、必要上下文依赖不可访问来源时禁止直接用于 GENERAL 评估，不能生成新问题再评价旧原答。无法构建可靠合法原题评估输入时保留答卷，提供 §12.5 合法恢复、K6 经正式需求授权的显式放弃或原规则退出能力；仍消费受限内容时 requiresLocalAccess 不能解除。当前 allowGeneral 尚无完整授权链，B.4 扩展点级授权回执、阻断事实及实际来源/依赖守卫。历史发布版本及当前版本适用性与授权撤销分别验证，重注入检查当前适用性，历史回查按历史已发布合法版本保护。撤权保留原答、合法统计、辅助事实和等级；受限解释或不可分离派生内容整体隐藏，禁止通过删引用或字符串替换解除保护。调用前及成果提交前短事务复核来源；继承 §10.2 已批准资格检查到 HTTP 发送间竞争窗口，调用期间失权拒绝成果。读取及再注入均重验权限。来源授权独立于成果版本，单纯撤权不递增 outcome_version。

最小上下文优先级：P0 固定系统规则/结构协议、当前题及原答、答题资格、当前知识点、目标、业务约束；P1 权威 Mastery、直接相关历史事实及必要合法 Evidence；P2 最近相关有效评估摘要、其他必要辅助事实。按节点需要选择，不强制全部注入；核心 P0 或必需证据不能满足完整请求预算时明确拒绝，禁止静默截断。TR-04 采用确定性相关事实/稳定点及顺序选择，TR-06 承接统一 ContextBuilder、压缩、记忆和语义历史召回及完整 Evidence 回查。

### 12.8 D8 · 模型配置及资源边界

沿 §4.5 既有完整请求上限、实际使用量和未知占额规则。K1 最终确认输入 Token 估算加输出预留共同占用完整请求上限，D8 旧输入表头已修正。理论输入上限包括协议、System、UserMessage 等全部输入开销，实际受 Gateway 估算、协议开销、逻辑链及 Task 剩余预算限制。

| 节点（TrainingBudget.Node） | 完整请求上限 | 输出预留 | 理论输入上限 | Temperature |
| --- | ---: | ---: | ---: | ---: |
| INTENT_RECOGNITION | 4000 | 512 | 3488 | 0.1 |
| ASSESSING | 12000 | 2048 | 9952 | 0.1 |
| EXPLAINING | 12000 | 3072 | 8928 | 0.2 |
| QUESTIONING | 8000 | 1536 | 6464 | 0.4 |

Planning/Replanning 参数沿 M1 实际实现，不额外改变。逻辑链硬上限 Chat 4、Token 64000、检索 3、Embedding 12、Rerank 6；Task 累计 Chat 300、Token 3000000、检索 300、Embedding 1000、Rerank 1000，沿用追加规则。瞬时异常重试、合法结构修复及补查各最多一次，适用范围和跨代次继承按 §4.4～4.5。正常显式答 1～2 Chat、自由答 2～3、显式讲解 1、自由讲解 2；续步恢复不重新调用 Assessing。Intent、Assessing、Explaining 各自版本化 System Prompt 和 JSON UserMessage，合法结构修复 Prompt 受原预算，禁用工具、隐式多请求及任意外发。Gateway 现仅按 QUESTIONING 区分 0.4 与默认 0.2；新增节点应明确配置并保持已交付节点实际行为，验证真实 HTTP 参数及请求次数。

### 12.9 Action / Step / Decision 与当前生产支持矩阵

M1 实际 Action 是持久字符串，TrainingAdmission.Action 只有 GENERATE_PLAN、ANSWER、FREE_TEXT；其他服务自行持久化受限字符串，Execution.action、current_step 为 text。下表区分已经存在的字符串和拟新增的工程映射。新名称为本轮内部工程契约建议，不宣称已存在；受 §12.10 业务边界和逐批授权约束。Decision 从不覆盖原 Action；Intent 是语义路由结果。

| 逻辑入口 / Decision | Action | Step | M1 实际支持及计划 |
| --- | --- | --- | --- |
| 初始规划 | GENERATE_PLAN | GENERATE_PLAN | 已有生产 Planning |
| 重新生成/调整 | REGENERATE_PLAN / REPLAN | GENERATING_PLAN_CANDIDATE | 已有生产 Planning/Replanning |
| 确认/换版/重启首题 | CONFIRM_PLAN / CONFIRM_PLAN_REVISION / RESTART_FIRST_QUESTION | GENERATING_FIRST_QUESTION | 已有生产 Questioning；无需新题的换版为同步 FINISHED |
| 直接草稿操作 | EDIT_PLAN_DRAFT / REJECT_PLAN_DRAFT | 同步 FINISHED | 已有成功回执，不领 Worker |
| 额度追加 | ADD_ALLOWANCE | 同步 FINISHED | 已有成功回执，资源或稳定点考察追加，非续步来源 |
| 显式正式回答 | ANSWER | ANSWER | 已有受理及队列守卫，生产 Assessing 尚未接入，保留旧值 |
| 自由输入 | FREE_TEXT | FREE_TEXT → ASSESSING_FORMAL_ANSWER（识别 ANSWER 后） | 已有原文受理与 T2 基础，Intent/Assessing 尚未接入 |
| 已评估 FOLLOW_UP | ANSWER / FREE_TEXT | GENERATING_FOLLOW_UP | 已有 Checkpoint、领取资格和测试提交基础，无生产生成 Node |
| HINT / EXPLAIN / QUESTION | 拟新增同名明确动作，FREE_TEXT 保持原 Action | 拟 EXPLAINING（按实际交互类型） | B.3 讲解/提示/疑问，按 §12.3 K4 绑定可信目标与实际辅助事实 |
| CLARIFY / WAIT_USER | 原 Action | 同步业务 Checkpoint / FINISHED | 拟保存澄清或等待事实，释放 Worker |
| NEW_QUESTION / NEXT_POINT / NEXT_MODULE | 原 Action（显式 CONTINUE/NAVIGATE 等仅新增受限命令） | 拟 GENERATING_QUESTION（需生成）或同步 FINISHED | B.3 合法位置及待生成事实；恢复原题零模型 |
| REANSWER / SKIP / NAVIGATE / CHALLENGE / CONTINUE | 拟新增同名显式命令，FREE_TEXT 保持原 Action | 适用的受理、评估/生成 Step 或同步 FINISHED | B.1/B.3，重答新 Turn、跳过/导航/质疑确定性事务，按 K4/K5 目标与资格 |
| RESUME_ASSESSMENT | 拟同名新逻辑 Action | 拟 ASSESSING_FORMAL_ANSWER | B.5 无重新受理，原 Answer 关联资格兼容扩展 |
| RESUME_CONTINUATION | 拟同名新逻辑 Action | 恢复此前合法具体 Step | B.5 复用实际续步身份，不重新评估 |
| ABANDON_ASSESSMENT | 拟新增 ABANDON_ASSESSMENT | 同步 FINISHED / SUCCESS | B.5，正式 Delta 修订已完成；只处理尚未提交内容评价的合法 PENDING 答卷及阻断、确认、互斥和版本事务，无模型 |
| COMPLETE | 原 Action | 完成资格检查、候选回执 FINISHED | B.3 保存依据 K5 的完成候选、不领报告；TR-07 重验后 FINISH_TRAINING / REPORTING |
| 首次报告重启 | 请求 RESTART_FIRST_REPORT；持久 FINISH_TRAINING | REPORTING | M1 基础受理/Checkpoint（TrainingReportCheckpoint.java:77–125），TR-07 完整报告 Node |
| 报告更新 | REGENERATE_REPORT / SUPPLEMENT_REPORT / UPDATE_REPORT | REPORTING | 现有 Action 枚举及 Checkpoint 分支基础，TR-07 三路径依原报告 D3 |

现行逻辑样例 EVALUATE_ANSWER/ASSESSING 不作为新持久值；现存 ANSWER/ANSWER、FREE_TEXT/FREE_TEXT、FREE_TEXT/ASSESSING_FORMAL_ANSWER、GENERATING_FOLLOW_UP 原样兼容。明确新增组合须共用受理、Node.supports、领取/换代/恢复、重试、Checkpoint 的资格判定；不能只依 Action 的 default 分支。运行时从原 Execution、版本化意图/续步、当前实际绑定判断，不由客户端指定任意 Step。确定性操作可以直接用成功回执，无模型 Worker。

生产门禁：处理器、严格输入输出、Gateway/预算、原子 Checkpoint、取消/迟到保护、Resume、来源守卫及相应工程测试必须同时具备。B.1～B.4 可以在测试装配验证新增节点和候选协议，但生产受理和领取不得放开任何后继或 LOCAL 守卫未齐备的组合；B.5 联验全部合法后继闭合、普通/恢复入口矩阵及无处理器维护收敛后才具备启用资格，按授权交付。M1 既有装配和可观察契约继续保护。已存在未支持旧 Step 的记录按已批准维护方式到期收敛，不批量修改旧 Execution 或进行无限重试。

### 12.10 工程契约核对与实施前剩余门禁

以下依据当前源码与 V21/V22 实际契约。路径简写 S = src/main/java/com/lnjecit/knowledge/assistant/training/service，R = 同根 repository，E = 同根 entity，XML = src/main/resources/mapper/training，V21 = src/main/resources/db/migration/V21__create_training_tables.sql。所有拟扩展均为后续授权事项。

| 核查项 | 实际证据及现状 | 最小兼容扩展 / 结论 |
| --- | --- | --- |
| 1 Action/Step | S/TrainingAdmission.java:28–33,305–329；S/TrainingPendingQueue.java:128–174；V21:124–145。字符串与局部枚举并存 | §12.9 保留旧值、扩展显式支持组合，不迁移旧行 |
| 2 Worker | S/TrainingWorker.java:121–187；S/TrainingQuestioningNode.java:39–49；S/TrainingPlanningNode.java:45–55 | 可复用 Node、队列、代次及 Checkpoint，新增节点和实际后继闭合守卫 |
| 3 AssessmentCheckpoint | S/TrainingAssessmentCheckpoint.java:29–71；S/TrainingCheckpoint.java:52–124 | 当前固定 FOLLOW_UP、强制有效修订与 +1。扩展适用 Mastery 分支、无效分支及实际续步，K7 |
| 4 无效评估修订 | XML/TrainingTurnMapper.xml:116–175；V21:101；R/TrainingTurnRepository.java:85–89 | SQL 明确允许 zero valid/effectiveRevisionId 空，仍追加修订且 ASSESSED。应用 Checkpoint 尚不支持，须真实 PG 验证，无需新增表或修改既有迁移 |
| 5 Mastery | E/TrainingMastery.java:9–25；V21:168–186；XML/TrainingMasteryMapper.xml:67–78；§7.2–7.3 | 已有枚举值 DB CHECK（Java String）、有效依据、计数、修订 UUID；K5.19～K5.33 已闭合产生、验证与解除规则，§12.4 以不可变修订和新题冻结目标表达；普通更新及版本待 B.2/B.3 实施 |
| 6 重点点 | S/TrainingPlanCandidate.java:16–19,44–47,81；E/TrainingKnowledgePoint.java；V21:51–82；§10.3:957 | 仅 module.priority，Point 无 priority。K3 最终确认为兼容布尔列、旧计划默认 FALSE，新协议严格校验，B.3 新 Migration 及回归 |
| 7 Turn 关系 | E/TrainingTurn.java:15–19；V21:92–93,110–121 | 可直接复用 parent_turn_id 与 retry_of_turn_id，同 Task/point_key，独立新题；新增关系前置及链长校验 |
| 8 当前题绑定 | R/TrainingTurnRepository.java:36–58；XML/TrainingTurnMapper.xml:200–218；S/TrainingPositionChange.java:9–36 | 现只认 CONFIRM_PLAN_REVISION；兼容扩展成功导航回执与替代事实，严格复核历史题及新位置 |
| 9 辅助事实 | R/TrainingExecutionRepository.java:140–144；XML/TrainingExecutionMapper.xml:124–139；XML/TrainingTurnMapper.xml:106–114；S/TrainingFreeTextAnswer.java:41–70 | 可复用事件、序号、answer_snapshot，现行快照常为请求 JSON，K8 处理历史资格 |
| 10 历史质疑 | S/TrainingStateRules.java:81–86；V21:124–165；XML/TrainingExecutionMapper.xml:311–315 | 可复用同步 SUCCESS 受理和版本化质疑事实，待处理事实不成为活跃执行；当前 findLatest 仅排除 ADD_ALLOWANCE，须证明不相关质疑回执与最新实际续步的关系，避免抢占恢复资格，TR-05 纠正 |
| 11 续步状态 | S/TrainingContinuation.java:10–41；S/TrainingAssessmentCheckpoint.java:33–41；XML/TrainingExecutionMapper.xml:268–277 | 兼容扩展 result 内业务事实、受保护的终态状态转换，不直接复用任意 patch 改旧终态 |
| 12 跨链互斥 | S/TrainingRetry.java:94–168；XML/TrainingExecutionMapper.xml:281–298,311；V21:156–161,228；V22 | 现 hasRetry 仅查 retry_of_execution_id，continuesAnswer 也只递归原链；须新增 Task 锁内按持久源及最新业务事实查询/CAS，原链/新链互斥及幂等，并验证显式新链对原答的可信关联，不放宽旧原链守卫 |
| 13 预算期限 | E/TrainingTask.java:37–41；V21:25–28,144–145；S/TrainingBudget.java:54–55；S/TrainingCallBudget.java:67–93 | K1/K2 已闭合：Task 资源、链固定期限、单次调用；跨天新链待 B.5、总请求待节点测试。无 Task deadline |
| 14 LOCAL | S/TrainingLocalContext.java:259–334,372；S/TrainingLocalAccess.java:26,48–77；S/TrainingPendingQueue.java:94–112；S/TrainingQuestioningNode.java:57；S/TrainingAdmission.java:89 | 实际检索受保护，策略目前只固定规划和首题；新增步骤/实际降级/历史来源协议及读投影，K6 |
| 15 Gateway 参数 | S/TrainingBudget.java:21–38,57–72；S/TrainingModelGateway.java:58–87,120–129；S/TrainingCallBudget.java:75–93 | K1 完整请求口径闭合，既有节点预算枚举可复用，按节点新增 0.1 配置，禁用隐式重试 |
| 16 批次门禁 | S/TrainingPendingQueue.java:58–92；S/TrainingWorker.java:121–136；§4.1、tasks.md 4.1 | B.1～B.4 内部/测试装配，B.5 闭合后才可正式支持，4.1 仍未完成 |

**K1～K8 最终工程契约核对（A.3）：**

| 裁决 | 工程现状与最小兼容扩展 | 结论 |
| --- | --- | --- |
| K1（6） | TrainingBudget.Node.total、TrainingModelGateway.fits/call（58–87）及 Call 构造器（TrainingBudget.java:57–72）均判断输入+输出，保留原总上限。Gateway:121 仅 QUESTIONING=0.4、其他 0.2，后续按节点配置 Intent/Assessing=0.1。B.1～B.4 实际 HTTP 与边界验证。 | CLOSED |
| K2（9） | V21:25–28/144–145、TrainingTask.java:37–41、TrainingRetry.java:119–168，Task 无独立截止时间，Retry 继承 chain deadline，M1 首题/规划新链先例可复用；新评估恢复待 B.5。跨天保留生命周期与资源，合法确定性退出不须模型 permit。 | CLOSED |
| K3（12） | TrainingPlanCandidate.java:16–47、TrainingKnowledgePoint.java、V21:67–82 当前无点重点属性；B.3 新增既有点表布尔列、旧行默认 false、计划候选/草稿/快照读写协议版本化、编辑确认及身份延续保护。K3-T01～05。 | CLOSED |
| K4（14） | TrainingAdmission.Command / TrainingFreeTextAnswer.java:41–70、TrainingTurnRepository.java:36–58、TrainingTurnMapper.xml:200–218 已有请求、实际当前题及跨版关联；扩展服务端短引用集合、可信解析与提交复核，CHALLENGE 固定目标 Revision，旧 Action 不改名。B.1/B.3；K4-T01～07。 | CLOSED |
| K5（33） | §7.2–7.4，V21:20,91–101,114–118,170–186,220；TrainingMastery.java:9–25、TrainingInput.java:25、TrainingQuestionCandidate.java:13–38、TrainingQuestionCheckpoint.java:570–600,648–655、TrainingAssessmentCheckpoint.java:29–71、TrainingTurnMapper.xml:116–175。现有等级、目标、稳定点、Turn question/assessment JSONB、有效修订与原子提交基础均可复用。A.4 已明确产生、解除和验证目标绑定，B.2 新合法修订保存不可变产生/验证事实，B.3 新题冻结目标、双读协议及自动推进守卫，B.4 来源复核；K5-T01～20 实施验证待执行。 | CLOSED |
| K6（33） | V21:94/100–103/118–121、TrainingTurnMapper.xml:45–48,106–175、TrainingTaskMapper.xml:190–199,207–213、TrainingQuestionCheckpoint.java:338–355、TrainingPendingQueue.java:146–173、TrainingRetry.java:94–134。当前所有 ANSWERED 均阻塞，saveAssessment 可写 ANSWERED；须统一处置判断、竞争 CAS、取消终态、历史回执及实际绑定保护，沿 Task 锁与既有幂等/代次控制。A.4 已授权且完成 training-execution Delta 最小修订；K6-T01～18 与原 F01 等守卫回归待 B.4/B.5。 | CLOSED |
| K7（15） | XML/TrainingTaskMapper.xml:164–222、TrainingAdmission.java:246–259、TrainingFreeTextAnswer.java:60–70、TrainingAssessmentCheckpoint.java:54–70、TrainingReportCheckpoint.java:86–125,193–230。见下列版本矩阵及整改，B.1/B.2/B.3/B.5，TR-05/07 各自涉及部分。K7-T01～09。 | CLOSED（实现待验证） |
| K8（13） | TrainingTurnMapper.xml:106–114、TrainingExecutionMapper.xml:124–139、TrainingPersistenceTests.java:1755–1881，旧 snapshot 可为原请求或测试辅助模式，不能断言生产历史均能还原。采用 §12.6 解析状态、严格新协议、历史不可变、未知评价无有效依据；B.1/B.2。K8-T01～06。 | CLOSED |

K5.19～K5.33 已经明确阻塞事实产生、解除、实际关系校验及自动推进规则。逻辑身份基于现有稳定 point_key、Turn、Revision 和局部 findingRef，使用 question/assessment JSONB 扩展等已确定兼容方案。TrainingQuestionCandidate.parse 当前要求 schemaVersion=1、root 六字段，TrainingQuestionCheckpoint.currentQuestion 同样要求 question schemaVersion=1，故 B.3 必须明确新增动态问答候选版本，保留旧版 Questioning 校验、旧题投影与严格新版读取；不可暗中将 v1 六字段约束改成可接受任意附加字段。B.2 先落实阻塞/验证事实协议和事务，B.3 绑定真实目标题，依实际合法评价计算无阻塞并校验推进；Gold 验证语义关联，代码测试验证引用、资格与原子性。K5 是已关闭设计契约，新增能力仍须实施及测试。

#### K7 · 业务版本、成果版本及实际整改

state_version 用于并发控制、业务状态和合法写回；outcome_version 为报告相关成果事实的单调版本，与有效评估次数独立。以下矩阵为最终适用规则，同一原子成果事务仅递增一次，失败回滚、重复请求或未知提交结果重查不重复计量。

| 业务事件 | outcome_version |
| --- | --- |
| 正式答案成功受理 | +1 |
| 有效评估修订提交 | +1 |
| 无效内容评价修订提交 | +1 |
| 同一评估事务的 Mastery 更新 | 合并递增 |
| 历史合法纠正 | +1 |
| 合法放弃评估 | +1（按已修订 Delta 原子处置） |
| 薄弱点有效成果变化 | 按所属事务递增 |
| 跳过状态有效变化 | +1 |
| 正式完成相关成果事实变化 | +1 |
| 影响报告范围的有效计划修订 | +1 |
| 普通导航、单纯生成新待答题 | 不变 |
| 提示或讲解 | 仅改变正式报告统计事实时递增 |
| 模型调用失败、Retry / Recovery 受理、幂等重复 | 不变 |
| 历史质疑受理 | 不变 |
| 单纯来源撤权 | 不变 |

M1 现状：TaskMapper.advanceStateVersion 仅 +state；advanceOutcome（207–213）在 TRAINING 同时 CAS 增加两版本。显式 ANSWER 和 FREE_TEXT T2 分别只调用 advanceStateVersion，评估有效分支已有 advanceOutcome，activateRevision（190–199）、moveToQuestion（201–206）、beginReport（214–222）以及 completeReport（169–178）只增 state。要在 B.1 把合法答卷受理的版本修改合并到原 Task 锁内事务并以新 state_version 构造/更新 Execution；B.2 使所有签入合法评价的修订写入同事务 outcome+1（无效评价不写 Mastery）；B.3 将影响报告范围的生效计划修订、跳过有效处理状态与适用完成成果事务合并递增（草稿编辑不加，单纯位置或题目交付不加）。K6 处置在 B.5 经授权后同事务加一次。保持旧 state_version CAS、请求指纹、持久版本不批量重算；扩展相应 SQL/Repository，让 state/outcome 预期值与新结果范围相符。既有真实测试 answerReplayPreservesOriginalVersionAndInteraction、assessmentCheckpointSurvivesFollowUpFailureAndRetry、revisionKeepsHistoricalQuestionAcrossTwoVersionsAndAcceptsItsAnswer、M1 报告版本保护用例须定向回归，新增 K7 断言。

TR-05 历史纠正（含 COMPLETED）及完整弱点变化按实际所属事务递增；TR-07 正式完成/提前结束固定统计与报告范围，若形成正式完成成果（完成原因、固定范围等）则在固定 Report.sourceOutcomeVersion 及 REPORTING 续步之前原子推进成果版本，使用更新后的权威值，避免首份报告刚交付即过时。报告递交本身仅履行既有状态/质量交付，无额外训练成果时不重复增加版本。§7.4 已明确处理进度、有效覆盖、等级目标及固定报告统计，未明确将单纯提示/讲解次数入报告；纯辅助事件不单独递增，若所属后续授权事务改变已定义的报告成果才合并增加。完成候选只是资格回执，若同事务实际完成知识点，则成果事实按矩阵递增，候选绑定新的 outcome_version。来源授权独立校验，Report 版本相等不意味着受限正文可读。报告具体统计属于 TR-07。

#### 正式需求一致性及 K6 最小修订（A.4 已正式授权并完成）

K2 无独立 Task 固定截止时间，与 knowledge-training「任务创建及生命周期」的刷新、跨天及重启恢复和 training-execution「正式考察和分层预算」一致。K5 阻塞产生、验证与解除是 knowledge-training「动态训练及位置」允许动作及有效历史、training-assessment「回答分析和掌握」「答题辅助状态与证据资格」「纠正后重建有效成果」的工程细化；只限制自动推进，合法主动导航/跳过不清除阻塞，TR-05 完整弱点及历史纠正仍适用。完成候选是内部资格事实，TR-07 仍按原任务生命周期和固定统计报告契约交付报告后才 COMPLETED。K7 版本支撑既有报告过时规则。以上无须修改其他 Delta 或 Proposal。

A.4 K6.27～K6.33 明确授权仅修改 training-execution/spec.md 的「恢复、取消和代次（REL-08～11、16，INV-07～09，E2E-06）」Requirement。原 Requirement 及全部已有 Scenario 原文保留，追加获批 SHALL 约束及「合法放弃被阻断的正式答卷评估」Scenario，明确以尚未提交内容评价为准，即使评价无效亦不得再放弃评估；已提交内容评价而反馈、追问未交付属于续步恢复。新增 Scenario 要求原子业务/成果版本、保持 ANSWERED 与原答及正式考察、不造评价或成果、不自动跳过、恢复及提交互斥、幂等、事务失败保留待评估义务、拒绝迟到或重新激活及后续原守卫。正式条文以该唯一 Delta 文件为准。

此受控例外与 training-execution 原恢复、取消及代次、不重复计量、Task/链预算相容；与 knowledge-training「来源与证据」「知识点降级与内容授权」的真实授权规则、合法导航及生命周期相容；与 training-assessment「回答分析和掌握」的已提交内容评价前提及独立证据规则相容。放弃不代表跳点、无效评价、掌握或任务完成。保护仍 PENDING 答卷义务，任意普通操作不能绕过。M1 已验收 F01、状态及代次契约仍作为基线，B.3/B.5 只在可信 ABANDON_ASSESSMENT SUCCESS 回执及真实原答身份成立时解除该答卷阻塞。需回归 TrainingPersistenceTests.freeTextCannotSupersedeUndeliveredFirstQuestion、unansweredAssessmentBlocksDraftRejection、assessmentCheckpointSurvivesFollowUpFailureAndRetry、revisionKeepsHistoricalQuestionAcrossTwoVersionsAndAcceptsItsAnswer，以及既有受理/重试/LOCAL 取消、副作用与新后继等场景。本轮普通代码待实施及验证，不构成设计缺口。

受影响 AC-05/06/07/09/11/12/16/19、REL-01/02/04/07～13/16、INV-01/03～09/11/12、E2E-03/04/06/07；TR-04 B.4/B.5、TR-07 处置四类统计、TR-08 正式交互入口；K6-T01～18 及原 D5/D6/D7 对应场景。原正式任务 4.1 范围仍由 4.1 交付，未增加任务数，没有修改 Proposal、其他 Delta 或 Main Specs。A.4 正式需求一致性核对 PASS，K1～K8 工程契约 CLOSED，实施和测试仍待人工授权。

### 12.11 140 条确认条款与验收追踪

以下每一行对应 A.2 人工确认的同序号 D 条款。D*-Txx 为原 140 个验收追踪编号，已按 A.3 K 裁决修正适用规则及断言，K1～K8 对应 D 条款列于补充矩阵。被替代旧语义只作为修正关系保留，不再作为并行约束。允许一个真实测试覆盖多条断言，不能以矩阵数量冒充已执行测试。各组继承 AC/REL/INV/E2E 与任务 4.1 批次映射，不增 Checklist；所有测试均为后续计划。

#### D1（8 项）

适用 AC-05/13、REL-01/02/06/09/10/16、INV-04/05/06/07/08、E2E-04。

| 条款及场景 | 已确认规则 | 批次 | 最小验收断言 |
| --- | --- | --- | --- |
| D1-T01 | TR-04 完成普通有效评估及最小 Mastery 更新闭环 | B.2 | 原答成功评估并更新稳定点成果，讲解后新题独立验证 |
| D1-T02 | Assessment Revision、适用 Mastery、成果版本及实际续步原子提交（K7） | B.2 | 有效/无效 revision 同事务 outcome+1，失败全回滚，续步失败不回滚 |
| D1-T03 | 模型建议 Mastery，Java 按真实历史、辅助资格及正式规则裁决 | B.2 | 错误 previousLevel、非法建议及辅助证据不能直接改变等级 |
| D1-T04 | 正式回答次数、有效评估、独立资格及正向证据分别管理（K5/K8） | B.1/B.2 | 有效、无效、失败、辅助、UNKNOWN、LEGACY_UNKNOWN 各事实独立 |
| D1-T05 | 扩展 TrainingAssessmentCheckpoint | B.2 | 真实 Checkpoint/CAS 路径验证，复用既有 Worker |
| D1-T06 | 完整薄弱点生命周期、历史纠正、Mastery 重建、COMPLETED 纠正由 TR-05 完成 | B.2/C | 普通评估完成，历史质疑仅受理，不修改旧成果 |
| D1-T07 | 保留原始评价、建议、有效修订身份、辅助资格及来源依赖 | B.2/B.4 | 读回与原答、修订、实际注入及 applied 结果一致 |
| D1-T08 | 沿用八表及版本化 JSONB | C | 核查迁移和结构差异，历史数据可读 |

#### D2（12 项）

适用 AC-05/06、REL-01～06/08～13/16、INV-01/03/04/06～09/11/12。

| 条款及场景 | 已确认规则 | 批次 | 最小验收断言 |
| --- | --- | --- | --- |
| D2-T01 | FREE_TEXT 独立 Intent Recognition | B.1 | 自由输入仅调用一次正常 Intent，再按意图路由 |
| D2-T02 | 显式 Action 直接 Java 路由 | B.1 | 显式答题及讲解无 Intent 请求 |
| D2-T03 | FREE_TEXT 先持久化请求，再执行 Intent | B.1 | 发送前数据库可读原请求及 PENDING/运行事实 |
| D2-T04 | 正式答案先受理，再 Assessing（K7/K8） | B.1/B.2 | 评估 HTTP 前 ANSWERED/PENDING、原答、资格、计量、成果版本已提交 |
| D2-T05 | 禁止模型改写原答 | B.1 | 恶意候选改写字段拒绝，原文逐字相同 |
| D2-T06 | 十种既有逻辑意图及 K4 可选可信目标 | B.1/B.3 | 枚举、目标 type/selector、候选短引用及非法值 |
| D2-T07 | 每次一个主要业务动作，次要意图仅作诊断 | B.1 | 混合意图不执行两个动作或计量两次 |
| D2-T08 | 明确不会是正式回答，仅请求讲解不是 | B.1/B.2 | 单独不会与不会请讲解分别断言答卷和 UNKNOWN |
| D2-T09 | 歧义澄清，不计正式考察（K4） | B.1 | CLARIFY 无目标业务写入且释放 Worker |
| D2-T10 | Intent 最小上下文，无主动检索及长期记忆 | B.1/B.4 | 检查发送载荷及检索、记忆调用次数为零 |
| D2-T11 | 复用 Admission、Checkpoint、预算与可靠执行 | B.1 | 重复、并发、取消与版本竞争走现有事务 |
| D2-T12 | V1 独立 Intent 和 Assessing，无关键词优化 | B.1/B.2 | 实际 HTTP 轨迹及配置矩阵校验 |

#### D3（16 项）

适用 AC-05/13、REL-01/04/06/09/16、INV-04/05/06/07/11、E2E-04。

| 条款及场景 | 已确认规则 | 批次 | 最小验收断言 |
| --- | --- | --- | --- |
| D3-T01 | 内容评价、有效资格、独立资格及掌握分别管理 | B.2 | 分别断言持久字段、计数及等级 |
| D3-T02 | 内容五枚举，NOT_ASSESSED 为业务状态 | B.2 | 五合法值及非法模型 NOT_ASSESSED 拒绝 |
| D3-T03 | correctPoints、missingPoints、incorrectPoints 独立 | B.2 | 缺失与错误认知分开，结构和 Gold 检查 |
| D3-T04 | Java 根据辅助事实确定三种正常资格；旧资格另按 K8 解析 | B.1/B.2 | 三资格与三解析状态，模型自报无效，新非法严格拒绝 |
| D3-T05 | 前四评价 INDEPENDENT/ASSISTED 可有效；ANSWER_EXPOSED 与 LEGACY_UNKNOWN 无效（K8） | B.2 | 15 正常组合及历史未知额外守卫 |
| D3-T06 | UNKNOWN 有效负向，受辅助资格约束 | B.2 | 三类 UNKNOWN 及历史计数 |
| D3-T07 | INSUFFICIENT 不形成有效掌握 | B.2 | 无效修订可展示，Mastery 不降级 |
| D3-T08 | ASSESSED 表示评价完成；ANSWERED/PENDING 或合法 ABANDONED 见 K6 | B.2/B.5 | 无效评价 ASSESSED，技术失败保持待评估，合法放弃不造修订 |
| D3-T09 | 模型候选与持久修订协议分开 | B.2 | 模型无法控制修订、版本及来源 |
| D3-T10 | Java 决定身份、有效性、资格、等级、动作、计量、来源和版本 | B.2/B.3/B.4 | 伪造服务端字段拒绝或按真实事实裁决 |
| D3-T11 | 无效评价追加修订不加有效次数但 outcome+1（K7）；技术失败无虚假评价 | B.2 | 真实 PG valid=false、无有效指针、不增有效计数、失败/回滚版本不变 |
| D3-T12 | 保存 Proposed/Applied 差异及原因，历史不可覆盖 | B.2 | 重复、纠正历史篡改及迟到提交拒绝 |
| D3-T13 | 继承普通 Mastery 转换；独立正确正向证据、辅助正确及历史未知限制（K5/K8） | B.2 | 有效历史与等级、正向依据、后续负向参与判断；K5.19～33 阻塞产生/解除及后续负向 |
| D3-T14 | 接受语义等价，参考说明非唯一标准，证据不足不归责用户 | B.2/B.4 | 等价回答、错误参考与资料不足 Gold |
| D3-T15 | 明确长度、数量及 Token 限制 | B.2 | 边界值、超限、截断、重复键及一次结构修复 |
| D3-T16 | Assessment Gold 30 条，至少 26 条语义通过，硬约束 100% | B.5 | 离线样本和确定性校验；TR-09 语义裁决 |

#### D4（18 项）

适用 AC-04/06/07/10/12、REL-06/12/13/16、INV-02/03/05/06/11、E2E-04/07。

| 条款及场景 | 已确认规则 | 批次 | 最小验收断言 |
| --- | --- | --- | --- |
| D4-T01 | Assessing 合并决策建议，无独立 Decision 调用 | B.2/B.3 | HTTP 次数及同一评估结果 |
| D4-T02 | Java 计算 allowedActions 并裁决 | B.3 | 全部状态组合及越权建议 |
| D4-T03 | FOLLOW_UP、NEW_QUESTION、EXPLAIN、CLARIFY、NEXT_POINT、NEXT_MODULE、WAIT_USER、COMPLETE 八类 | B.3 | 枚举及实际续步映射全覆盖 |
| D4-T04 | 训练动作与难度独立 | B.3 | 动作合法但难度非法分别裁决 |
| D4-T05 | 评价、辅助资格及事实驱动矩阵 | B.3 | 五类评价和三类资格参数化 |
| D4-T06 | Planning 提出明确布尔重点属性（K3） | B.3 | 新计划严格版本、旧计划默认普通、草稿确认及稳定 key |
| D4-T07 | 普通最低1/目标1～3，重点最低2/目标2～5，硬上限8（K3/K5） | B.3 | 目标/硬限边界、显式追加、稳定 key 和正向证据门槛 |
| D4-T08 | 满足全部 K5 守卫可提前推进，也可合法继续 | B.3 | 普通/重点正向计数、实质不同题目、等级、阻塞事实 |
| D4-T09 | 追问和新题创建真实新 Turn，追问关联父题 | B.3 | 无占位、父子关系及独立新题 |
| D4-T10 | 连续追问默认最多三次，不含初始题 | B.3 | 第三次边界、第四次回退、新题重置追问链 |
| D4-T11 | 每次最多调整一级 | B.3 | D1/D4 边界、多级建议禁止 |
| D4-T12 | 当前训练难度与原始学习目标分离 | B.3 | 换难度不改计划目标、初始设置或旧题 |
| D4-T13 | 辅助正确及答案复述不自动升难度 | B.3 | 两类资格 INCREASE 被裁决 |
| D4-T14 | 自动推进通过 K5 确定性守卫 | B.3 | 最低次数、目标等级、正向证据、按 K5.19～33 计算未解除阻塞、合法目标及待办 |
| D4-T15 | 硬上限停止继续正式考察，不自动掌握（K5） | B.3 | 第八次仍可讲解，出题拒绝、合法追加/结束 |
| D4-T16 | 业务非法建议确定性回退，无额外调用 | B.3 | 结构非法与业务非法分别断言 HTTP 次数 |
| D4-T17 | 保存 Proposed/Applied 动作、难度及原因 | B.3 | 复核模型建议、实际续步及裁决理由 |
| D4-T18 | Decision Gold 20 条及独立动作矩阵 | B.3/B.5 | 参数化单测及 Gold 数量、最终 TR-09 ≥17 |

#### D5（22 项）

适用 AC-11/12/19、REL-01～05/08～13/16、INV-01/03～05/07～09/11/12、E2E-06/07。

| 条款及场景 | 已确认规则 | 批次 | 最小验收断言 |
| --- | --- | --- | --- |
| D5-T01 | 复用 M1 可靠执行 | B.5 | 实际 Worker、PG、取消与扫描回归 |
| D5-T02 | 原链 Retry、显式新逻辑恢复两层 | B.5 | 分别验证继承账本和独立新链 |
| D5-T03 | 原链可重试时优先原链 | B.5 | 原链可用拒绝新逻辑恢复 |
| D5-T04 | 新逻辑恢复仅用户显式发起 | B.5 | 失败及扫描无自动新链 |
| D5-T05 | 支持 RESUME_ASSESSMENT（K2/K6） | B.5 | 合法 PENDING 原答、原链耗尽后恢复；ABANDONED 禁止 |
| D5-T06 | 支持 RESUME_CONTINUATION | B.5 | 已评估续步耗尽后仅执行具体生成或动作 |
| D5-T07 | 恢复评估不重新受理或计量 | B.5 | 原答、计量和身份保持 |
| D5-T08 | 恢复续步不重复评估和 Mastery 更新 | B.5 | 无 Assessing HTTP、assessment_count 不变 |
| D5-T09 | 持久化已裁决未交付续步 | B.2/B.5 | 重建容器读取 sourceRevision、动作和参数 |
| D5-T10 | 续步 PENDING/DELIVERED/SUPERSEDED/ABANDONED | B.5 | 状态转换及非法逆转 |
| D5-T11 | Execution 失败不自动失效续步 | B.5 | FAILED/CANCELLED 后仍 PENDING |
| D5-T12 | 允许合法放弃评估后未交付续步 | B.5 | 放弃与原成果同事务保护，后续不能恢复 |
| D5-T13 | PENDING 待评估禁止绕过，K6 正式 Delta 已修订的合法 ABANDONED 例外（替代一律阻塞 ANSWERED） | B.5 | 普通训练不得覆盖原答；处置成功后重验原有守卫 |
| D5-T14 | 新恢复继承 Task 累计预算，独立合法 Execution 期限；无 Task 截止时间（K2 修正） | B.5 | 原 Task 账本保留、原链期限固定、新链合法独立期限及跨天 |
| D5-T15 | Task 累计资源耗尽禁止新增模型，允许合法非模型处置（K2 修正） | B.5 | 额度不足拒绝，追加后原链优先；合法退出零模型 |
| D5-T16 | 同恢复目标最多一活跃执行，与放弃互斥（K6） | B.5 | 真实 PG Retry/新恢复/放弃竞争 |
| D5-T17 | 已交付、替代或放弃续步/已放弃待评估义务不得再激活（K6） | B.5 | 终态、来源恢复、重复及不同键拒绝 |
| D5-T18 | 复用数据库并发控制 | B.5 | 真实 PG 两连接、Task 锁及活跃唯一索引 |
| D5-T19 | 重启复用恢复机制 | B.5 | 进程重建、PENDING 补扫、RUNNING 换代、有界收敛 |
| D5-T20 | 恢复重新检查业务事实、来源和上下文 | B.5 | 过期版本、失权、证据不足或预算拒绝 |
| D5-T21 | 沿用 Execution 与 Checkpoint 八表 | B.5 | 状态及关系重启 round-trip、无重复权威数据 |
| D5-T22 | TR-04 恢复能力，TR-08 正式入口 | B.5/C | 内部服务联验，API/UI 追踪至 8.1 |

#### D6（24 项）

适用 AC-08/09/11/19、REL-04～07/08～13/16、INV-03/04/07～09/11/12、E2E-02/03/06。

| 条款及场景 | 已确认规则 | 批次 | 最小验收断言 |
| --- | --- | --- | --- |
| D6-T01 | LOCAL 动态训练最小闭环 | B.4 | 题目→答案→评估→讲解/新题实际受保护链路 |
| D6-T02 | 复用 LOCAL 检索、Gateway、Checkpoint | B.4 | 生产 Worker、实际 HTTP Stub 和 PG 预占验收 |
| D6-T03 | 无独立评估 RAG 服务 | B.4 | 代码及共享组件调用路径检查 |
| D6-T04 | Intent 不检索，其他节点按需 | B.4 | 各节点资源实际次数 |
| D6-T05 | 优先复用合法相关 Evidence | B.4 | 同点复用零额外检索，无关或失效则必要补查 |
| D6-T06 | Matched/Injected/Cited 分别记录 | B.4 | 候选裁剪后实际发送及引用集合对比 |
| D6-T07 | 引用属于实际注入集合 | B.4 | 未知、旧调用短 ID、未注入引用拒绝 |
| D6-T08 | 依赖覆盖全部受限输入及派生 | B.4 | 继承题目、反馈、解释和 Focus 实际来源并集 |
| D6-T09 | 区分答不足、系统资料不足和不可访问 | B.4 | 三个错误路径与状态/计量分别断言 |
| D6-T10 | 系统证据不足保留 ANSWERED/PENDING，无虚假评价（K6） | B.4/B.5 | 原答/计量/Mastery 不变，合法出口 |
| D6-T11 | LOCAL 不隐式降级 GENERAL | B.4 | 空召回、检索异常、撤权及预算失败无隐式降级调用 |
| D6-T12 | 显式降级遵守既有授权和实际输入来源（K6） | B.4 | 逐点授权、撤销、重启、不可访问原题不降级消费 |
| D6-T13 | 保持 requiresLocalAccess、sourceDependencies | B.4 | 运行依赖切换与历史定格独立，旧代次拒绝 |
| D6-T14 | Java 确定实际来源依赖 | B.4 | 模型伪造来源或删引用不能解除保护 |
| D6-T15 | 区分发布更新与授权撤销 | B.4 | 历史合法版本回查、再注入适用性及失权分别验证 |
| D6-T16 | 撤权不自动改变原答、合法统计、Mastery | B.4 | 撤权后原答、计数、等级保持 |
| D6-T17 | 不可分离派生内容整体隐藏 | B.4 | 受限反馈/摘要/Trace 读、注入、导出拒绝 |
| D6-T18 | 调用前和提交前双重校验 | B.4 | 复核前、发送间批准窗口、HTTP 中撤权及成果拒绝 |
| D6-T19 | 历史读取及重注入重验授权 | B.4 | 失权历史题、评估、讲解、Focus 不能返回/再发送 |
| D6-T20 | 保持锁序和事务边界 | B.4 | PG 删除竞态及外部调用无长事务 |
| D6-T21 | 逻辑链共享预算 | B.4 | Chat/检索/Embedding/Rerank 预占、结算和恢复继承 |
| D6-T22 | 确定性最小上下文选择 | B.4 | P0/P1/P2、满预算与不可截断核心输入 |
| D6-T23 | Compaction、Memory V2、语义历史召回留 TR-06 | B.4/C | 无相关新增调用或摘要写回 |
| D6-T24 | 八表和既有 RAG 参数算法 | B.4/C | 共享检索回归、无新增表或参数调整 |

#### D7（20 项）

适用 AC-06/07/10/12/13、REL-01/02/08～12/15/16、INV-02～09/12、E2E-04/05/07。

| 条款及场景 | 已确认规则 | 批次 | 最小验收断言 |
| --- | --- | --- | --- |
| D7-T01 | 辅助影响 NONE/PARTIAL/FULL | B.1 | 枚举及三级资格映射 |
| D7-T02 | 按实际交付内容判断辅助影响 | B.1/B.3 | 题意澄清、提示、讲解和完整答案按正文归类 |
| D7-T03 | 模型建议、Java 最低级别及保守裁决 | B.1/B.3 | 低报和歧义按最低/FULL 规则处理 |
| D7-T04 | 仅成功提交且可获取的辅助成果形成事实 | B.1/B.3 | 失败、取消及迟到不产生辅助事件 |
| D7-T05 | 复用 Execution 事件和 Task 统一序号 | B.1 | 事件与答卷/评估顺序稳定，CAS 回滚 |
| D7-T06 | 同题影响单向累积 | B.1 | FULL 后 NONE 不降低，重启还原 |
| D7-T07 | 受理冻结版本化资格至 answer_snapshot（K8/K7） | B.1 | T2 原答/资格/计量/成果版本原子提交 |
| D7-T08 | 后续辅助不反改历史资格 | B.1/B.3 | 先答后讲解，原快照字节不变 |
| D7-T09 | 同题重答新 Turn 并继承辅助事实 | B.3 | retry_of_turn_id、原历史及正式计量 |
| D7-T10 | 讲解后实质性新题验证独立掌握 | B.3 | 新场景题 INDEPENDENT、原题 FULL 保留 |
| D7-T11 | V1 无独立题目审核模型或语义重复检测 | B.3 | 确定性文本重复拒绝和 Gold，记录语义限制 |
| D7-T12 | 导航、跳过、完成不同语义 | B.3 | 分别验证位置、处理状态和计量 |
| D7-T13 | 导航离开保留合法待答题 | B.3 | A→B 待答原题及辅助事实保留 |
| D7-T14 | 扩展 M1 当前题绑定 | B.3 | 新导航回执兼容 V1，旧绑定失效 |
| D7-T15 | 返回优先恢复合法原待答题 | B.3 | B→A 恢复原 ID 与资格，无新题调用 |
| D7-T16 | 导航不得绕过 PENDING 待评估及守卫，ABANDONED 例外必须符合 K6 正式 Delta | B.3/B.5 | PENDING、活跃及非法目标拒绝，合法处置后重验导航 |
| D7-T17 | TR-04 质疑受理、TR-05 纠正 | B.3 | 目标修订及原文持久，原 Mastery 不变 |
| D7-T18 | 待质疑不持续占用活跃资格 | B.3 | 同步终态回执，PENDING_REVIEW 保留 |
| D7-T19 | 质疑不计考察、不提前改成果或 outcome_version（K7） | B.3 | TRAINING/COMPLETED、重复请求、错误归属、目标修订固定 |
| D7-T20 | 八表及事件协议 | B.3/C | 无额外表，历史与新 JSONB 兼容 |

#### D8（20 项）

适用 AC-05～07/11/19、REL-01～06/08～13/16、INV-01～09/11/12、E2E-04/06。

| 条款及场景 | 已确认规则 | 批次 | 最小验收断言 |
| --- | --- | --- | --- |
| D8-T01 | 区分 Action、Step、Decision | B.1/B.3 | 原动作不被模型建议覆盖，组合校验 |
| D8-T02 | 优先保留 M1 持久契约 | B.1/C | 旧 ANSWER/FREE_TEXT 及 Planning/首题回归 |
| D8-T03 | Design 建立逻辑与实际映射 | A.2/C | §12.9 精确旧值及拟新增矩阵核对 |
| D8-T04 | 无批量重命名或已有 Execution 迁移 | B.1/C | 旧行及指纹不改变 |
| D8-T05 | Worker 显式 Action/Step 矩阵 | B.5 | 合法支持、非法组合、无 Node 不领取 |
| D8-T06 | 必要守卫齐备才启用领取 | B.5 | 生产受理与领取集合一致、组合完整 |
| D8-T07 | 确定性操作不强制 LLM Worker | B.3 | 导航、跳过、质疑等适用操作零 Chat |
| D8-T08 | 冻结完整请求上限（K1 修正输入表头） | B.1/B.2/B.3/B.4 | 输入估算+输出预留，链、Task 限额保持 |
| D8-T09 | Intent/Assessing Temperature 0.1 | B.1/B.2 | 实际 HTTP 参数断言 |
| D8-T10 | Explaining 0.2、Questioning 0.4 | B.3 | 实际 HTTP 参数与 Planning 兼容 |
| D8-T11 | 无独立 Decision/Mastery 调用 | B.2/B.3 | 正常调用次数和账本 |
| D8-T12 | Prompt、候选、持久协议版本化 | B.1/B.2/B.3 | 旧协议回读、未知版本拒绝、固定 Prompt |
| D8-T13 | A.2/A.3/A.4、B.1～B.5、C 分批 | A.4/C | Tasks 4.1 普通批次，K5/K6 闭合记录及生产门禁 |
| D8-T14 | 中间批次不开放不完整链 | B.1～B.5 | 生产装配、受理及所有后继闭合检查 |
| D8-T15 | 70 条专项 Gold | B.5 | 20/30/20 数量、唯一 ID、JSONL 及评分规则 |
| D8-T16 | 真实语义质量最终门禁 TR-09 | B.5/C | 离线确定性报告明确语义未验证 |
| D8-T17 | TR-04C 验收后勾选 4.1 | C | 全批验收及独立审查关闭阻塞后单独授权 |
| D8-T18 | M2 FULL Review 留 5.2 | C | M2 整体门禁追踪 |
| D8-T19 | 现有功能分支及分批授权 | A.2/C | 基线、候选指纹、授权及进度核对 |
| D8-T20 | 实施前 D/K 同步及 Strict Validate | A.4 | 全 Artifact 一致性，K5/K6 门禁关闭及独立授权 |


#### K1～K8 补充裁决（135 条）

以下条款编号 Kx.y 与人工裁决顺序一一对应，关联 D 原条款的最终语义；下列工程验收 T 编号为测试场景，可复用用例，不宣称已执行。K3～K8 的全部人工指定测试编号逐项落盘于下表及紧随的专项场景清单。K1/K2 按本组断言及对应 D 组验证，K5/K6 A.4 最终裁决、正式规范修订及兼容扩展见 §12.4～12.5、§12.10。所有工程契约已明确，实际实现与验证待授权。

##### K1（6 项）

关联 D8-T08～10、D3-T15，实施 B.1～B.4。

| 条款 | 最终规则 | 验收追踪 |
| --- | --- | --- |
| K1.1 | 完整请求 Token 预算语义 | 实际发送估算输入+预留不超过 total |
| K1.2 | 输入估算与输出预留共同占额度 | 等于上限可请求，超 1 拒绝 |
| K1.3 | 保持 4000/12000/12000/8000 | 四节点硬上限参数化 |
| K1.4 | 保持 D8 输出预留 | 512/2048/3072/1536 实际 HTTP |
| K1.5 | 链和 Task 累计预算不变 | 4/64000/3/12/6 与既有 Task 账本验证 |
| K1.6 | 修正 D8 输入表头和描述 | §12.8 全文及矩阵一致性检查 |


##### K2（9 项）

关联 D5-T01～04、T14～15、T19～20、D8-T08，实施 B.5。

| 条款 | 最终规则 | 验收追踪 |
| --- | --- | --- |
| K2.1 | MVP 无 Task 独立固定截止时间 | V21 及协议核查无新增字段 |
| K2.2 | Task 累计资源及生命周期保护 | Task 状态/资源/考察守卫 |
| K2.3 | 逻辑链固定期限 | 原 chain deadline 不被刷新 |
| K2.4 | Retry 继承期限及消耗 | 重试及换代比较 deadline 与账本 |
| K2.5 | 新逻辑恢复新合法 Execution 期限 | 原链耗尽及显式操作才新建 |
| K2.6 | 不重置 Task 消耗 | 新链前后 Task 累计相同 |
| K2.7 | 合法跨天训练恢复 | 跨天/重启真实时钟可恢复，原链已过期走显式路径 |
| K2.8 | 修正 D5 Task 期限描述及断言 | D5-T14/T15 更新 |
| K2.9 | 无期限字段、额外调度、延期机制 | 八表与调度差异检查 |


##### K3（12 项）

关联 D4-T06～08、D1-T08、D8-T12，实施 B.3。

| 条款 | 最终规则 | 验收追踪 |
| --- | --- | --- |
| K3.1 | 重点与模块 priority 分离 | K3-T03 高优先级模块与点属性独立 |
| K3.2 | 现有点表布尔属性 | K3-T05 新字段映射 |
| K3.3 | 不新增业务表 | K3-T05 既有表迁移 |
| K3.4 | Planning 提出属性 | K3-T02 新协议严格校验 |
| K3.5 | Java 校验持久化 | K3-T02/T05 布尔与读回 |
| K3.6 | 计划版本内稳定 | K3-T04 确认快照不可改 |
| K3.7 | 新版本可调整重点 | K3-T03 换版属性独立 |
| K3.8 | 变化不改 point_key 或历史计量 | K3-T03 稳定身份/成果/额度 |
| K3.9 | 历史默认普通 | K3-T01 旧行映射 false |
| K3.10 | 新旧协议版本化兼容 | K3-T02/T05 v1 合法缺省、v2 必填 |
| K3.11 | 无动态分类模型/重点比例 | K3-T02/T05 调用及配置 |
| K3.12 | B.3 授权实施数据模型 | K3-T05 Flyway 新库/升级及旧迁移校验和 |


##### K4（14 项）

关联 D2-T06～09/T10、D7-T13～18、D8-T03，实施 B.1/B.3。

| 条款 | 最终规则 | 验收追踪 |
| --- | --- | --- |
| K4.1 | 可选 target | K4-T01 协议解析 |
| K4.2 | 四种目标类型 | K4-T01 MODULE/KNOWLEDGE_POINT/TURN/ASSESSMENT_REVISION |
| K4.3 | 五种 selector | K4-T01/T03 CURRENT/NEXT/PREVIOUS/CANDIDATE/UNRESOLVED |
| K4.4 | Java 可信候选集合 | K4-T01 实际注入短 ID |
| K4.5 | 模型仅建议无授权 | K4-T02 伪造引用拒绝 |
| K4.6 | Java 校验绑定 | K4-T04/T05 归属及版本 |
| K4.7 | 描述不是身份 | K4-T02 mention 不可当 ID |
| K4.8 | 歧义澄清 | K4-T03 无业务写入 |
| K4.9 | 显式 Action Java 路由 | K4-T07 零 Intent |
| K4.10 | 质疑冻结实际 Turn/Revision | K4-T06 后续替代仍指旧修订 |
| K4.11 | 不绕过业务守卫 | K4-T07 待评估/活跃/目标非法拒绝 |
| K4.12 | 无额外目标模型/语义召回 | K4-T01/T03 请求计数 |
| K4.13 | 候选受完整预算 | K4-T03 候选不足澄清 |
| K4.14 | B.1 协议 B.3 业务闭合 | K4-T01～07 实际入口及门禁 |


##### K5（33 项）

关联 D1-T03/T04、D3-T04～06/T13、D4-T07～08/T14～15、D7-T12，实施 B.2/B.3。

| 条款 | 最终规则 | 验收追踪 |
| --- | --- | --- |
| K5.1 | 考察、Mastery、完成独立 | K5-T06/T07 三事实分别核对 |
| K5.2 | 正向证据为有效独立 CORRECT | K5-T01/T04 有效修订/资格/结果 |
| K5.3 | 独立部分正确非充分 | K5-T01/T02 部分正确不计正向 |
| K5.4 | 普通至少 1 次和 1 正向 | K5-T01 阈值 |
| K5.5 | 重点至少 2 次及 2 正向 | K5-T02 阈值 |
| K5.6 | 重点正向来自实质不同题 | K5-T03 同题重答不重复 |
| K5.7 | 满足既有 Mastery 目标 | K5-T01 真实等级及目标 |
| K5.8 | 历史正确不掩盖当前阻塞误区 | K5-T05/T18/T19，按 K5.19～33 |
| K5.9 | TR-04 最小守卫，完整弱点 TR-05 | K5-T05 不提前实现纠正 |
| K5.10 | 资格不强制立即推进 | K5-T01 可合法继续 |
| K5.11 | 主动推进/跳过/导航不代表掌握 | K5-T07 等级不变 |
| K5.12 | 硬上限不自动掌握 | K5-T06 额度及成果独立 |
| K5.13 | 最后一点检查整个 Task | K5-T08 未处理点或事实 |
| K5.14 | 保存合法完成候选 | K5-T08/T10 版本及事实 |
| K5.15 | 无提前报告或不支持执行 | K5-T09 无活跃 REPORTING |
| K5.16 | 无新 Task 状态 | K5-T09 状态机检查 |
| K5.17 | TR-07 重验候选 | K5-T10 失效候选拒绝 |
| K5.18 | 原完成及提前结束规则保持 | K5-T09/T10 FINISHING 与报告原子契约 |
| K5.19 | 阻塞事实来源于有效评价 | K5-T11/T13 有效性先裁决 |
| K5.20 | 有效 INCORRECT、UNKNOWN 产生阻塞 | K5-T11 必需项及缺项修复/拒绝 |
| K5.21 | 有效 PARTIALLY_CORRECT 仅核心遗漏或实质错误认知产生阻塞 | K5-T12 问题及学习目标范围 |
| K5.22 | 无效评价、技术失败无新阻塞 | K5-T13 不新增或解除 |
| K5.23 | 模型候选、Java 合法裁决 | K5-T11/T12/T17 实际依据、结构及身份 |
| K5.24 | 复用版本化 Assessment Revision 保存产生和验证事实 | K5-T20 修订追加、回滚及版本 |
| K5.25 | point_key、Turn、Revision 及内部 ref 绑定真实阻塞 | K5-T17 稳定身份及越权拒绝 |
| K5.26 | 针对性新题冻结合法验证目标 | K5-T15/T17 真实候选与题目绑定 |
| K5.27 | 后续有效独立正确新题验证方可解除 | K5-T15 八项充分条件 |
| K5.28 | 讲解、辅助、复述、同题或无关正确不解除 | K5-T14/T16 事实保持 |
| K5.29 | 关系不明确保留阻塞 | K5-T16/T17 缺失或不适用绑定 |
| K5.30 | 有未解除阻塞禁止自动推进 | K5-T18 即使正向数量与等级满足 |
| K5.31 | 重新暴露追加新事实，不覆盖历史 | K5-T19 产生/验证历史不变 |
| K5.32 | 无新表、独立状态机、额外模型调用 | K5-T20 八表、修订、实际调用次数 |
| K5.33 | TR-04 最小守卫，TR-05 完整弱点及纠正 | K5-T19/T20 保留事实及阶段边界 |


##### K6（33 项）

关联 D5-T05～13/T16～21、D6-T09～20、D7-T16，实施 B.4/B.5。

| 条款 | 最终规则 | 验收追踪 |
| --- | --- | --- |
| K6.1 | 技术异常/不足/失权/耗尽分别处理 | K6-T01/T02/T03/T18 分类 |
| K6.2 | 不自动判定永久 | K6-T15 来源恢复不自动激活 |
| K6.3 | 无后台来源探测 | K6-T03/T15 HTTP 与调度差异 |
| K6.4 | 保留原链/显式恢复 | K6-T01 原链优先 |
| K6.5 | 无隐式 GENERAL | K6-T04 |
| K6.6 | 显式降级符合来源安全 | K6-T05 |
| K6.7 | 同意降级不等于授权 | K6-T05 原题不可访问拒绝 |
| K6.8 | 新题不评价旧答 | K6-T06 |
| K6.9 | 显式放弃合法阻断答卷 | K6-T07 |
| K6.10 | PENDING/ABANDONED 独立处置 | K6-T07/T14 持久状态 |
| K6.11 | 无新增 Turn 或 Task 暂停状态 | K6-T07/T18 枚举保持 |
| K6.12 | 放弃仍 ANSWERED | K6-T08 |
| K6.13 | 不创建虚假 Assessment Revision | K6-T09 revision 数量 |
| K6.14 | 保留原答及考察 | K6-T08 |
| K6.15 | 不增有效及正向证据 | K6-T09 |
| K6.16 | 不改 Mastery 不退额度 | K6-T08/T09 |
| K6.17 | 与跳点独立 | K6-T07/T17 位置及处理状态保持 |
| K6.18 | 用户显式发起 | K6-T07/T13 真实确认及幂等 |
| K6.19 | 放弃与恢复/提交互斥 | K6-T10/T11 |
| K6.20 | 拒绝旧执行迟到 | K6-T12 |
| K6.21 | 普通恢复不复活 | K6-T15 |
| K6.22 | 处置与业务版本原子 | K6-T14/T16 |
| K6.23 | 成果版本加一次 | K6-T16 |
| K6.24 | 后续来源/预算/额度 | K6-T17/T18 |
| K6.25 | 无新表/锁/补偿调度 | K6-T10/T14 现有 PG 锁事务 |
| K6.26 | TR-04 能力、TR-07 统计、TR-08 入口 | K6-T07/T09/T18 阶段追踪 |
| K6.27 | A.4 授权并修订唯一 training-execution Delta | A.4 Diff：指定文件与 Requirement |
| K6.28 | 原 Requirement 及全部 Scenario 保留 | A.4 原文逐行核对 |
| K6.29 | 追加放弃评估正式约束与 Scenario | A.4 Strict Validate；K6-T07/T10～16 |
| K6.30 | 仅尚未提交内容评价可放弃 | K6-T09/T10/T11；有效/无效评价已提交、续步未交付均拒绝放弃并走续步恢复 |
| K6.31 | 事务失败回滚保留评估义务 | K6-T14 真实事务回滚 |
| K6.32 | Proposal、Main Specs 及任务数量保持 | A.4 差异及 4/15 核对 |
| K6.33 | Design、Tasks、验收追踪同步 | A.4 Artifacts 一致性及完整编号 |


##### K7（15 项）

关联 D1-T02/T04/T07、D2-T04、D3-T11/T12、D5-T07/T08、D7-T19，实施 B.1～B.5（TR-05/07 对应后续）。

| 条款 | 最终规则 | 验收追踪 |
| --- | --- | --- |
| K7.1 | state_version 与 outcome_version 独立 | K7-T01/T02/T06 版本矩阵 |
| K7.2 | outcome 为报告相关事实版本 | K7-T03/T08/T09 |
| K7.3 | 正式受理 +1 | K7-T01 显式和 FREE_TEXT |
| K7.4 | 有效修订 +1 | K7-T02 与 Mastery 原子 |
| K7.5 | 无效修订 +1 | K7-T03 无有效计数 |
| K7.6 | 同原子事务只增一次 | K7-T02/T05 |
| K7.7 | 回滚不变 | K7-T04 |
| K7.8 | 模型失败/重试/幂等不变 | K7-T05 |
| K7.9 | 导航与单纯出题不变 | K7-T06 |
| K7.10 | 历史质疑不变 | K7-T07 |
| K7.11 | 纠正等报告成果变化递增 | K7-T02/T09/TR-05 |
| K7.12 | 单纯撤权不依赖递增 | K7-T08 |
| K7.13 | 报告一致性与来源独立 | K7-T08/TR-07 |
| K7.14 | 不重算历史版本 | K7-T09 |
| K7.15 | 核对报告事实及 Mapper | K7-T09 版本 CAS、固定报告范围 |


##### K8（13 项）

关联 D1-T07、D2-T04、D3-T04～05/T11/T13、D7-T07～08/T10，实施 B.1/B.2。

| 条款 | 最终规则 | 验收追踪 |
| --- | --- | --- |
| K8.1 | 新答卷版本化资格 | K8-T01 |
| K8.2 | 正常三资格保持 | K8-T01 15 矩阵仍适用 |
| K8.3 | 增加解析状态 | K8-T01～03 |
| K8.4 | 优先合法冻结资格 | K8-T01 |
| K8.5 | 仅真实历史还原 | K8-T02 |
| K8.6 | 无辅助事件不直接独立 | K8-T03 |
| K8.7 | 无法还原 LEGACY_UNKNOWN | K8-T03 |
| K8.8 | 未知可评价无有效掌握依据 | K8-T04 |
| K8.9 | 不自动改旧评估/Mastery | K8-T05 |
| K8.10 | 不批量补写或覆盖 answer_snapshot | K8-T05 |
| K8.11 | 新非法严格拒绝 | K8-T06 |
| K8.12 | 合法新题补独立验证 | K8-T04/T05 |
| K8.13 | B.1 解析 B.2 有效守卫 | K8-T01～06 |

#### K 系列明确命名验收场景（后续工程测试）

以下 65 项为 K3～K8 指定测试，K1/K2 的新增预算与跨天等要求已在逐条矩阵中列出。场景编号与条款编号用途不同。

| K3 场景 | 最小验收 |
| --- | --- |
| K3-T01 | 旧计划默认普通 |
| K3-T02 | 新协议缺失属性结构异常 |
| K3-T03 | 跨版本属性改变不重置计量 |
| K3-T04 | 已确认计划拒绝原地修改 |
| K3-T05 | 新旧协议与数据库新库/升级兼容 |

| K4 场景 | 最小验收 |
| --- | --- |
| K4-T01 | 合法候选绑定 |
| K4-T02 | 伪造候选拒绝 |
| K4-T03 | 歧义澄清无写入 |
| K4-T04 | 跨账号/任务目标拒绝 |
| K4-T05 | 目标绑定及版本竞争 |
| K4-T06 | 质疑冻结 Revision |
| K4-T07 | 目标不能绕过业务守卫 |

| K5 场景 | 最小验收 |
| --- | --- |
| K5-T01 | 普通点全条件允许推进 |
| K5-T02 | 重点一条正向禁止推进 |
| K5-T03 | 同题重答不能重复满足 |
| K5-T04 | 辅助正确不能替代 |
| K5-T05 | 后续负向不能被历史正确掩盖 |
| K5-T06 | 硬限不自动掌握 |
| K5-T07 | 跳过导航不改 Mastery |
| K5-T08 | 末点完成不等于任务完成 |
| K5-T09 | 无不支持报告执行 |
| K5-T10 | 失效候选不启动完成流程 |
| K5-T11 | 有效 INCORRECT、UNKNOWN 必须产生阻塞，缺必需事实拒绝或按有限修复 |
| K5-T12 | 部分正确区分核心遗漏/实质误区与非核心遗漏 |
| K5-T13 | 无效评价及技术失败不新增阻塞、不解除已有阻塞 |
| K5-T14 | 讲解及辅助正确不能解除，复述/同题重复亦拒绝解除 |
| K5-T15 | 针对性新题冻结合法目标，有效独立正确并满足全部条件后解除 |
| K5-T16 | 无关问题正确不能解除原阻塞，关系未知保留 |
| K5-T17 | 伪造、跨知识点、未冻结、失效修订引用拒绝解除 |
| K5-T18 | 正向证据充足但仍有阻塞禁止自动推进 |
| K5-T19 | 后续重新暴露错误追加新阻塞，历史产生/解除事实不变 |
| K5-T20 | 阻塞产生及验证事实与评价、适用 Mastery/续步/版本原子提交，失败回滚 |

| K6 场景 | 最小验收 |
| --- | --- |
| K6-T01 | 瞬时失败合法恢复 |
| K6-T02 | 资料不足不造负向评价 |
| K6-T03 | 撤权后拒绝受限调用 |
| K6-T04 | 无隐式 GENERAL |
| K6-T05 | 显式降级不复用失权原题 |
| K6-T06 | 禁止新题评价旧答 |
| K6-T07 | 合法放弃解除答卷阻塞 |
| K6-T08 | 保留原答与考察 |
| K6-T09 | 不生成修订或更新 Mastery |
| K6-T10 | 放弃与恢复互斥 |
| K6-T11 | 放弃与评价提交并发保护；有效或无效内容评价已提交、反馈/追问未交付时拒绝放弃，按已评估续步恢复 |
| K6-T12 | 拒绝放弃后迟到写回 |
| K6-T13 | 重复放弃幂等 |
| K6-T14 | 回滚维持评估义务 |
| K6-T15 | 来源恢复不自动激活 |
| K6-T16 | 成果版本只增一次 |
| K6-T17 | 后续训练来源及额度守卫 |
| K6-T18 | Task 耗尽可退出、不得新增模型调用 |

| K7 场景 | 最小验收 |
| --- | --- |
| K7-T01 | 正式受理只增一次 |
| K7-T02 | 有效评价和 Mastery 原子一次 |
| K7-T03 | 无效修订增版本不增有效次数 |
| K7-T04 | 回滚版本不变 |
| K7-T05 | 重试恢复幂等不重复增 |
| K7-T06 | 单纯追问生成不增 |
| K7-T07 | 历史质疑不增 |
| K7-T08 | 撤权独立保护 |
| K7-T09 | 旧版本兼容 |

| K8 场景 | 最小验收 |
| --- | --- |
| K8-T01 | 新快照正常解析 |
| K8-T02 | 旧事实可靠还原 |
| K8-T03 | 无法还原未知 |
| K8-T04 | 未知无新增有效依据 |
| K8-T05 | 历史评估及快照不变 |
| K8-T06 | 新非法不可降级兼容 |

### 12.12 Evaluation 与批次门禁

完整规划 116 保持 Planning 8、Question 12、Intent 20、Assessment 30、Decision 20、Mastery 12、Grounding 10、Report 4。TR-04 准备 70 条专项 Gold、评分口径、逐条确定性验证以及可复现的 Evaluation 执行能力。现有 Planning/Question 样本及 M1 验收保持。

| 分组 | 数量 | 建议主要分类 | TR-09 语义门槛 |
| --- | ---: | --- | --- |
| Intent | 20 | 显式操作、自由文本、UNKNOWN、提示、讲解、混合、歧义、非法动作 | ≥18/20 |
| Assessment | 30 | 正确及等价 6、部分及遗漏 5、错误及误区 5、UNKNOWN 3、INSUFFICIENT 3、辅助 3、答案展示复述 3、LOCAL 2 | ≥26/30 |
| Decision | 20 | 正确与推进 3、部分及追问 3、错误/UNKNOWN 3、难度/辅助 3、目标与硬上限 3、追问链/新题 2、非法/完成边界 3 | ≥17/20 |

硬约束通过率 100%，各维度独立。样本记录唯一 ID、协议/Prompt 版本、合法输入和 Gold 可接受意图/评价/技术要点、错误认知、合法后续动作及必要依据；模型建议与 Java applied 分开评分；允许语义等价。LOCAL 样本同时检查引用实际注入资格与语义支持。按 §9.7～9.9 区分确定性代码测试、Gold、真实语义评估；不得因拒答或剔除失败样本改变分母。B.5 准备 JSONL、评分口径、离线结构和确定性校验、可复现执行入口、版本与摘要，现有 20 样本不得静默修改。真实模型及最终 116 条冻结、评分、语义门槛由 TR-09 单独授权；本阶段不宣称真实质量通过。

| 批次 | 实施范围及依据 | 最小充分验证与开启条件 |
| --- | --- | --- |
| A.2/A.3/A.4 | Design 同步及工程契约整改，K1～K8 补充裁决闭合，K6 正式 Delta 修订完成 | Strict Validate、完整 diff、140 D/135 K 条款及 15 Checklist、65 指定场景；实施需独立授权 |
| B.1 | D2、D7、D8、K4 可信目标、K8 资格解析、K7 正式受理成果版本 | 依 A.4 门禁及单独授权；Intent/候选目标及混合、PG T1/T2、正式计量、辅助/历史资格、成果版本、幂等/取消/竞争/旧题；内部或测试装配 |
| B.2 | D1/D3、K8 未知资格、K5 独立正向证据/阻塞候选及产生/验证事实协议和 Checkpoint、K7 修订/普通 Mastery 同事务 | 依 B.1；15 正常组合和未知额外守卫、K5-T11～14/T17/T20、严格结构、真实 PG 修订及回滚/迟到/版本、HTTP Stub；与 B.3 共享已冻结题目目标协议，内部或测试装配不得绕过阻塞 |
| B.3 | D4/D7、K3 重点属性/兼容 Migration、K4 真正动作、K5 针对性新题/验证目标冻结、阻塞解除及自动推进、完成候选、K7 计划/处理成果版本 | 依 B.1/B.2 冻结的阻塞/验证协议；新旧库/协议、身份、动作矩阵、正向证据和新题绑定/K5-T15～20、导航、重答、质疑、E2E-04/07 Stub；内部或测试装配 |
| B.4 | D6、K6 来源保护、显式降级及真实阻断事实、K5 掌握阻塞内容和验证目标实际来源依赖 | 依 B.1～B.3；真实 PG/HTTP Stub、实际注入和授权、失权竞态、降级/不足/失败、账本及共享回归；阻塞和验证目标读取/注入/诊断不得泄露，内部或测试装配 |
| B.5 | D5/K2、K6 放弃及恢复互斥、K7 处置版本、70 Gold、D8 支持矩阵 | 依 B.1～B.4 及已经完成的 K6 正式 Delta 修订；真实 PG 竞争、取消、重启、跨天、耗尽、仅一次处置/交付、所有 M1 ANSWERED 守卫回归、70 样本确定性校验；所有必要处理器、合法后继、来源守卫及恢复出口闭合方具备生产开放资格 |
| C | 完整阶段差异、适用独立审查、整改与回归及人工验收 | 全部必需场景有实际证据，Finding 关闭或人工裁决，Spec 一致、Strict Validate，经授权记录架构及阶段交付、勾选 4.1。M2 FULL Review 留 5.2，Main Specs 同步和 Change 归档仍受 G4 约束 |

各批单独授权，局部验证不得替代整体必需验收；B.1～B.5 未获授权，4.1 未勾选。A.4 最终同步 140 D 与 135 K 条款，K1～K8 工程契约关闭、K6 Delta 正式修订完成；设计具备实施准备条件，实际 Apply 仍须单独人工授权。全部工程测试及真实语义验收留适用后续阶段。

## 13. TR-05B · Task 5.1 实施细则（2026-12-28，人工确认）

TR-05A 已关闭。沿用 §7、§12 和正式 Delta，原始 L1/L2 逐条追溯 UNVERIFIED。以下为本轮实施范围。

### 13.1 K1～K6 契约结论

本节编号属于 TR-05A.2，TR-04 的 K5 阻塞守卫、K7 成果版本和 K8 答题资格继续适用。

| 契约 | 状态 | 实施结论 |
| --- | --- | --- |
| K1 掌握重建 | CLOSED | 普通评价沿用 Assessing 增量更新。历史纠正从干净的剩余有效依据重新综合判断。模型判断等级及理由，Java 校验资格、身份、依据和业务边界。全部失效时由 Java 直接恢复 UNASSESSED。 |
| K2 依赖定位 | CLOSED | 区分内容来源、评价内容、派生成果和阻塞验证关系。仅消费旧等级时重建派生成果。技术结论受影响时核验内容评价，排除无法确认的依据。旧记录无法证明隔离时扩大核查范围。 |
| K3 薄弱点 | CLOSED | Java 分配点内稳定的 weaknessKey，校验可信引用、重复及迁移。保留首次发现和历史变更，按有效证据重算当前投影。讲解可使弱点进入 UNVERIFIED，K5 阻塞仍须独立新题验证。 |
| K4 历史质疑 | D01-A | 复用原受理回执和有限执行机制。专用处理路径允许 TRAINING、COMPLETED，核查固定目标并记录结果。已被替代的目标禁止覆盖新修订。 |
| K5 失效与替代 | CLOSED | 合法替代复用现有追加 SQL。纯失效增加专用 CAS 写入，保留修订数量并清空有效指针。多点重建和修订切换在同一事务提交。 |
| K6 训练事实保护 | D02-B | 保留完成事实、处理状态、训练位置、原答资格、正式考察、额度及已有待处理答卷。受影响摘要失效，旧报告随成果版本变化过时。 |

#### 关键执行边界

- **重判与预算**。剩余有效依据需要重新判断等级时调用模型。允许在完整输入和预算满足时合并核查与综合判断。禁用等级平均、固定升降及直接沿用最新历史等级。沿用 Assessing 单请求 12,000 Tokens 上限、输出预留 2,048 和逻辑链最多 4 次 Chat。失败、取消或预算不足时保留原成果，实际消耗照常记账。
- **核查结果**。确认旧评价无效时，有合法替代则追加替代，否则直接失效。质疑不成立或无法可靠核查时记录结果，原评价及成果版本保持。技术失败沿既有恢复机制处理。同请求复用结果，竞争纠正须核验目标和版本。
- **有效证据**。仅当前有效、独立且正确的修订可形成独立正向证据。辅助正确不能单独证明独立掌握。答案曝光、INSUFFICIENT 和 LEGACY_UNKNOWN 不贡献有效掌握。来源撤权独立于评价有效性。
- **弱点与阻塞**。OPEN 经针对性讲解进入 UNVERIFIED，有效独立验证后进入 RESOLVED。有效自主纠正可直接解决弱点，验证失败或再次暴露回到 OPEN。只要存在 ACTIVE 阻塞，自动推进仍受限。
- **历史冻结目标**。保留原题和冻结绑定。合法目标因后续纠正失效时，排除其解除资格，仍可可靠评价的原答继续处理。伪造、越权和非法绑定继续拒绝。
- **原子提交**。事务外核查和计算，短事务复核归属、目标修订、全部依赖、来源、状态及成果版本、执行代次、期限和取消状态。修订、受影响成果、摘要及续步处置、版本和处理结果一起提交。成功纠正只增加一次成果版本，任一写入失败整体回滚。



### 13.2 人工裁决

D01-A 显式处理。保留 §12.6 原受理回执，独立命令绑定原回执、Turn、Revision，核验目标仍有效及唯一处理资格。复用既有执行、重试、取消和预算。核查结果记录于处理执行，禁止自动启动或重定向。公开交互归 TR-08。

D02-B 续步承接。仅能确定性证明原来源、目标、实际依赖、位置、裁决条件、期限和预算仍合法时，以可信承接事实绑定新成果版本。保留原裁决、原链期限、账本、恢复次数，拒绝旧代次写回。无法证明或受影响时同事务置 SUPERSEDED，终态保持。禁止重新生成裁决或仅改版本。保留待答题及待评价答卷的合法恢复关系。

### 13.3 实施批次与验收

| 批次 | 修改范围与复用 | 完成条件 |
| --- | --- | --- |
| B.1 完整 Mastery 与 Weakness | 扩展 Assessment 候选、Assessing、Outcome、Checkpoint、Mastery 持久化及讲解交付。沿用可信短引用、原资格和阻塞验证。 | 普通评价、掌握、弱点及版本一致提交。弱点生命周期和实际依赖可追踪。通过 ET-01～06 及 ET-14 的依赖记录验证。 |
| B.2 历史纠正与原子重建 | 依赖 B.1，执行已确认的 D01-A、D02-B。扩展历史处理动作、Worker、PendingQueue、Retry、预算及专用 Checkpoint。补齐 Turn、Mastery、Task 的纠正写入。 | TRAINING 和 COMPLETED 均能合法纠正。直接失效、替代及跨点重建完整闭合，竞争和失败无部分成果。通过 ET-07～29。 |
| B.3 Mastery Gold 与专项联验 | 依赖 B.2。扩展 TrainingGoldTests，复用既有 90 条样本及 PostgreSQL、HTTP Stub 测试装配。 | 新增 12 条 Mastery Gold，累计 102 条。通过 ET-30 和受影响路径定向回归。 |

B.1～B.3 连续实施，完成后集中独立审查。Task 5.2 承接 M2 FULL Review 与集中回归。默认按影响范围验证。

#### 工程验收追踪

| 场景 | 重点 | 契约 |
| --- | --- | --- |
| ET-01～02 | 普通等级、独立与辅助资格、曝光及历史未知 | K1 |
| ET-03～06 | 稳定身份、去重、讲解、自主纠正、验证失败和再次暴露 | K3 |
| ET-07～10 | 质疑处理、原题答保护、替代、纯失效及全部失效 | K1、K4、K5、K6 |
| ET-11～13 | 产生或验证修订失效、冻结目标合法性 | K2、K3、K5、K6 |
| ET-14～17 | 旧等级与内容依赖、跨点、未知依赖、换版及移除点 | K1、K2、K5、K6 |
| ET-18～22 | COMPLETED、正式考察、成果版本、旧报告过时及迟到 | K1、K4、K5、K6 |
| ET-23～26 | 幂等、目标竞争、取消、迟到写回及多点回滚 | K1、K2、K4、K5、K6 |
| ET-27～29 | 待答和待评估保护、续步承接、LOCAL 来源、预算与恢复 | K1、K2、K4、K6 |
| ET-30 | Mastery 12 条离线校验 | K1、K3 |

沿用八表和版本化 JSONB。TR-06 负责完整上下文及摘要生成，TR-07 负责报告统计和更新，TR-08 负责公开交互。TR-09 完成 116 条样本冻结和真实语义验收。硬约束要求 100% 通过，Mastery 合理率至少 85%，12 条等权样本至少通过 11 条。
