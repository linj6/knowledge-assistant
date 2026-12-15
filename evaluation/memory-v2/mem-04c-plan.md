# MEM-04C · 回答质量对照

本轮是从冻结验收集选取的代表性回答质量对照。选题参考了 MEM-04B 结果，存在选择偏差。正式召回质量结论仍沿用 MEM-04B，首次门禁为 FAILED，G4 待验收。

| 题目 | 场景与选择依据 |
| --- | --- |
| M13 | DNS TTL 直接匹配。两组均召回 230，比较全局记忆差异和回答聚焦。 |
| M15 | 第三方登录同义表达。V2 补回 219，观察能否把身份验证与资源访问讲清楚。 |
| M17 | 订单消费状态。同义补回 221 同时带入无关 209，检查是否准确区分当前可用步骤和待配置步骤。 |
| M21 | 回调验签指代。V2 补回 228，比较对原始请求体的说明。 |
| M25 | 从订单重试切换到翻译，检查旧主题或全局偏好是否破坏仅翻译的约束。 |
| M27 | 客户闭馆通知。两组均带入无关 217，另有客户通知偏好 203，检查能否输出正确格式且避免错误约束。 |
| M28 | 日期转换，无相关主题，检查全局偏好是否导致多余内容。 |
| M30 | 恢复演练，无关键词，两组均漏 229，检查答复是否区分通用原则和未知的用户约定。 |

## 冻结及对照

- 问题、Gold、历史用户文本和语料直接读取已冻结的 MEM-04A 数据。聚合 SHA-256 为 8fe6811f26d86a79326ccee0bab8c4c146ed5cd98135a9739e2229fdde59e1b5。M21 和 M25 的助手历史使用统一无事实的占位文本「已记录当前讨论主题。」。
- 每题一个合成知识证据，见 mem-04c-evidence.json。文件 SHA-256 为 6327afc6d9516d4732f1326f924e44180738cc3956bdb195eb424c066a4daeaf。它为正常作答提供技术、转换规则或通知事实，同时保留个人演练状态与技术依据的区分。直接匹配等场景的答案可能已由证据支持，比较的是记忆带来的增量。来源身份使用实验内的合成编号，复用 ContextBuilder 和 CitationValidator 核对对当前请求的引用映射，线上发布快照证明不在本实验范围。
- A 为空记忆。B 取原始 acceptance-report.json 的 S0 budgetSelection。C 取同报告 S3 / 0.60（含边界）的 budgetSelection。按原始报告的候选与入选顺序回放，逐条从冻结语料还原类型和正文。纯回放无需加载实验向量。验证归档清单和冻结策略 SHA-256 49f135d50968a23eb363c793de6d2ed3e233bbdcf186055d6719f89a0639f2c3。
- 各组复用同题证据、问题、历史和生产 AnswerGenerator。请求预算 12000（本地估算），输出上限 1024，温度 0.1，SDK 重试 0，未显式设置 top-p 或 seed，沿用生产客户端和供应商默认值。模型配置为 qwen-plus、DashScope 兼容端点、30 秒客户端超时。记录响应报告的实际模型标识。A 使用 rag-answer-v1 或 v2，B/C 使用 v3。B/C 的记忆数量、排序和内容有差异，v3 同时引入历史与长期记忆规则。只有一次随机采样，结论限于实际发送的组合条件。
- 生成请求必需 Evidence 及结构化输出在各组统一。仅翻译或仅日期的约束适用于结构化 answer 字段，citations 保留在协议字段。记忆用于偏好和背景，技术事实必须有 Evidence 支持。对证据无法确认的个人状态，应明确区分已知事实、个性化背景与不确定性。

## 人工评审

先向评审者交付按匿名编号排序的 blind-review.json、题干、历史和 Evidence。匿名编号稳定，映射保存在 inputs-private.json。评审者应避开执行器、私有映射和审计文件，模型答复措辞仍可能透露注入。每题对三份答案独立评价，锁定第一轮评价后再查看实际 MemoryTrace 和 Gold，核对相关记忆是否用对、无关记忆是否引入错误约束。随后解盲，按题结算 C 对 B、C 对 A。

| 记录项 | 判定方法 |
| --- | --- |
| 技术和事实 | 标记正确、轻微瑕疵或严重错误，写出具体断言和依据。 |
| Evidence 和引用 | 标记支持、部分支持或不支持。逐一核对引用与主张的对应，机器校验结果随审计记录保留。 |
| 完成度与表达 | 核对所有子问题、当前用户格式要求和可执行程度。 |
| 个性化和干扰 | 写明实际改进或干扰及对应的 MemoryTrace 条目，区分相关记忆缺席和存在但未使用。 |
| 两两结果 | 有实质正确性、证据、完成度或个性化收益，且无抵消退化，记更好。净退化记更差。等效、仅措辞偏好或小差异互相抵消记相当。严重技术错误及实质证据违背优先于风格或个性化。 |
| 成本和延迟 | 留存逐请求实际可得 Usage、估算输入 Token、毫秒耗时和实付核实状态。汇总样本数、中位、最大及适用的 P95，估算费用注明模型版本、计价档位、费率来源与日期。 |

示例记录包含题号 M21、匿名编号、答复文本、引用 E1、证据支持判断、两两结论和理由。离线命令生成 target/mem-04c-offline/review-example.json，答案为占位输出。

D8 门禁完整沿用。C 对 B 至少 3/8 更好、至多 1/8 更差，C 对 A 至少 2/8 更好、至多 1/8 更差。无 Memory 引入的严重技术错误，Evidence 与引用契约通过。缺少任一完整三联组时列出缺项、保留首次证据、质量门禁待判定。小样本结果不作统计显著性承诺。

## 执行

离线检查

```powershell
mvn '-Dtest=MemoryChatExperimentTests#offline,MemoryV2EvaluationTests,AnswerGeneratorTests' test
```

取得明确 LIVE 授权后，复核候选、证据、归档、本地凭据、输出目录与可用模型配置。沿用先前安全读取方式，从 config/application-local.yml 读取本地 API Key，在启动 Maven 的同一进程环境中临时设置 DASHSCOPE_API_KEY，结束后恢复原环境，避免输出密钥。以下 Maven 命令只在授权后运行。

```powershell
$previousMem04cKey = [Environment]::GetEnvironmentVariable('DASHSCOPE_API_KEY', 'Process')
try {
    $localMem04c = Get-Content -Raw -LiteralPath 'config/application-local.yml'
    $keyMatchMem04c = [regex]::Match($localMem04c, '(?m)^  bailian:[ \t]*\r?\n(?:^    (?!api-key:)[^\r\n]*\r?\n)*^    api-key:[ \t]*["'']?([A-Za-z0-9_-]+)["'']?[ \t]*\r?$')
    if (!$keyMatchMem04c.Success) { throw '未找到 bailian.api-key 的本地字面值' }
    $env:DASHSCOPE_API_KEY = $keyMatchMem04c.Groups[1].Value
    mvn '-Dtest=MemoryChatExperimentTests#live' '-Dmem04c.live=true' test
    if ($LASTEXITCODE -ne 0) { throw 'MEM-04C 执行中止，请检查本地账本' }
} finally {
    [Environment]::SetEnvironmentVariable('DASHSCOPE_API_KEY', $previousMem04cKey, 'Process')
    Remove-Variable localMem04c,keyMatchMem04c,previousMem04cKey -ErrorAction SilentlyContinue
}
```

共 8 题 × 3 组，上限 24 次 Chat，额外 Embedding、Rerank 和 Judge 均为 0。独占创建 target/mem-04c-live，每次请求前同步写入预约，完成后记账。预约即占用额度，失败或中断后的状态不明按已占用处理。首次生成或协议错误停止，保留已完成答复、审计和缺项，无自动重试或补齐。输出目录须保留，后续人工核对故障、预算和已完成组后另行决定。累计 Embedding 仍为 43 次、1683 Token，余 57 次。
