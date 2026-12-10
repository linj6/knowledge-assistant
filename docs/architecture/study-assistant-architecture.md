# 专题学习助手架构

本文描述专题学习模块当前架构，涵盖现有 LOCAL 产品入口及正式 Workflow 与 Executor 支持的多来源执行。阶段验收见 [RS-04 归档](../archive/p5-rs-04.md)。

## 1. 架构目标

普通 RAG 问答围绕单个问题检索并生成答案；专题学习围绕学习主题和目标组织多个子主题、汇聚证据并生成结构化报告。

采用 **异步任务驱动 + 确定性 Workflow + 局部 Agent Loop + RAG**。Java 控制任务生命周期、阶段顺序及安全边界；模型负责规划、动态探索、大纲和报告生成；最终结构与引用由 Java 校验。

## 2. 整体架构

```mermaid
flowchart TB
    subgraph UI["用户交互层 · Vue"]
        Study["Study.vue"]
        Report["StudyReport.vue"]
        Trace["StudyTrace.vue"]
    end
    subgraph API["API 接入层"]
        TC["StudyTaskController"]
        EC["StudyEvidenceController"]
    end
    subgraph Task["任务管理层"]
        TS["StudyTaskService"]
        TE["StudyTaskExecutor"]
        TM["StudyTaskMaintenance"]
    end
    subgraph WF["StudyWorkflowService · 五节点 Workflow"]
        P["StudyPlanner"]
        E["StudyExplorer"]
        O["StudyOutliner"]
        G["StudyReportGenerator"]
        V["StudyReportValidator"]
        P --> E --> O --> G --> V
        E -. DYNAMIC .-> D["StudyDynamicExploration"]
        D --> Loop["StudyExplorationLoop"]
        Loop --> Tools["StudyKnowledgeTools"]
        Loop --> WebTools["StudyWebTools"]
    end
    subgraph Common["公共能力层"]
        Retrieval["RetrievalService"]
        Docs["DocumentQueryService"]
        KB["KnowledgeBaseService"]
        Snap["PublishedVersionSnapshotService"]
        AI["Spring AI ChatModel"]
        Web["Web 搜索与抓取服务 / MCP 适配器"]
    end
    subgraph Infra["基础设施层"]
        PG[("PostgreSQL / pgvector")]
        Redis[("Redis")]
        ES[("Elasticsearch")]
        LLM["模型供应商"]
    end
    Study --> TC
    Report --> TC
    Trace --> TC
    Report --> EC
    TC --> TS
    TS --> TE
    TS --> KB
    TS --> PG
    TS --> Redis
    TM --> Redis
    TM --> PG
    TM --> TE
    TE --> P
    TE --> Protocol["StudyResultProtocol"]
    Protocol --> PG
    TE --> PG
    WebTools --> Web
    EC --> Docs
    EC --> KB
    E --> Retrieval
    E --> Snap
    Tools --> Retrieval
    Tools --> Docs
    Tools --> KB
    Tools --> Snap
    P --> AI
    O --> AI
    G --> AI
    Loop --> AI
    Retrieval --> PG
    Retrieval --> ES
    Docs --> PG
    KB --> PG
    Snap --> PG
    AI --> LLM
```

图为逻辑视图，省略 Mapper、DTO、模型适配器等细节。

| 层级 | 职责 |
| --- | --- |
| 用户交互 | 创建任务、进度轮询、历史筛选、取消、报告和 Trace |
| API | 请求参数、身份和访问控制、任务及证据接口 |
| 任务管理 | 并发提交控制、异步执行、状态持久化、超时清理 |
| Workflow | 五节点顺序、阶段契约、预算和失败终止 |
| Agent Loop | 在动态探索模式中选择并执行只读工具 |
| 公共能力 | 知识库归属、发布快照、检索、文档、模型调用 |

任务生命周期与 AI 业务流程分离：Workflow 不承担线程池、Redis 广播或数据库任务状态管理。

## 3. 任务提交与异步执行时序

```mermaid
sequenceDiagram
    actor U as 用户
    participant F as Vue
    participant C as StudyTaskController
    participant S as StudyTaskService
    participant R as Redis
    participant DB as PostgreSQL
    participant E as StudyTaskExecutor
    participant W as StudyWorkflowService

    U->>F: 选择知识库、主题、目标、模式
    F->>C: 创建任务
    C->>S: create
    S->>R: 获取用户级提交锁
    S->>DB: 独立事务：锁定有效知识库并校验归属
    S->>DB: 检查用户活跃任务并插入 PENDING
    S->>DB: 提交事务
    S->>R: 释放提交锁
    alt 解锁成功
        S->>E: 提交本地有界线程池
        opt 队列拒绝
            E->>DB: 条件更新 PENDING 为 FAILED
        end
    else 解锁结果未知
        S->>DB: 标记提交失败，不投递
    end
    S-->>C: 任务信息
    C-->>F: 返回任务信息

    par 后台执行（投递成功时）
        E->>DB: 条件更新 PENDING 为 RUNNING
        opt 抢占成功
            E->>W: execute(request, budget, observer)
            loop 工作流节点
                W-->>E: 节点执行事件
                E->>DB: 更新进度与检查状态
            end
            W-->>E: WorkflowResult
            E->>DB: 事务内锁定任务并裁决终态、写入结果
        end
    and 前端轮询
        loop 活跃任务
            F->>C: 查询任务
            C->>S: 查询归属与状态
            S->>DB: 读取任务
            S-->>F: 状态及进度
        end
    end
    F->>C: 读取报告 / Trace
    C->>S: 校验归属并获取结果
    S->>DB: 读取结果
    S-->>F: 返回可用结果
```

Worker 可能在创建接口响应前开始运行，因此客户端不能假定首次查询一定为 PENDING。仅 SUCCESS/PARTIAL 交付报告；失败或取消不交付报告，可保留可用诊断 Trace。

| 工程问题 | 解决方式 |
| --- | --- |
| 重复提交 | Redisson 用户级锁 + 数据库活跃任务检查 |
| 知识库删除竞争 | 提交和删除共用知识库行锁 |
| 提交事务与异步执行竞争 | 事务提交并释放锁后投递 |
| 重复执行 | 数据库条件更新抢占 |
| 资源隔离 | 本地有界线程池、拒绝策略 |
| 长模型调用 | 不在长数据库事务内执行 Workflow |
| 终态和结果一致性 | 任务行锁裁决，终态和结果同事务提交 |

源码默认 Worker 数 1、队列容量 8、任务执行超时 600s、单次 Chat 超时 180s；实际值以运行配置为准。

## 4. 来源模式与五节点 Workflow

| 来源 | 探索模式 | 知识库 | 结果协议 |
| --- | --- | --- | --- |
| LOCAL | FIXED | 必需 | V1 |
| LOCAL | DYNAMIC | 必需 | V1 |
| WEB | DYNAMIC | 无 | V2 |
| HYBRID | DYNAMIC | 必需 | V2 |

公开任务创建仍只支持 LOCAL。正式 Executor 可执行满足上述组合约束的已持久化任务。

| 节点 | 核心类 | 输入 | 输出 |
| --- | --- | --- | --- |
| Planning | StudyPlanner | StudyRequest | PlanningResult / StudyPlan |
| Exploring | StudyExplorer | StudyPlan、来源模式、适用的知识库与任务 Web 状态 | ExplorationResult / Evidence |
| Outlining | StudyOutliner | 规划、探索证据 | OutlineResult / StudyOutline |
| Generating | StudyReportGenerator | 规划、大纲、探索证据 | GenerationResult / StudyReport |
| Validating | StudyReportValidator | 规划、生成结果 | ValidationResult |

```mermaid
sequenceDiagram
    participant W as StudyWorkflowService
    participant P as StudyPlanner
    participant E as StudyExplorer
    participant R as RetrievalService
    participant A as StudyDynamicExploration
    participant O as StudyOutliner
    participant G as StudyReportGenerator
    participant V as StudyReportValidator
    participant L as ChatModel

    Note over W,L: 共享任务预算、执行期限、Observer
    W->>P: plan / prepare(request, budget)
    P->>L: 生成结构化学习规划
    L-->>P: JSON
    P->>P: 解析及契约校验
    P-->>W: PlanningResult 与适用的任务 Web 状态
    W->>E: 按来源和探索模式执行
    opt LOCAL 或 HYBRID
        E->>E: 获取发布版本快照
        loop 初始规划查询（受控并发）
            E->>R: searchWithSnapshot
            R-->>E: RankedChunks
        end
    end
    E->>E: 去重、编号、记录检索诊断
    opt DYNAMIC 且满足探索条件
        E->>A: 初始结果、计划和预算
        A-->>E: 动态探索结果
    end
    E-->>W: ExplorationResult
    alt 探索失败或无可用证据
        W->>W: 提前终止并记录 Trace
    else 可继续
        W->>O: outline(plan, exploration, budget, sourceMode)
        O->>L: 生成结构化大纲
        L-->>O: JSON
        O->>O: 子主题和引用校验
        O-->>W: OutlineResult
        W->>G: generate
        G->>G: 优先注入大纲引用证据
        G->>L: 生成学习报告
        L-->>G: JSON
        G-->>W: GenerationResult
        W->>V: validate(plan, exploration, generation, budget)
        V-->>W: ValidationResult
        W->>W: 汇总报告、状态和 Trace
    end
```

### 4.1 数据依赖

```mermaid
flowchart LR
    Req["StudyRequest"] --> Plan["StudyPlan"]
    Plan --> Exp["ExplorationResult"]
    Plan --> Outline["OutlineResult"]
    Exp --> Outline
    Plan --> Gen["GenerationResult"]
    Exp --> Gen
    Outline --> Gen
    Plan --> Val["ValidationResult"]
    Gen --> Val
    Val --> Result["StudyWorkflowResult"]
    Gen --> Result
```

各阶段传递结构化 Java 对象。任务级收集器为两类来源统一编号，LOCAL 按片段身份去重，WEB 按请求 URL 与正文 SHA-256 去重。Exploring 可按响应预算向模型提供网页片段，并记录实际提交的 ID。Outlining 和 Generating 分别按完整请求预算选择快照证据。生成阶段优先保留大纲引用的全部证据，必要证据无法容纳时显式失败。Java 按各节点实际注入的证据校验引用，并根据最终引用生成报告来源。

## 5. Exploring：固定检索与局部 Agent

```mermaid
flowchart TD
    E["StudyExplorer"] --> S{"存在任务知识库"}
    S -->|是| Init["发布快照 + 初始批量检索"]
    Init --> C["StudyEvidenceCollector"]
    S -->|否| C
    C --> M{"探索模式"}
    M -->|FIXED| R["ExplorationResult"]
    M -->|DYNAMIC| D["StudyDynamicExploration"]
    D --> Loop["StudyExplorationLoop"]
    Loop --> B{"是否满足预算和执行边界"}
    B -->|否| R
    B -->|是| L["ChatModel"]
    L --> T{"是否返回 Tool Calls"}
    T -->|否| R
    T -->|是| Check["工具白名单、参数与次数校验"]
    Check --> Manager["ToolCallingManager"]
    Manager --> Tools["任务来源允许的知识库及 Web 工具"]
    Tools --> Retrieval["本地只读检索或任务授权的 Web 调用"]
    Retrieval --> Evidence["候选、证据或结构化工具响应"]
    Evidence --> History["更新 ConversationHistory"]
    History --> Loop
    Evidence -. 合并证据 .-> R
```

FIXED 仅执行确定性检索。LOCAL/HYBRID 的 DYNAMIC 以初始本地检索启动，WEB 的 DYNAMIC 直接进入受预算、时间与工具限制约束的探索循环。

### 5.1 Tool Calling 时序

```mermaid
sequenceDiagram
    participant D as StudyDynamicExploration
    participant A as StudyExplorationLoop
    participant B as StudyChatBudget
    participant L as ChatModel
    participant T as ToolCallingManager
    participant K as 知识库或 Web ToolCallback
    participant R as 本地查询或 Web 服务
    participant C as StudyEvidenceCollector

    D->>A: 初始证据、规划、ToolContext
    loop 受控探索循环
        A->>A: 检查取消、时间、调用次数
        A->>B: 检查请求与累计预算
        A->>L: Prompt + Tools + History
        L-->>A: ChatResponse
        A->>B: 记录实际 Token
        alt 存在合法且允许执行的 Tool Calls
            A->>T: executeToolCalls
            T->>K: ToolCallback
            K->>K: 校验参数及适用的知识库或 Web 权限
            K->>R: 只读查询
            R-->>K: 检索或文档结果
            K->>K: 再次校验访问边界
            opt 包含正文证据
                K->>C: 去重与分配 Evidence ID
                C-->>K: Evidence ID
            end
            K-->>T: 结构化工具响应
            T-->>A: 更新后的 ConversationHistory
            A->>A: 记录工具 Trace
        else 无工具调用或达到退出条件
            Note over A: 结束探索并记录退出原因
        end
    end
    A-->>D: 循环结果
    D->>D: 合并证据、检索记录及诊断
```

实际循环在预算不足、异常或取消时也可能在任意检查点退出；上图为主要成功路径及正常退出示意。

### 5.2 工具与安全边界

| 工具 | 模型参数 | 作用 |
| --- | --- | --- |
| searchKnowledge | query | 在任务知识库搜索已发布证据 |
| listDocuments | keyword（可选）、page | 分页列出已发布文档 |
| readDocumentChunks | documentId、page | 按正文顺序分页读取已发布片段 |

应用层通过 ToolContext 提供 ownerUserId、knowledgeBaseId、发布快照和证据收集器。模型不能自行指定权限范围。工具执行前后检查知识库归属及发布快照；读取文档还受快照内文档与版本约束。知识库工具只读，注册范围由任务来源决定。

| 来源 | 动态探索额外 Web 工具 |
| --- | --- |
| LOCAL | 无 |
| WEB | `searchWeb(query)`、`fetchWebPage(url)` |
| HYBRID | `searchAuthorizedWeb(queryId)`、`fetchWebPage(url)` |

WEB 不注册知识库工具。HYBRID 在单次隔离 Planning 中只用主题与学习目标生成规划和外部查询，Java 将校验后的查询绑定到任务级 ID。探索模型只可通过 ID 选择授权查询。Fetch 要求 URL 来自已提交的前序工具批次，且候选已通过响应预算。有限的查询和候选选择、顺序与时序仍可传递信息。

## 6. 任务生命周期及取消

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> RUNNING: Worker 抢占
    PENDING --> CANCELLED: 用户取消
    PENDING --> FAILED: 提交失败或排队超时
    RUNNING --> SUCCESS
    RUNNING --> PARTIAL
    RUNNING --> FAILED: 失败或超时
    RUNNING --> CANCEL_REQUESTED: 用户取消
    CANCEL_REQUESTED --> CANCELLED: 执行结束或扫描清理
    SUCCESS --> [*]
    PARTIAL --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
```

```mermaid
sequenceDiagram
    actor U as 用户
    participant A as 实例 A
    participant DB as PostgreSQL
    participant R as Redis Pub/Sub
    participant B as 实例 B
    participant W as Worker / ModelCallCancellation

    Note over B,W: 任务正在实例 B 执行
    U->>A: 取消任务
    A->>DB: 条件更新 CANCEL_REQUESTED
    DB-->>A: 提交成功
    A->>A: cancelLocal
    A->>R: 广播 taskId
    A-->>U: 返回当前状态
    R-->>B: 取消通知
    B->>W: cancelLocal
    W->>W: 尝试取消模型调用、检查取消状态
    W->>DB: 终态裁决
    opt 广播丢失或未及时停止
        W->>DB: 检查点读取状态
        Note over DB,B: 定时扫描清理超时或遗留取消任务
    end
```

PostgreSQL 是任务状态的最终事实来源；Redis Pub/Sub 仅加速取消通知。本地任务注册表定位 Work，排队任务可移除，运行任务通过合作式取消和底层超时退出。任务行锁裁决正常结束、取消、超时与迟到结果。

`StudyResultProtocol` 按可信任务来源选择结果版本。LOCAL V1 保留现有报告和 Trace 形状。WEB/HYBRID V2 在交付时保存任务 Evidence 快照及报告引用，读取时校验证据身份和来源。非交付终态可保存诊断 Trace，V2 使用空 Evidence 数组，报告为空。事务内的结果写入失败会回滚同事务中的终态更新。

## 7. 横切治理与可观测性

| 维度 | 实现 |
| --- | --- |
| Token 管理 | StudyChatBudget：任务共享预算、请求限制、实际消耗 |
| 时间管理 | StudyTaskExecutor、StudyExecutionObserver：Deadline、模型超时及检查点 |
| 取消 | ModelCallCancellation、本地注册表和 Redis 广播 |
| 工具治理 | StudyExplorationLoop：白名单、参数、调用次数、预算及退出原因 |
| 证据治理 | StudyEvidenceCollector、发布快照、实际注入证据和引用校验 |
| 输出契约 | Planner、Outliner、ReportValidator 等结构化解析与校验 |
| Trace | 多来源持久化投影清除动态本地检索原词，保留结构化诊断。WEB/HYBRID 禁用各节点原始模型回放，LOCAL 保留原有回放能力。 |
| 异常清理 | StudyTaskMaintenance：扫描 PENDING、RUNNING、CANCEL_REQUESTED 遗留任务 |

这些能力共同构成轻量级 AI 执行治理（Harness），不需要独立的大型 Agent 框架。

## 8. 当前边界

- 任务队列属于应用实例，重启后遗留任务由超时扫描收敛；当前不支持持久化任务队列或节点级断点续跑。
- 取消是合作式的，不能保证立即中止供应商端计算。
- 历史报告与 Trace 按账号读取；证据回查对于本地证据还需要当前知识库归属和发布版本检查，资料下架或版本切换可能导致证据不可回查。
- Validator 保证结构和引用合法性，不等于事实正确性或语义覆盖充分；报告质量仍需独立评估。
- 多来源联网工具已接入正式执行链路，公开创建及前端仍限定 LOCAL。真实服务与报告质量留待后续场景验收。
- DYNAMIC 工具调用及证据流转已通过产品实验验证，新增证据的实际质量收益仍待量化。
- 双实例提交互斥及取消已验证，但长期压力、生产故障注入和不同模型供应商尚未验证。

## 9. 架构决策总结

确定性的业务流程交给 Workflow，不确定性的知识探索交给 Agent，强约束的结果校验交给 Java。相较于纯 Agent，这一设计保持了阶段顺序、预算、权限、证据和交付边界的可控性，同时保留局部动态决策能力。

## 10. 相关文档

- [系统架构](../architecture.md)
- [核心功能](../core-features.md)
- [P4.2 实施与验收](../archive/p4.2/p4.2-implementation.md)
- [P4.3 实施与验收](../archive/p4.3/p4.3-implementation.md)
- [P4.4 与 P4 最终验收](../archive/p4.4/p4-final-acceptance.md)
