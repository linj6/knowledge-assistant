# P6 M4 知识训练 API 与工作台工程验收

2027-01-01，人工认可 M4-R3 独立验收，授权 M4-CLOSEOUT。**工程验收 PASS，Evaluation OFFLINE PASS。** 三项 P2 均已关闭，阻塞 Finding 和必需验证缺口均为 0。Task 8.1、8.2 正式关闭，进度 12/15，G1～G3 APPROVED，G4 NOT STARTED。

## 交付与候选

仓库 `linj6/knowledge-assistant`，分支 `feature/p6-knowledge-training`，基线 `d15e336d699c0939604f6869d5c1f5b1a892889a`。验收依据为 [Tasks](../../openspec/changes/add-knowledge-training/tasks.md)、[Design](../../openspec/changes/add-knowledge-training/design.md) §8、§12 及知识训练、执行、评估三个 Delta。前置阶段见 [M3](p6-m3-acceptance.md) 和 [TR-07](p6-tr07-acceptance.md)。

TR-08A 完成规划并经人工确认。TR-08B 按 B1～B5 交付同源 `/api/v1/training/tasks` 和 Vue 工作台。账号归属由服务端认证确定，写请求受 Session、CSRF、幂等键和状态版本约束。任务支持列表筛选、计划编辑和确认、异步交互、暂停恢复、历史复核、报告维护、复制与 Markdown 导出。复训以授权计划创建独立草稿，删除限无活跃执行的已完成或已取消任务。

LOCAL 资料不足时按稳定知识点显式授权使用 GENERAL，保留任务声明来源和实际来源。检索故障独立提示。历史、证据、反馈、Trace、报告和导出重新核验访问权。工作台按任务及执行状态轮询，切换任务时取消旧请求。沿用已有迁移和依赖，生产默认 `assistant.training.dynamic-enabled=false`。

按 UTF-8 Git 相对路径字节升序拼接路径、NUL、各文件原始字节的 SHA-256 二进制摘要，再计算 SHA-256。范围为相对基线的 Java、Mapper、Vue、TypeScript、样式与测试，排除交接、归档、审查文档和既存规划稿。指纹基于验收工作区原始字节，Git 索引按仓库换行规则核对。

| 阶段 | 工程文件与 SHA-256 | 裁决 |
| --- | --- | --- |
| TR-08B、M4-R1、RECOVERY、DIAG | 47 项，`cece2d4cd300f60600c310eaa6a8baf0f43802c9533ec7d89b360ac83dfd38b7` | 两轮回归失败，确认 M4-F01 |
| FIX-01、M4-R2 | 47 项，`4981f823719f08702d404b86aed9d98d87b36e603dbc723cee7fea647187dc97` | 集中回归通过，M4-F01 关闭，新增两项阻塞 |
| FIX-02、M4-R3、M4-CLOSEOUT | 48 项，`e00f21b6f4559773dc9318340397c445af60620b3eee9533a4754930b01ccc3b` | 32 项修改、16 项新增，增量复审通过，收尾复算一致 |

TR-08B 交接值 `4e292d531068706ba009075f36e19153057317955656bc9666c6ce6f8b660014` 使用忽略 ASCII 大小写的排序键。DIAG 复算确认两种排序的 47 份内容逐项相同。FIX-01 仅修改错误处理器及持久化测试。FIX-02 相对 R2 修改 6 项并首次纳入 TrainingExecutionMapper.java，其余 41 项一致。

## 原始失败与恢复

以下日志路径以本地 `target/` 为根。历史结果按各自候选保留。RECOVERY 过程依据回归日志及 [M4-R1-DIAG](../reviews/m4-r1-diag.md) 汇总。

- TR-08B 的 `tr08-product.log` 7 项中 1 项 HTTP 预期 200 实得 409。 `tr08-product2.log` 8 项中 1 项 LOCAL 预期资料不足实得检索失败。 `tr08-local.log` 缺 TrainingMasteryRepository 导致编译失败，`tr08-local2.log`、`tr08-local3.log` 各 4 项中 1 项分别因 INELIGIBLE、NODE_FAILED 超时。后续 `tr08-local4.log` 4 项、`tr08-effects.log` 28 项、`tr08-final.log` 30 项通过，重叠用例按场景复用。前端类型检查、构建和浏览器桩验证通过。
- M4-R1 的 `m4r1-verify.log` 共 1,296 项，2 失败、3 错误、12 跳过。RECOVERY 的 `m4r1-verify2.log` 共 1,296 项，1 失败、5 错误、12 跳过。均止于 Surefire。首轮 XML 被覆盖，第二轮原始报告保存在 `m4r1-diag-original/`。
- 两轮重复失败为暂停后恢复断言仍期待旧异常，以及 HINT 和 COMPLETE_ANSWER 夹具禁止整个 events 键，冲突于已持久化的 FREE_TEXT。首轮另有模型配置空字符串与 null 的差异，及 DEADLINE 夹具两次取时违反期限约束。第二轮另有 SAME、DURING 两项 JDBC BindException，以及 LOCAL 规划切换至文档 B 后 draftB 得到 NODE_FAILED。
- DIAG 中 `m4r1-diag.log` 单项 LOCAL 规划通过，参数筛选 `m4r1-diag2.log` 选中 0 项，改用 JUnit Platform 原始调用 ID 后 SAME、DURING、DEADLINE 3 项通过，见 `m4r1-diag3.log`。连接占用来源及首次 LOCAL 规划节点原始异常仍为 UNVERIFIED。
- **M4-F01**。全局 Advice 先匹配导致跨账号、跨任务和过期提交返回 500，浏览器错误提示重发。 [FIX-01](../reviews/m4-fix-01.md) 提升训练专用 Advice 优先级，明确 404、409 等业务拒绝。暂停断言改为核验 INELIGIBLE、原答和状态，辅助夹具仅阻断目标交付，核对回滚及序号。初次排版检查失败后 `m4fix01-targeted.log` 15 项通过。解决重复 Mapper 与旧静态入口问题后，真实 HTTP 和浏览器复验通过。 [R2A](../reviews/m4-r2a.md) 独立关闭该项。

## R2 集中回归与产品联验

[R2B](../reviews/m4-r2b.md) 在 FIX-01 候选执行一次 `mvn -o -DskipFrontend verify`，`m4r2-verify.log` 记录 BUILD SUCCESS。Surefire 131 份 XML 共 1,296 项，0 失败、0 错误、12 跳过，训练持久化 377 项全部通过。Failsafe 16 份测试 XML 共 66 项全部通过，零跳过。复用 R1 前端类型检查及构建。三轮 Surefire 的跳过数均为 12，R2 跳过项为 ChunkingComparisonTests、LiveEvaluationRunnerTests、P3Ctx01Tests、P3Ctx02Tests、P3Query02ATests、P3Query02Tests、P3Ret01Tests、P3Ret02Tests、P3Ret03Tests、ChunkingBaselineTests、MemoryV2EmbeddingExperimentTests、StudySynthesisTests。

Chrome 联验使用真实 Spring Boot、Session、CSRF、隔离 PostgreSQL、Redis、Elasticsearch IK 和本地模型桩。仅在隔离进程启用动态训练。覆盖 GENERAL 正常结束、提前结束和复训，LOCAL 检索与回查、授权降级、失权后的内容隐藏，讲解与新题验证、历史纠正、报告重算、位置往返、暂停恢复及进程重启。重启测试将隔离执行的运行期限调至过去，保留总期限与执行 ID，代次从 1 增至 2。429 和超时均只自动重试一次，手动恢复后各保留一份答卷和一条评价。

保留旧静态资源、缺 BM25 索引、Embedding 连接失败、讲解桩匹配及草稿提示等待失败记录。排除夹具问题后复验通过。非法追问注入触发的 GENERATING_FOLLOW_UP 节点失败经局部重试恢复，原评价保留。 [R2C 验收矩阵](../reviews/m4-r2c.md) 记录 AC-01～20、REL-01～16、E2E-01～08、UI-T01～20，产品验收因以下两项失败。

## FIX-02 与 R3 独立关闭

- **M4-R2-F01**。降级报告仅含摘要，页面读取缺失数组的 length 导致空白。 [FIX-02](../reviews/m4-fix-02.md) 将分析数组改为可选并保护渲染。Chrome 首次进入、刷新、直接访问、导出均通过，补充失败保留原报告，成功后固定统计和成果版本一致。D3 重新生成及补充复用原统计，纠正后按有效成果重算，失败保留旧报告与过时标记。
- **M4-R2-F02**。历史评价缺失交付执行 ID，后续操作后无法打开对应 Trace。新增按账号和任务约束的历史执行查询，以轮次、修订及实际交付标记关联。续步继承原执行，复核替代区分新旧修订，纯失效保留原关联。分页、重试、刷新、跨账号 404 及 LOCAL 失权复验通过。
- `m4fix02-tests.log` 首轮 36 项，33 通过、3 错误，零断言失败及跳过。显式恢复前三组缺少 TrainingQueryService 注册。补齐夹具并增加引用和撤权断言后，`m4fix02-local.log` 21 项全部通过，含显式恢复 12 组、来源守卫 4 组、报告撤权 5 组。首轮逐项 XML 被复测覆盖，重叠用例不累加。
- FIX-02 前端类型检查、构建及 Spotless 通过。保留 `m4fix02-degrade.log` 会话切换超时和 `m4fix02-retry.log` 非法评估失败。独立会话及恢复复验见 `m4fix02-foreign.log`、`m4fix02-retry2.log`、`m4fix02-replace.log`。
- [M4-R3](../reviews/m4-r3.md) 核查增量、调用链、测试断言、静态产物、日志及复测 XML，关闭两项阻塞。最终候选复用 R2 未受影响的集中回归和浏览器证据，报告与历史诊断采用 FIX-02 定向结果。最终候选未重新执行完整 verify。

## 验收边界

Evaluation OFFLINE 沿用 R2 TrainingGoldTests 通过证据，R3 核对 8 份 JSONL 摘要和 116 个唯一 ID。原始 L1/L2 逐条追溯、历史连接占用来源及首次 LOCAL 规划 NODE_FAILED 根因保留 UNVERIFIED。LOCAL 定向复测、R2 集中回归和完整浏览器链路均通过，历史异常作为已知限制。

M4-CLOSEOUT 仅核对候选、归档、文档、Tasks、OpenSpec 严格校验及 Git 收尾。未重跑 Maven verify、前端构建、浏览器或 Evaluation。未调用真实模型或外部 MCP。TR-09 待单独授权，承接样本冻结、语义质量、真实训练、性能成本及上下文对照。TR-10 承接 M5、最终工程回归、FULL Review 和 G4 准备。Change 保持进行中。
