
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
| ANSWERED | 原始答案已经接受，待评估 |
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
| TRAINING + ANSWERED | 评估执行或待重试；不得覆盖已接受答案 |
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

Assessing 一次 Chat 合并语义评估、掌握建议、后续动作；必要时第二次 Chat 生成追问/讲解，独立意图按需。不是把每个确定性业务步骤变成模型调用。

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
| 答案接受 | 原始答案及 ANSWERED（自由文本先保存执行输入） |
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

普通点目标 1～3，重点点目标 2～5，默认硬上限 8。正式答案受理事务按稳定 point_key 检查并计量，原始自由文本须先持久化，在合法识别并受理为正式答案时计量。按显式请求身份幂等追加正数轮次或 Task 资源，校验归属、状态和业务版本。达到点上限停止自动出题，用户可明确追加或合法结束该点。报告生成仍受预算守卫，确定性 DEGRADED 报告由 TR-07 交付。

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
| Intent | 当前题目/位置、用户原始自然语言、允许动作 | ANSWER 或讲解、导航、计划调整、澄清等意图，目标及理由；不虚构置信度，不直接破坏状态 |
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

该示例不是最终 Schema。L2.7 后 assessment 持久化协议应包含 correctPoints、missingPoints、incorrectPoints、previous/assessedLevel、弱点变化及有效性；Java 从真实状态补充 previousLevel，记录 proposed/applied 差异。用户显式按钮直接由 Java 路由；普通自由回答可合并意图和评估，必要时独立 Intent；非 ANSWER 省略评估。自由输入先持久化，只有确认答题才落原答。混合意图以明确用户操作优先，无法裁决则澄清。评估和掌握提交遵循 Checkpoint 原子边界。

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
| NOT_ASSESSED | 非有效评估交互 |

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

用户水平、TargetDepth 与 TrainingDifficulty 使用不同语义和类型。目标深度为模块期望的内容深度；D1～D4 表示题目从基础概念、原理机制、场景应用至综合分析的挑战度，不机械映射。首题先用合法显式初始难度；自适应时用当前点合法推荐难度。§4.5 已确认普通点目标 1～3 次、重点点 2～5 次及默认硬上限 8；模块优先级仅为 TR-04 的分类输入之一，重点点精确分类由 TR-04 落实。本轮不增加点优先级字段，HIGH 不自动将全部模块点设为重点。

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
