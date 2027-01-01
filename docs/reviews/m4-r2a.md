# M4-R2A · 独立 FULL 复审

2027-01-01 · add-knowledge-training · feature/p6-knowledge-training · Task 8.1、8.2 只读复审。里程碑涉及权限、异步状态和跨端投影。基线与 HEAD 均为 `d15e336d699c0939604f6869d5c1f5b1a892889a`。依据 [TR-08B](../../openspec/changes/add-knowledge-training/tasks.md)、[Design](../../openspec/changes/add-knowledge-training/design.md) §8、§12 及三个 Delta，复用 [R1](m4-r1-diag.md) 和 [FIX-01](m4-fix-01.md) 的原始证据。

## 候选一致性 · PASS

git status、diff、ls-files 核对 31 个未暂存修改和 16 个新增，暂存及删除均为空。排除 Tasks、规划稿及审查文档。按 UTF-8 路径字节排序拼接路径、NUL、原始文件 SHA-256 二进制摘要。清单 `target/m4r2-manifest.txt`，汇总 `4981f823719f08702d404b86aed9d98d87b36e603dbc723cee7fea647187dc97`。比对 `target/m4r1-manifest.txt`，45 项相同，差异限以下两个文件。

## M4-F01 · P2 CLOSED

TrainingApiErrors 第 15～39 行通过 HIGHEST_PRECEDENCE 优先处理 TrainingTaskController 的资源缺失和业务拒绝。全局处理器仍承接其他异常。TrainingPersistenceTests 第 13785 行起先注册全局 Advice，核对请求 ID、40400 和 40921。复核 `target/m4fix01-http.log` 中真实应用跨账号、跨任务拒绝 404、过期 40920、完成后答题 40926、知识库 40401 和参数 40000。前端 training.ts 仅对网络、协议及 500 的有键提交提供重发，`target/m4fix01-browser2.log` 支持旧页面冲突反馈。503 映射另有直接调用证据。

TrainingPersistenceTests 第 203～234 行按执行 ID 限制新增 ASSISTANCE，先核实 FREE_TEXT，失败后比较完整执行、序号 8、正式答卷 9 和冻结辅助序号 3/5/7。第 5924 行起核对 INELIGIBLE、PAUSED、版本、执行及原答，再验证取消及幂等恢复。两处均保留业务守卫，定向结果见 `target/m4fix01-targeted.log`。

## 累计差异

- 复查路由、控制器、命令、DTO、查询与 Mapper。主体由认证提取，列表按 owner 过滤，目标点按任务及计划快照解析，受理重放优先于现态校验。复训在锁内创建独立草稿，REUSE_PLAN 记录原输入与来源依赖，历史读取校验双指纹。
- 检查授权、首题续步、动态出题、讲解、评估、重试与报告维护。GENERAL 授权绑定稳定点，LOCAL 派生依赖继续复核。报告更新校验旧成果版本和生成时间，导出重新读取。调用预算增加模型、模板标识及耗时，Trace 使用字段白名单。
- 核对工作台、计划、列表、详情、历史、报告及 Markdown。轮询按任务和版本过滤，切换时取消请求，草稿冲突保留编辑，报告复制与导出共用服务端投影。需实测失权、纠正后跨页展示、动态交互及恢复，见 R2B。
- 原始 L1/L2 逐条追溯 UNVERIFIED。以下为 [R2B](m4-r2b.md) 联验后补充的独立审查结论。

## M4-R2-F01 · P2 阻塞 · 降级报告无法渲染

模型连续两次返回非法报告，TrainingReportingNode 第 146～162 行交付 DEGRADED 并保留统计。TrainingQueryService 第 782～806 行只投影实际存在的字段。Chrome 读取 `content={summary:…}`，维护动作包含 SUPPLEMENT_REPORT。frontend/src/training.ts 把三个数组声明为必填，TrainingReport.vue 第 174～180 行读取缺失数组的 length。首次进入及直接刷新均只见导航栏，控制台报 TypeError。证据 `target/m4r2-degraded{,2,3}.log`，补充接口返回 202，统计保持一致，完整报告恢复可见。

违反 training-assessment「固定统计与报告」「当前报告的三种更新」及 UI-T19，阻断 AC-16、18 和 REL-14 的产品恢复路径。建议按质量区分报告数据形状，降级时保留摘要、统计、导出及补充动作。复验直接进入、刷新、补充失败和成功及完整报告。

## M4-R2-F02 · P2 阻塞 · 历史评价缺少执行详情入口

正常答题后提前结束并补充报告，历史评价的 executionId 为 null。TrainingQueryService 第 607～625、700～719 行仅按执行结果 events 序号关联执行。TrainingHistory 将题目、回答及评价由 Turn 独立合并，答题执行未进入上述映射。TrainingHistory.vue 第 53 行依赖 executionId 展示入口，TrainingStatus.vue 只提供当前或最近执行。此时最新执行为 SUPPLEMENT_REPORT，评价卡片没有入口。直接查询同一答题执行的 Trace 可获取 ASSESSING 调用、建议及实际动作。见 `target/m4r2-trace.log`，LOCAL 的 `m4r2-local4.log` 同样缺少该关联。

违反 training-execution「诊断与消耗」、Design §8.6 与 AC-19。建议以已授权的 Turn、实际交付执行和修订事实关联，覆盖重试、纠正及失权，避免把旧修订指向当前执行。复验后续操作、刷新、历史分页及跨账号拒绝。
