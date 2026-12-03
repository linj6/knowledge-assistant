# RET-06B4 · Rerank 候选池优化实验

**建议保留 Fusion Top 20 后重排。** 完整并集显著改善输入覆盖，但六题实际 Context 的 Gold Recall 逐题均持平，语义完整草案均为 4/6。B 组输入 Token 增加 51.41%，同时出现 MYSQL-10 的 Final Gold 退化。当前结果不足以支持生产扩大候选池。

## 冻结输入与调用

[冻结协议](protocol.json)锁定六题、原始输入散列和模型参数。[预检数据](preflight.json)保留 A/B 候选 ID、输入覆盖、字符代理量及估价。重新计算各题所属知识库的发布快照散列，逐块校验正文、来源范围和发布版本，按 RET-06B3 两路原始排序重算标准 RRF 并复核归档顺序。九道历史 MySQL 查询中缺失的原始向量距离不影响本轮，选中的查询均有冻结向量排序。

A 组使用标准 RRF Top 20，B 组使用标准 RRF 顺序的完整去重并集。qwen3-rerank 接收相同查询和原始候选正文，按完整组大小请求 top_n，关闭 return_documents。同分沿用 RRF 输入顺序。两组固定 Final Top 5，并调用现有 Java ContextBuilder 按 4,000 估算 Token 和 16,000 UTF-16 字符装配完整块。装配前先复现六题的 RET-06B3 原 Context ID 顺序。Gold 对 MySQL 按完整原文区间计，对跨专题题按冻结块 ID 计。

百炼北京地域 Rerank API 支持 500 文档、单条 Query 或 Document 4,000 Token、单次 120,000 Token，单次输入按查询 Token 乘候选数加文档 Token 累计。模型详情页另列 30,000 的最大输入长度。按 UTF-8 字节数作预估代理，最大单条 2,010 字节，最大单次 47,518 字节，低于 API 单次上限的数值。代理量不等同实际 Token，模型详情的 30,000 数值使用实际 usage 复核，最大为 13,704。预估目录价 ¥0.22743，实际供应商 usage 折合目录价 ¥0.06436，账单及免费额度抵扣未核实。计费按输入 Token，人民币 ¥0.5/百万 Token。[API 限额](https://help.aliyun.com/zh/model-studio/rerank) · [模型详情](https://help.aliyun.com/zh/model-studio/qwen3-rerank) · [目录价](https://help.aliyun.com/zh/model-studio/model-pricing)

先完成 MYSQL-02 双组，检查 HTTP 200、全量分数、索引映射、Context 与原始请求/响应归档，再执行其余五题。六对输入均不同，实际调用 Rerank 12 次，Embedding、Chat、Rewrite 各 0 次，无重试。请求侧未截断候选正文，两组共 12 个响应均返回了完整候选排序。供应商内部处理无逐文档截断遥测。

## 方案对比

Gold Recall 按题宏平均。语义草案按实际 Context 正文所支持的必要事实评估，待独立人工确认。

| 组别 | 平均候选数 | 输入 Gold | Final Gold | Context Gold | 语义完整草案 | 预算排除块合计 | 输入 Token 合计 | 目录价（元） | HTTP 中位耗时 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| A | 20.0 | 62.78% | 28.33% | 25.00% | 4/6 | 13 | 51,200 | 0.02560 | 443 ms |
| B | 30.5 | 91.67% | 33.33% | 25.00% | 4/6 | 11 | 77,520 | 0.03876 | 430.5 ms |

| 案例 | 候选 A→B | 输入 Gold A→B | Final Gold A→B | Context Gold A→B | 语义草案 A / B | Token A / B | HTTP ms A / B |
| --- | ---: | --- | --- | --- | --- | --- | --- |
| MYSQL-02 | 20→33 | 1/6→3/6 | 0/6→0/6 | 0/6→0/6 | 缺 / 缺 | 8,316 / 13,704 | 573 / 578 |
| MYSQL-05 | 20→31 | 0/2→2/2 | 0/2→0/2 | 0/2→0/2 | 完整 / 完整 | 8,869 / 13,662 | 428 / 381 |
| MYSQL-10 | 20→31 | 3/5→5/5 | 1/5→0/5 | 0/5→0/5 | 缺 / 缺 | 8,132 / 12,926 | 436 / 383 |
| MYSQL-09 | 20→30 | 3/3→3/3 | 0/3→0/3 | 0/3→0/3 | 完整 / 完整 | 8,877 / 13,091 | 450 / 479 |
| SPRING-02 | 20→29 | 2/2→2/2 | 2/2→2/2 | 2/2→2/2 | 完整 / 完整 | 8,291 / 11,770 | 395 / 423 |
| JAVA-01 | 20→29 | 2/2→2/2 | 1/2→2/2 | 1/2→1/2 | 完整 / 完整 | 8,715 / 12,367 | 472 / 438 |

**候选池覆盖。** B 组恢复 MYSQL-02 的 E03/E06、MYSQL-05 的 E01/E02 和 MYSQL-10 的 E01/E05，合计六段。MYSQL-02 的 E01/E02/E04 在并集仍缺失。其余三题输入 Gold 无变化。

**实际重排。** 六段新增完整 Gold 均未进入 Final。MYSQL-02 的 E03/E06 重排后要到第 32/28 位才完整，原有 E05 的重排覆盖位次从 A 第 12 降到 B 第 23。MYSQL-05 两段在 B 的重排覆盖位次为 22/18，现有训练稿已提供等价机制说明。MYSQL-10 新增 E01/E05 在 B 到第 11/18 位才完整，原有 E03 从 A 第 4 降至 B 第 7。MYSQL-09 的三个 Gold 在两组重排后均处于前五之外，其实际 Context 保留相同三块和语义覆盖。SPRING-02 保持满覆盖。JAVA-01 的 E01 原已在两组输入内，重排从 A 第 7 升至 B 第 5，带来本批唯一新增 Final Gold。

**实际 Context。** JAVA-01 的新增 Final Gold E01 被预算排除。MYSQL-10 的 E03 在 A 已因预算排除，B 的 Final 退化因此未进一步压低 Context Gold。只有 MYSQL-02 有池外新增候选进入 Final，两块中一块进入实际 Context。该块主要是参考导航，替换了原 RC/RR 时间线块，未补齐完整 Gold 或必要事实。MYSQL-05、MYSQL-10 和 JAVA-01 的其他 Context 变化来自共同候选的排序与预算装配。B 少排除两块证据，实际 Context Gold 和语义完整草案均持平。

[逐题数据](results.json)保存完整输入顺序、重排分数、Gold 覆盖位次、入选和排除块、语义草案、耗时、Token 和目录价。[汇总及原始归档散列](summary.json)索引 `.local/evaluation/p3-ret-06b4/` 中的请求体、原始响应及 HTTP 元数据。档案不含鉴权头。

## 复现与限制

在仓库根目录执行 `python -B evaluation/p3-ret-06b4/run.py replay`，随后执行 `python -B evaluation/p3-ret-06b4/review.py`。离线复算依赖冻结本地输入和原始模型档案，以及 Java 21、已编译项目类和 `target/surefire-reports` 中的测试类路径。HTTP 由评估脚本按生产请求字段、索引映射及同分规则执行，Context 使用生产 Java 装配入口。本批冻结案例已经参与过早期实验，单次 HTTP 观测不能判断生产尾延迟。答案效果及独立人工语义评审待验证。生产代码、索引和配置未改动，未重建索引或执行全量回归。

## 审核结论

RET-06B4 审核通过。RET-06 最终候选采用多字段 BM25-C，保留 `headingPath` 窗口起点语义，使用标准 RRF，在 Fusion Top 20 后执行 Rerank，Final Top-K 为 5，Evidence 预算为 4,000。完整并集没有带来实际 Context 收益，候选池维持 Top 20。其余候选结束实验。生产落地由 RET-06C 综合评估。
