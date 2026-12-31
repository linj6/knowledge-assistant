# P6 M3 上下文管理与 Grounding 工程验收

2026-12-31，用户正式认可 F10/F11 联合关闭复核结论，授权 Task 6.1、6.2 收尾、阶段归档、提交及功能分支推送。**M3 工程验收 PASS，Evaluation OFFLINE PASS。** F01～F11 及首轮评估可靠性验证缺口均已关闭。

## 验收范围与候选

仓库 `linj6/knowledge-assistant`，分支 `feature/p6-knowledge-training`。依据 [Design](../../openspec/changes/add-knowledge-training/design.md) 和 [Tasks](../../openspec/changes/add-knowledge-training/tasks.md) 验收 TR-06。Task 6.1 承接 AC-08/09/11/20、REL-07、E2E-02/03/06。Task 6.2 覆盖 M3 FULL Review、集中回归、删除兼容性及 Memory 回归。

- M3 Base `dbe67e917b250b2d1f66f764b0d7600c80f7c01c`，最终验收 Candidate `fcefb756481d6ae001b14e4df0115760c0b96a99`。两者间完整差异为 39 个文件，+3303/-221。用 `git diff --stat dbe67e917b250b2d1f66f764b0d7600c80f7c01c fcefb756481d6ae001b14e4df0115760c0b96a99` 可复核逐文件范围。
- 工程范围为 25 个 Training 生产 Java 文件、1 个 Task Mapper XML、6 份训练 Prompt、4 个测试文件、P6 Gold 清单及 Grounding JSONL。另含 Tasks 交接记录。按 Git 相对路径的 UTF-8 字节升序，逐项拼接路径、NUL 和文件原始字节的 SHA-256 二进制摘要，再计算汇总 SHA-256。
- 38 个工程路径汇总为 `20f53fc78db7f519572821a68f9a681db10ce30a63aced45f4122dc1a7ecf292`。收尾只更新 Tasks、阶段归档及索引。用户规划稿 `docs/tr-05a.2-planning-review.md` 留在实施工作树。

## 交付结论

- **稳定历史与上下文**。TrainingHistory 按交互序号合并历史，按有效修订、实际目标和来源筛选可消费内容。TrainingContextBuilder 组装节点输入，Intent 保留最小输入。正式评估限定当前点，保留原答和有效成果，掌握依据仍由合法评价产生。
- **Context Compaction**。在稳定前缀上压缩，复用前检查摘要水位、评价依赖和来源。纠正沿用事务内失效机制，撤权后排除受限内容。同一逻辑链至多尝试一次压缩，保留核心调用额度，调用和写回沿用 Worker、Checkpoint 与预算账本。
- **Evidence 与 Grounding**。LOCAL 记录匹配、实际注入、调用级引用和派生依赖，支持按题目、评价修订或讲解回查。陈述级引用限于实际注入的证据，兼容既有单组引用。补查保留必要证据，按完整请求预算筛选。删除和受理共用 PostgreSQL 锁，换版、撤权及恢复路径复核来源。
- **Memory V2**。只读召回，实际 Embedding 纳入调用控制。发送前复核核心来源和所选历史，未发送的预占按账本释放。启用条目查询故障经资格复核后可降级，取消、失权及预算约束继续生效。

## 独立审查与关闭证据

下表按提交顺序列出验收链。日志路径默认相对实施工作树，标注“审查”的日志位于独立工作树 `knowledge-assistant-m3-review`。各轮选择器、环境和交接记录见 Tasks。

| 阶段与候选 | 审查结果 |
| --- | --- |
| TR-06B · `6ae149ce0dc10e5fa4069f1cc1e3a5a7ed59fcfe` | FULL Review 为 FAIL。F01 为 P1，F02～F07 为 P2。审查 `target/m3-dependency.log` 中 33 项有 29 项通过、4 项历史依赖场景超时错误。 |
| M3-FIX-01 · `27f6646bfff99e5bb155c0d26325ddac7935eb26` | 增量复审关闭 F01～F04、F06、F07。F05 仍有多候选反例，新增 F08、F09，首轮评估可靠性待补证。工程门禁 FAIL。审查 `target/m3-rereview.log` 的上下文及 Gold 6 项通过。 |
| M3-FIX-02 · `ba3d32608fd13c4d32f9fd28e8e6d4f528267d58` | 最终增量复审关闭 F05、F08、F09 和可靠性缺口。独立复现 F10，工程门禁 FAIL。审查 `target/m3-final-scope.log:74` 保留原始失败。 |
| M3-FIX-03 · `4e2669a4396014faadc945d8c2a5d99e92ea5be0` | F10 实施修复，纠正验证发现 F11。直接复核第二轮的失败见 `target/m3-fix03-history.log:74`。 |
| M3-FIX-04 · `fcefb756481d6ae001b14e4df0115760c0b96a99` | 联合复核完整增量 4 文件、+293/-3，核对生产调用、实际请求、冻结目标和成果写回。F10、F11 关闭，前九项及可靠性证据继续适用，工程门禁 PASS。 |

| Finding | 问题、整改及关闭依据 |
| --- | --- |
| F01 · CLOSED | Memory 发送前可能沿用已失权的来源。发送守卫复核核心来源与选中历史，首题撤权零发送，未发送预占释放。 |
| F02 · CLOSED | 评估可能混入无关反馈和跨点摘要。统一历史筛选，混合摘要无法拆分时排除，复验当前点输入及纠正后的历史。 |
| F03 · CLOSED | 实际消费的历史修订和旧计划来源可能漏记。按注入内容继承修订及来源，复验 CARRY、MASTERY、LAST_CHAT、LOCAL_REVOKED 和跨点纠正后的出题。 |
| F04 · CLOSED | 新版 LOCAL 出题陈述引用校验不足。按原文核对评估要点、误区及参考解释的引用，验证非法引用拒绝及旧协议兼容。 |
| F05 · CLOSED | 可选上下文挤占必要证据，补查又提前截断候选。先保留必要证据，再逐片检查去重候选。八片已满时跳过超预算的 1200 字符新片，选用 3 字符新片。首片可用、全部超限、LOCAL_CROWDED、单片边界及最终引用和依赖均已核验。 |
| F06 · CLOSED | Memory 故障降级范围过宽。限定启用条目查询故障，复核资格后降级。首题测试区分存储故障、取消、失权和额度不足。 |
| F07 · CLOSED | 跨点讲解可能按执行绑定轮次归属。按冻结业务目标和计划版本恢复历史，换版、重启后核对实际目标及来源。 |
| F08 · CLOSED | 动态出题按稳定点直接复用语义已变化的历史。基准、Evidence 与验证目标共用语义和来源筛选。六个导航场景及 LOCAL_CHANGED 核对实际请求、冻结目标和依赖。 |
| F09 · CLOSED | 显式讲解漏记直接消费的评价修订。合并目标、续步及相关历史的实际依赖，按身份去重。纠正后正文、引用回查、后续注入及增量摘要均排除失效派生内容。 |
| F10 · CLOSED | 先过滤历史来源会遗漏有效解除事实。按完整有效历史计算阻塞状态，再筛选 ACTIVE 目标。撤销第二轮独有资料后，新题请求与冻结目标均为空，第三轮原答成功评估。纠正首轮并使第二轮失效后，仅绑定替代修订的新阻塞。 |
| F11 · CLOSED | 复核时将本轮解除误作先前事实。查询闭区间上界改为题目交互序号减一。确认、替代、失效均核对原答、幂等、成果版本、掌握和依赖。真正重复绑定仍在 Chat 前以 INELIGIBLE 拒绝。 |

## 回归与证据复用

定向批次使用 Java 21、Maven 3.9.16、Testcontainers PostgreSQL 和本地 HTTP Stub，按实际影响选取集成、单元及离线校验。各轮只在其适用范围内去重，后续复测覆盖早期同场景记录，跨轮数字不累加。

| 批次 | 结果与本地证据 |
| --- | --- |
| TR-06B 集中定向回归 | `target/tr06-target.log` 120 项，含 82 项 PostgreSQL 集成及 38 项单元和离线校验。增量 `target/tr06-final.log` 32 项，含 Memory 14 项、检索超时 16 项。两批零失败、零错误、零跳过，去重 151 项。 |
| M3-FIX-01 | `target/m3-fix-e.log` 92 项，含 49 项 PostgreSQL 集成。f 批通过 28 项，参数区间未入选，g 批补跑完整参数组，35 项中 34 项通过。h、i 批复验后去重 155 项均有通过记录，零跳过。 |
| M3-FIX-02 | `target/m3-fix02-h.log` 43 项，`target/m3-fix02-i.log` 12 项，合计 55 项通过。覆盖 F05、F08、F09 及八个 Worker 故障场景。 |
| M3-FIX-03 | `target/m3-fix03-b.log` 23 项，`target/m3-fix03-c.log` 7 项，合计 30 项通过。覆盖撤权、纠正、跨版导航及动态续步。 |
| M3-FIX-04 | `target/m3-fix04-b.log` 9 项，`target/m3-fix04-c.log` 15 项，合计 24 项通过。复跑 F10 撤权和纠正路径，验证历史复核、辅助资格、依赖及恢复。 |

M3-FIX-02～04 的最终批次均为零失败、零错误、零跳过。JUnit 定向选择器见 `target/M3Fix02i.java`、`target/M3Fix03c.java`、`target/M3Fix04c.java`。最终候选核对了 Spotless、Git 差异检查和 OpenSpec Strict Validate。

删除兼容性复用 [M2 集中回归](p6-m2-acceptance.md) 的 `target/m2-verify-final2.log`，包括 IngestionPipelineIT、ConversationApiTests 和 StudyTaskPersistenceTests。M3 差异集中于 Training，新增影响由 LOCAL 受理与删除共锁、依赖提交、撤权和恢复集成场景覆盖。沿用 [TR-04](p6-tr04-acceptance.md)、[TR-05](p6-tr05-acceptance.md) 及 M1、M2 中仍适用的交互、取消、预算、换代与恢复证据。

### 原始失败与补证

- TR-06B 初期修正 Lambda 捕获、装配参数、回滚断言及 Memory Stub 维度。保留 `target/tr06-compile*.log`、`tr06-first.log`、`tr06-second.log`、`tr06-focus.log`、`tr06-memory.log`。中间复验 `tr06-mem2.log` 36 项通过。
- M3-FIX-01 的 a 系列至 d 批保留格式、首题装配、摘要快照和分资源账本断言修正。M3-FIX-02 的 a 至 g 批保留编译、测试数据、代理装配、账本及续步撤权错误码修正。M3-FIX-03 首轮 `target/m3-fix03-a.log` 有 1 失败、1 错误。M3-FIX-04 首轮 `target/m3-fix04-a.log:443` 有 1 失败，断言漏计原答受理时成果版本递增，修正后验证拒绝路径没有额外成果写入。
- **LOCAL_FOLLOW_UP_FORGED 验证缺口 CLOSED**。首次失败发生在首轮评估，Turn 为 ANSWERED，日志未见当次 Chat 发送，尚未进入伪造追问分支。原始记录 `target/m3-fix-g.log:1355`，实施侧 h、i 批单项及连跑通过，审查 `target/m3-rereview-forged.log` 三次独立诊断通过。首次失败根因仍未确定。
- 八个确定性故障场景覆盖取消、资格失效、期限和预算耗尽、预占前撤权、节点拒绝与异常及结算失去资格。验证原答保留、无虚假成果、终态不再领取、旧代次不能写回、未决消耗转未知、恢复继承固定期限且只提交一次评价和掌握。诊断记录执行状态、步骤、错误码、代次、期限及账本。

## 离线验收与阶段边界

[Gold 清单](../../evaluation/p6/README.md) 七份 JSONL 摘要一致。Planning 8、Questioning 12、Intent 20、Assessment 30、Decision 20、Mastery 12、Grounding 10，合计 **112 个唯一 ID**。离线结构及 Java 硬性规则校验通过，最终候选沿用 M3-FIX-02 证据。

Grounding 真实语义支持率、AI 质量指标、真实性能与成本及最终 116 条冻结留待 TR-09。原始 L1/L2 逐条追溯仍为 UNVERIFIED。M3 未执行最终完整 Maven verify、在线模型或 MCP。收尾复用已验收证据，仅检查文档、Git 和正式规格一致性。

Task 6.1、6.2 正式关闭，OpenSpec 进度 **9/15**，G1～G3 APPROVED，G4 NOT STARTED，`dynamic-enabled=false`。**READY FOR TR-07 YES**，待独立授权。
