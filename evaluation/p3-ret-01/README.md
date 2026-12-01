# RET-01 冻结候选离线对照

同一 BASELINE-01B 快照、十题、每题原始 VECTOR 和 BM25 各 20 条。两种 RRF 均保留 Fusion 20。使用生产 RRF 和 ContextBuilder，Evidence 限额为 4,000 估算 Token 和 16,000 字符。先逐题验证原始 RRF K=60、Final 5 的 Final 顺序、注入证据身份和完整序列化正文、Token、预算排除、Recall 与 CEC，再运行其余配置。

[16 组汇总](summary.md)按十题宏平均 Recall，CEC 为必要区间全部覆盖的题数。候选、Evidence、Token 和预算排除列均为十题合计。[160 条逐题结果](results.json)包含按顺序保存的 Chunk ID、相对基线增加及移除的证据、每个冻结 Gold 区间的评分，以及逐事实语义草案。语义草案沿用基线 31 项必要事实。同一证据集合继承原草案，变化集合按注入正文审阅，允许等价来源。完整、部分、缺失是对当前上下文的判断，均待独立人工审核。候选相关性预标维持原状态，本轮省略 Ranking 指标。

## 结论

1. **增加 Final K 对注入覆盖没有收益。** VECTOR 的 Final Recall 从 35.33% 增到 74.67%，但 Context 始终为 32.00%，29 条注入完全相同。BM25 和两种 RRF 各多装入 1 条证据，未增加完整 Gold 区间或改善语义草案。所有配置的 Context CEC 均为 0/10。
2. **RRF K=20 的收益限于 MYSQL-03。** 在每个 Final 深度，ACID 原文前段替换了架构导读，Context Recall 由 7.00% 增到 14.50%。K=60 已注入的训练记录也覆盖了相近语义，两组的逐事实草案无变化。两组各深度的 Final Recall 和 CEC 相同。
3. **VECTOR 是当前预算下的首选对照候选。** VECTOR Final 5 在 MYSQL-01/04/06/09 上有最高的 Context 区间覆盖，并在 MYSQL-10 与 RRF 持平。BM25 在 MYSQL-03 和 RRF K=20 并列领先，MYSQL-07 的 Final 5 已齐备固定区间，但组装只保留一半。RRF 在 MYSQL-03 的 Final 5 保留全部固定区间，MYSQL-10 保留更直接的阻塞实验与事务处置材料。当前十题不足以据此制定查询路由。
4. **预算与靠前排序共同限制注入。** 每题通常只容纳 2–3 块。VECTOR 20 有 171/200 条被预算排除，Final 到 Context 相差 42.67 个百分点。相同预算下 VECTOR 明显优于 RRF，说明优先装入哪些块同样重要。冻结两路并集 Recall 为 74.67%，所以单纯增加预算无法补齐池外区间。
5. **下轮优先用 VECTOR Final 5 对照原基线，随后在固定池和原预算下验证重排。** 用十题同一候选池比较哪些证据能排进前 2–3 块，并独立人工确认必要事实。针对 MYSQL-02/04/06/08/10 的池外区间再测扩大召回池。对预算做单变量敏感性对照，用于测量通过排序仍无法同时容纳多条必要证据的题目。生产参数调整留待复验。

## 逐题证据变化

下表 Context Recall 顺序为原基线、VECTOR 5、BM25 5、RRF K=20 Final 5。区间百分比与逐事实语义采用不同分母。

| 题目 | Context Recall | 草案与证据缺口 |
| --- | --- | --- |
| MYSQL-01 事务 | 0 / 67 / 0 / 0% | VECTOR 加入事务定义和隔离矩阵。原基线有 ACID 的等价材料，事务定义只有部分支撑且缺隔离保证。 |
| MYSQL-02 事务原理 | 0 / 0 / 0 / 0% | VECTOR 20 的 Final 也只有 3/6。注入片段零散支持 Undo、MVCC、日志和回滚，提交时日志可靠保存与延迟刷脏页的关系仍欠完整。 |
| MYSQL-03 ACID | 0 / 50 / 75 / 75% | BM25 和 K=20 保留 ACID 表前段，VECTOR 组合了表后段与训练纠错。其余组合的可靠存储限定仍需核对。 |
| MYSQL-04 隔离级别 | 0 / 50 / 0 / 0% | VECTOR 注入三种并发现象定义、四级矩阵及 RR 读类型，固定区间的尾部仍缺。 |
| MYSQL-05 MVCC | 0 / 0 / 0 / 0% | 多数配置注入同一训练块，等价支持版本链与可见性。VECTOR 和 RRF 的 Final 20 已找到两个固定区间，组装均未注入完整区间。 |
| MYSQL-06 Read View | 0 / 50 / 0 / 0% | VECTOR 注入上下界和活跃集合的正式规则及示例，其余策略缺这些关键比较条件。 |
| MYSQL-07 Redo / Undo | 50 / 50 / 50 / 50% | 各组只留一个完整 Gold 区间。BM25 注入侧偏向 redo 恢复，Undo 双用途的直接依据更弱。 |
| MYSQL-08 RR 幻读 | 0 / 0 / 0 / 0% | 等价证据可支持快照复用和混读差异。VECTOR 的锁定读示例只部分支撑索引扫描如何保护谓词。 |
| MYSQL-09 Next-Key Lock | 0 / 33 / 0 / 0% | VECTOR 注入范围扫描示例和唯一全键命中例外。RRF 的等价块已提供路径与例外，但缺完整固定区间。 |
| MYSQL-10 长事务排查 | 20 / 20 / 0 / 20% | RRF 与 VECTOR 保留实测阻塞链。VECTOR 的处置建议欠完整，BM25 对事务年龄、阻塞关系和锁对象的支持最弱。 |

## 复算

在仓库根目录运行以下命令，需要 BASELINE-01B 的十份本机原始归档。

```powershell
mvn -o '-Dp3.ret01=true' '-Dtest=P3Ret01Tests,P3BaselineRunnerTests,RrfFusionTests,ContextBuilderTests' test
python evaluation/p3-ret-01/summarize.py
```

21 项定向测试全部通过，含 Spotless 检查。汇总脚本校验了排序前缀、Evidence 顺序、计数和预算。未执行全量回归、索引重建或在线模型调用。本次记录的是离线 ContextBuilder 组装结果，十题和单一快照限制外推。独立人工标注、供应商账单、真实登录态 HTTP Trace 回查和非空 History 验收仍待验证。
