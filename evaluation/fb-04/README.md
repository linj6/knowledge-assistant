# FB-04A / FB-04B 检索补偿验证报告

FB-04A 在发布快照预检停止，FB-04B 尚未开始。两组均完成 0/10 道 LIVE 请求，查询 Embedding、生成、改写和文档向量化调用均为 0。当前证据不足以建议默认开启 Fallback。

## 预检

- 开始时，分支为 `feature/p4.5-retrieval-fallback`，HEAD 为 `c1ce3df2c3df0d3531b883346b44336ffb345ca2`，工作区干净。Java 21.0.10、Maven 3.9.16。已有的 PostgreSQL、Elasticsearch、Redis 和 MinIO 容器健康。
- `P3BaselineRunnerTests` 的 3 项测试通过，冻结语料证据区间与原文一致。Gold 冻结文件的 Git 行尾为 LF，本机检出为 CRLF。按 LF 计算的 SHA-256 与 `gold.sha256` 一致。十道题和冻结文件均保留原样。
- 快照检查首次未启用 local Profile，数据源初始化失败。启用 local Profile 后，以生产 `PublishedVersionSnapshotService.read` 只读核查知识库 `2127024483081752577`。冻结快照为 `72066f15a7f3b6ab8f70da01c3ed37097754da3a59c73ed93f40a96db91e0531`（18 篇），当前快照为 `e88175e355d1084590cf8b1c87be1221d02eb6c02dc84f775e6f09f96b7707b0`（143 篇）。比较断言失败，满足冻结协议的停止条件。[冻结协议与清单](../p3-baseline-01a/README.md)
- 源码核对确认 `P3BaselineRunner.capture` 显式使用 HYBRID_RRF 和默认检索参数，A/B 仅切换 Fallback。单轮使用原始问题、空 History 和空 Memory，关闭 Query Rewrite。补偿复用首轮两路候选，模型客户端自动重试为 0。预检禁用了模型、文档处理 Worker、Rerank 和 Flyway。LIVE 的模型、Prompt、预算和调用数仍需从有效请求验证。
- `AnswerReviewServiceTests` 4 项、`RagTraceTests` 30 项通过。37 项定向单测合计通过，快照预检单独失败。未执行阶段全量回归。实验日志、临时快照检查源码和离线模拟明细位于 Git 忽略的 `.local/evaluation/fb-04/`。

## 冻结快照离线诊断

下表抄录 RET-06B 的 `ARCHIVED_RRF` 结果，按完整覆盖的 Gold 区间计数。A/B 原始 RRF Final 和首轮 Context 的实时一致性仍待验证。[历史逐题结果](../p3-ret-06b/results.json)

| 题目 | 两路召回并集 | RRF Fusion | RRF Final | 首轮 Context |
| --- | ---: | ---: | ---: | ---: |
| MYSQL-01 | 2/3 | 2/3 | 0/3 | 0/3 |
| MYSQL-02 | 3/6 | 1/6 | 0/6 | 0/6 |
| MYSQL-03 | 4/4 | 4/4 | 4/4 | 0/4 |
| MYSQL-04 | 1/2 | 1/2 | 0/2 | 0/2 |
| MYSQL-05 | 2/2 | 2/2 | 0/2 | 0/2 |
| MYSQL-06 | 1/2 | 1/2 | 1/2 | 0/2 |
| MYSQL-07 | 2/2 | 2/2 | 1/2 | 1/2 |
| MYSQL-08 | 1/2 | 1/2 | 0/2 | 0/2 |
| MYSQL-09 | 3/3 | 3/3 | 1/3 | 0/3 |
| MYSQL-10 | 4/5 | 3/5 | 1/5 | 1/5 |

- MYSQL-02 的 E01、E02、E04 在初召回并集中缺失。E03、E06 在 Fusion Top-20 后缺失。E05 位于向量第 7、Fusion 第 16，因 Final Top-5 截断，同时超出当前补偿窗口。用归档候选按当前顺序和名额模拟补偿，再用 RET-06B 预算估算装配，得到 5 个补偿候选，其中 3 个拟注入，原先 3 个块均被挤出，固定区间仍为 0/6。该结果尚需生产 Context 和语义复核。
- MYSQL-03 的 4 个固定区间均进入 Final，首轮 Context 完整覆盖降为 0/4，体现装配阶段的缺口。
- MYSQL-05 作为正常路径对照。历史回答覆盖 MVCC 三项必要事实，历史 RRF Context 的固定出处覆盖为 0/2。固定区间覆盖与答案语义需要分别评审。[正常对照来源](../p3-ctx-01a/README.md)

## LIVE 结果与恢复条件

十题所有 A/B 的实测 Final、首轮、补偿轮及交付 Context、答案及引用、调用次数、Token 和耗时均未采集。正确回答、不合理拒答、错误回答、补偿触发、成功、失败和跳过的数量均无样本可统计。离线模拟的新增块属于拟注入，实际注入、证据挤出、Evidence ID 映射、引用语义及生成波动仍待验证。

恢复到隔离的冻结发布快照后，先执行 MYSQL-02 和 MYSQL-05 的配对冒烟，冒烟通过后复用其有效结果并完成其余八题。快照恢复涉及现有发布数据，本轮未修改发布状态。当前离线结果提示 MYSQL-02 的窗口限制，以及新增块可能挤出旧证据。默认开关维持现状，待 LIVE 工程验证与答案复核后再评估。
