# RET-02 Rerank 与 Evidence 预算敏感性

在 BASELINE-01B 同一发布快照、十道 MySQL 题上执行。[18 组汇总](summary.md)和[180 条逐题 JSON](results.json)保留完整重排顺序、候选及证据 ID、区间覆盖、预算与语义草案。Recall 按题宏平均，CEC 统计必要区间全部覆盖的题数。Evidence 数是生产 ContextBuilder 的离线选入数量，完整请求另走生产单轮 Prompt 的预算检查。

## RET-02A 重排

每题将按生产 RRF K=60 复现并与 RET-01 核对过的 Fusion Top 20 正文交给生产 RerankService 和 DashScope 适配器。首题验收通过后顺序执行剩余九题。每题完整返回 20 条，按该结果离线取 Final 5、10、15、20。所有配置维持 4,000 估算 Token 和 16,000 字符的 Evidence 限额。

**Rerank 改善了 RRF，但四个 Final 深度下的 Context Gold Recall 均低于 VECTOR。** Final 5 时，Rerank、VECTOR、RRF 分别为 **20.83%、32.00%、7.00%**，Context CEC 均为 0/10。Rerank 相对 RRF 改善了 MYSQL-01、03、06，MYSQL-10 从 20% 降至 0%。相对 VECTOR，Rerank 的 MYSQL-03 提高 25 个百分点，MYSQL-01、04、09、10 下降。加深 Final 让三种策略保留更多 Gold 区间，三种策略的 Context Recall 均维持原水平。

百炼北京 qwen3-rerank 实际成功 **10/10 次**，无重试，首题 1,523 ms，单次 204–1,523 ms，累计 4,542 ms。公开费率为 ¥0.50/百万输入 Token。预检估算 189,710 Token，约 **¥0.094855**。估算对每个问题–候选对使用项目的码点估算器，包含重复查询及 20% 余量。生产适配器只返回排序结果，实际计费 Token 和账单尚未取得。 [百炼模型定价](https://help.aliyun.com/zh/model-studio/qwen3-rerank)

## RET-02B 预算

固定每种策略的 Final 20，Evidence 预算按 4,000、6,000、8,000 估算 Token 复算，字符限制保持 16,000。

| 策略 | Context Gold Recall（4k → 6k → 8k） | Context CEC（4k → 6k → 8k） |
| --- | --- | --- |
| VECTOR | 32.00% → 32.00% → 42.33% | 0 → 0 → 1/10 |
| HYBRID_RRF | 7.00% → 14.50% → 35.33% | 0 → 0 → 2/10 |
| HYBRID_RERANK | 20.83% → 25.33% → 38.67% | 0 → 1 → 2/10 |

8,000 预算增加了区间覆盖。VECTOR 取得最高宏平均 Recall，RRF 和 Rerank 各完整覆盖两题（MYSQL-03、07），VECTOR 完整覆盖 MYSQL-07。6,000 未改善 VECTOR 的完整区间覆盖。到 8,000，MYSQL-02、05、08 的三种策略仍无任何完整 Gold 区间。

解除字符限制做离线诊断，180 条中没有一条改变 Evidence 选入，原字符上限下最大 6,662 个 Java 字符。所有组装结果均通过生产 rag-answer-v1 请求预算检查，包含系统约定、问题、Evidence、消息开销及 1,024 输出预留，估算为 **4,572–9,781 / 12,000**。本次检验使用空 History 和空 Memory，使用本地 Token 估算口径，真实发送和回答待验证。

## 逐题变化

数字为 Context Gold Recall 百分比，按 **Final 5 / 4k → Final 20 / 8k** 记。中间深度和预算见逐题 JSON。

| 题 | VECTOR | RRF | Rerank | 主要观察 |
| --- | --- | --- | --- | --- |
| MYSQL-01 | 67 → 67 | 0 → 0 | 33 → 33 | 两路并集仅部分覆盖隔离区间，VECTOR 更早选入事务定义及 ACID。 |
| MYSQL-02 | 0 → 0 | 0 → 0 | 0 → 0 | 两路并集仅完整覆盖 3/6，融合剩 1/6。还需解决已召回证据的排序和预算问题。 |
| MYSQL-03 | 50 → 50 | 0 → 100 | 75 → 100 | 重排在 4k 提前引入 ACID 原文，6k 已覆盖四项原文区间。 |
| MYSQL-04 | 50 → 50 | 0 → 50 | 0 → 50 | 两路并集仍缺默认 RR 读类型区间尾部。 |
| MYSQL-05 | 0 → 0 | 0 → 0 | 0 → 0 | 固定区间在三种 Top 20 都齐备。到 8k 仍未完整选入，RET-01 的等价语义证据仅在匹配上下文时继承。 |
| MYSQL-06 | 50 → 50 | 0 → 50 | 50 → 50 | 重排在 4k 提前保留可见性正式规则，另一固定区间在并集中仍有缺口。 |
| MYSQL-07 | 50 → 100 | 50 → 100 | 50 → 100 | 8k 下三种策略均装入两个完整区间。 |
| MYSQL-08 | 0 → 0 | 0 → 0 | 0 → 0 | 索引范围锁区间缺于初召回池，另一个完整区间存在于候选但未入 Context。 |
| MYSQL-09 | 33 → 67 | 0 → 33 | 0 → 33 | 三个区间在三种 Top 20 都齐备，VECTOR 最先装入更完整的锁证据。 |
| MYSQL-10 | 20 → 40 | 20 → 20 | 0 → 20 | 初召回缺一个长事务区间，另有一个在融合中变为部分覆盖。重排未能在 4k 保留完整的实测阻塞链区间。 |

初召回待补齐的题为 **MYSQL-01、02、04、06、08、10**。其中 MYSQL-02、10 另有融合截断损失。MYSQL-05、09 更适合在同池内继续核对证据顺序及组装。

## 建议与验证

优先对 **VECTOR / Final 5 / 4k** 做真实回答验证，并将 **VECTOR / Final 20 / 8k** 作为预算对照。前者在当前预算下覆盖领先且没有额外 Rerank 调用。后者提高约 10.33 个百分点，主要收益来自 MYSQL-07、09、10，平均 Evidence 估算 Token 从 3,763 增至 7,709。Rerank 在 MYSQL-03 有值得保留的对照收益，整体结果不足以支持默认启用。生产配置留待回答质量和代表性样本复验后决定。

语义草案沿用 31 项必要事实。相同证据集合继承 RET-01 草案，扩展集合可沿用已有完整证据。对已审阅的 Gold 区间与事实映射，完整选入充分区间时记作完整。其余变化集合上无法确认的事实保留待审，语义草案均未经独立人工确认，汇总中的已确认草案项数应结合待审项数阅读。未生成回答或评分。

在仓库根目录使用原始候选归档及已保存的本机 Rerank 结果执行以下命令，可全程离线复算。线上模式仅在本批授权内执行过，复算使用 offline 模式。

```powershell
mvn -o '-Dp3.ret02=offline' '-Dp3.ret01=true' '-Dtest=P3Ret02Tests,P3Ret01Tests,P3BaselineRunnerTests,RrfFusionTests,RerankTests,RerankServiceTests,ContextBuilderTests,AnswerGeneratorTests' test
python evaluation/p3-ret-02/summarize.py
```

81 项定向测试通过，包含 Spotless 和 RET-01 基线对齐检查。未执行全量回归、Embedding、Chat、索引重建或生产配置变更。RET-02 复算代码已在 ab606dc 提交。实验报告、汇总和逐题结果留在工作区待审核。
