# M4-R2B · 集中验证

2027-01-01 · [R2A](m4-r2a.md) 候选 `4981f823719f08702d404b86aed9d98d87b36e603dbc723cee7fea647187dc97`。以下日志均在 `target/`，前缀 `m4r2-`。使用 Chrome、Spring Boot、真实 Session/CSRF、隔离 PostgreSQL m4r2、Redis 命名空间、Elasticsearch IK 与本地 HTTP Chat/Embedding 桩。动态开关仅进程级开启。启动与浏览器驱动见 app.py、browser.mjs、stub.py 和对应脚本。禁止外部模型及 MCP。

## 工程验证

- 仅一次 `mvn -o -DskipFrontend verify`，退出码 0，BUILD SUCCESS，耗时 01:04 h。旧报告移至 `target/m4r2-before/`，当前原始日志 `target/m4r2-verify.log`。Surefire 131 份 XML，1,296 项，失败及错误均为 0，跳过 12 项历史评估、分块、记忆和专题学习实验。训练持久化 377 项全部通过，包含暂停、辅助交付两组、LOCAL 规划及重启用例。原始报告在 `target/surefire-reports/`。Failsafe 16 份测试 XML，66 项全部通过，失败、错误和跳过均为 0，与 `target/failsafe-reports/failsafe-summary.xml` 一致。
- 复用 `m4r1-typecheck.log`、`m4r1-build.log` 与 `m4r1/static/web`。前端和构建配置未变。app2 使用旧静态入口导致登录后缺少训练导航，app3 调整类路径后恢复。默认动态关闭及 GENERAL 暂停、刷新、旧请求拒绝、未答 Trace、提前结束、导出复用 `m4r1-browser.log`、`m4fix01-browser2.log` 和 [FIX-01](m4-fix-01.md)。原始跨账号 500 已复验关闭。
- OFFLINE PASS。当前 TrainingGoldTests 1/1，8 份 JSONL 原始 SHA-256 对照 evaluation/p6/README.md 一致，116 个唯一 caseId。真实语义评价待 TR-09。

## 联验

- normal.log 直接保存草稿修订 1，确认出题，答题正常结束，完整报告显示正式及有效评价各 1，复制和导出请求均成功，复训生成独立草稿。plan.log 重新生成至 v2、确认并调整至 v3，原题保留。conflict2.log 并发修改后旧草稿 409，保留本地编辑及服务端新值。conflict.log 首次等待文案与实际提示不符。
- local.log 缺 BM25 服务显示检索失败，补建隔离索引后 local3.log 规划重试成功，首题遇 Embedding 连接错误。local4.log 重试成功，E1 回查正文，评估使用同源证据，正常完成。stub3.log 核对模型输入。fallback.log 在已生成计划后将夹具向量置空，首题资料不足，确认授权才可重试为 GENERAL，提前结束报告标明 LOCAL 任务、GENERAL 实际来源。
- revoke.log 先验证题目与评价 E1、Trace、反馈、报告，再软删除隔离文档。两个引用均 404，Trace 隐藏引用与决策，历史保留原答，报告、复制和导出重新检查，受限正文已隐藏。correct2.log 质疑、显式复核、原评价失效、旧报告标记过时，update.log 重新生成后有效评价 0。
- nav.log 浏览详情不改变位置，A→B→A 恢复原题。restart2.log 重启后恢复同一题及点，继续作答。首轮讲解桩匹配错误，restart3.log 重试后讲解、新题验证，等级从薄弱变为良好。follow.log 自然语言讲解未生成评价，注入非法追问候选，原评价保留，局部重试后仍仅一条评价。cancel.log 运行中取消执行及任务均收敛。
- degraded.log、degraded2.log、degraded3.log 确认模型报告连续两次非法输出后，降级报告页面空白，直接调用补充接口成功且统计不变。见 R2C 阻塞项。
- trace.log 补充报告后历史评价无执行入口，直接调用 Trace 返回 ASSESSING 及决策。两项阻塞证据及建议见 [R2A](m4-r2a.md)。
- recover.log、app4.log、recover2.log 在隔离应用规划执行 RUNNING 时终止进程，单独将该执行的 run_deadline_at 调至过去以加速扫描。重启后保持执行 ID 和原 deadline，run_version 1→2，recovery_count 1，规划成功并可继续确认出题。
- limit.log、timeout.log 通过 HTTP 桩分别注入 429 与 35 秒延迟，两个场景均仅 NORMAL 和 TRANSIENT_RETRY 两次尝试，保留原答并显示重试资格。limit2.log、timeout2.log 恢复正常响应后点击重试，各保留一份答卷和一条评价。stub6.log、stub7.log 记录请求。
- 联验结束后停止本轮应用、模型桩及 m4r2es，保留隔离数据及原有 PostgreSQL、Redis。原始异常与夹具重试记录均保留。
- client.log 使用 TR-08 浏览器 HTTP 桩及 M4 静态构建，复验同键重发仅一次有效答题、刷新、跨任务旧响应隔离及 Markdown 处理。上述联验的浏览器行为与服务端真实响应按各自场景取证。

## 结论

集中回归 PASS，产品联验 FAIL。首次 LOCAL 规划 NODE_FAILED 根因 UNVERIFIED，保留 [R1 记录](m4-r1-diag.md)。本轮同名测试通过，Chrome 完成 LOCAL 规划、首题、评价、回查及报告。另一次非法追问注入触发的 NODE_FAILED 发生在 GENERATING_FOLLOW_UP，局部重试成功。首次历史异常在当前验收中作为已知限制。结束时复算 47 文件指纹与开工一致。
