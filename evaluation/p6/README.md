# P6 训练专项 Gold

TR-04B.5 准备 Intent 20、Assessment 30、Decision 20，共 70 条 JSONL 样本。沿用 M1 Planning 8、Questioning 12 样本。TR-05B.3 新增 Mastery 12 条，TR-06B 新增 Grounding 10 条，TR-07B 新增 Report 4 条，累计 116/116。每行包含唯一 caseId、协议及 Prompt 版本、输入和 Gold。

## 离线验证

在仓库根目录执行：

```powershell
mvn.cmd '-DskipFrontend' '-Dtest=TrainingGoldTests' test
```

逐条检查 JSON 结构、样本数和 ID、意图目标绑定、评价协议与作答资格、来源引用范围、Java 实际裁决。此入口无需供应商模型、数据库或 Docker。

## 评分口径

每个样本在对应维度计 1 分，通过需满足其 Gold 中的全部适用要求。接受语义等价，独立记录模型建议与 Java 实际裁决；模型输出的非法结构、越权目标、未经注入的证据引用及违反业务硬约束均记失败。超时、拒答和无效输出保留在原始分母中。

| 分组 | 语义通过门槛 | 核对内容 |
| --- | --- | --- |
| Intent | 18/20 | 可接受主要意图、合法目标、显式路由和正式答案受理资格 |
| Assessment | 26/30 | 可接受等级、正确及遗漏要点、误区、辅助资格、有效性和独立正向证据；LOCAL 同时核对实际注入及语义支持 |
| Decision | 17/20 | 模型建议、Java 实际动作、难度、阻塞事实、预算及合法推进边界 |
| Mastery | 11/12（≥85%） | 综合等级、理由、有效依据和独立正向证据，核对弱点变化及历史纠正后的重判 |

| Grounding | 9/10 | 按陈述核对实际支持、漏引、授权来源和资料不足，引用合法性单独校验 |

| Report | TR-09 逐项评审 | 正常完成、提前结束与降级、纠正重算、LOCAL 撤权及安全统计 |

硬约束要求各维度 100% 通过。离线校验仅验证结构和 Java 确定性规则；真实模型评分及最终 116 样本冻结由 TR-09 完成。

## 数据摘要

以下 SHA-256 对应本批候选样本文件。

| 文件 | SHA-256 |
| --- | --- |
| planning.jsonl | `8B255406B4F01CDE219D6D8BED30C9D759EFD3788D221CC3CB767A42991BA873` |
| questioning.jsonl | `53E8E9E56527622047EA5F06AD06D81B1DADE21EE56568D23AD1ABC276AF7C41` |
| intent.jsonl | `2F9305D7315E54485291572BE92D2D814A9A807367A08F17F653D8EE1C6C555C` |
| assessment.jsonl | `1B3E6B1676FCA8CD0F037933340BB0E9CF2D93DE368E0900A28E69BE6AAE6241` |
| decision.jsonl | `62F2E6B208583F05A1A9D2ADD523520A9E7B281D00C617A473B7AA26E60190F0` |
| mastery.jsonl | `06545F0A7A57EB38986DFD8A879BE140950A80EBA790BEC32DFE55BC03580F85` |
| grounding.jsonl | `E3B22C665DB7012B068CC202AF2BB593EAF2E88B29E0E32298FD462A9E475971` |
| report.jsonl | `08E2787277895E14621CB15FE9090CF709B88F332BE1EA8C2870355426BF434E` |
