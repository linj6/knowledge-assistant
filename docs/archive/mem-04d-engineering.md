# MEM-04D 工程验收记录

## 候选和范围

2026-12-15，Change `enhance-memory-recall`，spec-driven，TASK 3.4。候选为 `feature/memory-v2` 的 `a1bf99803529daba762ebec0ea68a3458baa2e66`，对照 main `cba865de72e706f84126370d411ac11684683b07`。起始工作区干净，领先远端 6 个提交。G3 规划及本轮工程验证授权已确认。MEM-02 浏览器 12/15 及 MEM-03 确定性链路记录作为已有证据，本轮复跑工程套件，浏览器表中各项等待人工操作。

MEM-04A 三文件冻结摘要为 `8fe6811f26d86a79326ccee0bab8c4c146ed5cd98135a9739e2229fdde59e1b5`。MEM-04B 策略冻结文件、14 项原始文件，MEM-04C Evidence、78 项归档文件及双阶段评审摘要均与正式报告一致。S3 / 0.60 含边界，D8 召回和回答门禁均为 FAILED，先前人工裁决适用于继续实施，G4 待确认。累计 Embedding 43/100、1,683 Token，Chat 24/24、13,372 Token，本轮新增调用 0。

## 工程和部署检查

- 后端使用 Java 21.0.10、Docker 29.9.3 和既有 Testcontainers 镜像执行 `mvn -B verify`。检查 Surefire 和 Failsafe 分项、实际跳过原因与 LIVE 短路入口。
- 前端用 Node 24.15.0 / npm 11.12.1 执行 `npm ci`、`node --test tests/*.test.mjs`、`npm run typecheck`、`npm run build`。原目录的 esbuild.exe 被现有进程占用，随后从 HEAD 提取隔离副本重跑。
- 部署核对 `DatabaseIT#migrationAndVector`、`#upgradesMemoryFromV19AndMapsEmbeddingSeparately`、`#failedMigrationBlocksStartup`、`#memoryRemainsAvailableWithoutEmbedding`。发布先备份、停旧应用，启动新应用并让 Flyway 在业务读写前完成 V20，再放量。升级关闭历史账号总开关，保留旧条目、启停、更新时间及 Trace；全局 NOT_REQUIRED，主题 PENDING，revision 0。重新开启由用户决定。
- 旧版本回退存在写入不兼容。V1 插入省略 V20 的无默认值 NOT NULL 列 embedding_status，旧版跨全局/主题更新也可能违反 V20 scope CHECK。旧二进制启动矩阵未执行。回退依据升级前备份及应用版本配对，单独评估升级后写入的保全，避免用旧应用继续写 V20。

## 浏览器人工验收清单

沿用 Docker Desktop、IDEA、npm dev。以隔离数据库、两个虚构账号和合成文档操作，使用隔离副本的配置。普通离线检查关闭模型。需要模型响应的用例使用现有 HTTP Stub 方案（参考 EmbeddingHttpStubTests 的请求和响应），仅将隔离进程的模型地址指向 loopback，使用测试凭据。默认本地凭据管理仍为 config/application-local.yml。开启 DevTools Network 的 Preserve log，按操作记录请求次数、响应和刷新后状态。所有用例均为待验收。

| 场景 | 前置与操作 | 预期 | LIVE / 已有自动化 |
| --- | --- | --- | --- |
| 生成失败 | 开启账号开关及主题条目。令本地 Embedding Stub 返回 503，新增或编辑带唯一标记的主题。刷新列表 | 提示「记忆已保存」及「语义生成失败」，原始正文可读，主题语义不可用，单条恢复可用 | 无。DatabaseIT 提交先于生成及失败保留，EmbeddingHttpStubTests，memory.test.mjs |
| 状态未确认 | Stub 返回合规向量。在隔离 IDEA 调试会话对单次写回故障复用 DatabaseIT 的故障位置，或仅在浏览器临时拦截该条保存/编辑成功响应并将 data 的 embeddingStatus、embeddingStatusConfirmed、operationWarning 改为 null、false、MEMORY_EMBEDDING_STATUS_UNCONFIRMED。保持 GET 原样。刷新 | 提示「语义状态未确认，请刷新核对」，正文保留，GET 后呈现数据库真实状态。响应模拟只验浏览器显示与恢复，写回故障由 DatabaseIT 验证 | 无。DatabaseIT#memoryCrudReportsUnconfirmedWhenEmbeddingWriteBackFails，memory.test.mjs |
| 请求中断 | 使用延迟 Stub；发出单条恢复或补齐 POST 后切换 DevTools Offline 直至请求失败，再恢复网络并刷新。可用匹配该 URL 的临时浏览器请求拦截模拟 abort | 提示「操作结果未确认」。Network 只有一次该操作 POST，恢复后只自动读取或手动刷新。等待在途写回结束后核实状态，再决定是否手动操作 | 无。memory.test.mjs 拒绝 Fetch 后读取列表与 POST 次数断言 |
| 主题生命周期 | 关闭总开关创建主题，开启后单条生成；正常 Stub 返回 1024 维非零向量。编辑内容，再停用、启用、删除，第二账号核对不可见 | 初始待生成，恢复后就绪。内容变化触发一次更新生成，停用保留状态、启用可复用，删除后刷新不可见；加载中禁止重复提交 | 无。DatabaseIT 的 CRUD、并发代次、隔离和恢复，memory.test.mjs |
| 全局记忆 | 新增回答偏好及背景，编辑/启停/删除；观察 Embedding Stub 请求 | 全局条目无语义标签和恢复操作，管理操作没有专用 Embedding 请求 | 无。DatabaseIT 离线 CRUD 和 MemoryRecallServiceTests |
| 批量补齐 | 模型关闭时创建 11 个启用待生成主题，另建停用主题。重新接入延迟 Stub，点击补齐并在加载中再次尝试。可在 Stub 等待时用另一标签页删除一个参加本批条目，以验证部分成功 | 单次至多 10 个条目、一个请求。统计成功、失败、跳过、未确认及剩余正确，查询刷新后显示实际状态，停用项和剩余项不被额外重发 | 无。DatabaseIT#backfillsOneBoundedBatchAndCountsIndependentWriteBacks，memory.test.mjs |
| Conversation | 使用隔离库内已发布合成文档，使用返回确定性向量及含有效引用的 Chat Stub。分别询问主题同义表达、可匹配关键词、无关话题，查看 Trace；刷新、编辑记忆后查看旧会话；再关闭总开关及取消一轮 | 只显示实际注入的记忆，历史快照和引用仍可见。关闭后新轮无记忆，取消不交付答案；单轮问答保持既有行为。确定性向量用于验证语义控制流 | 无。MemoryRecallServiceTests、Conversation/TurnExecutor、AnswerGenerator、trace-context.test.mjs |

人工记录应包含候选 SHA、账号别名、场景结果、关键请求次数和复现截图。代理真实超时若与本地不同，仍需在目标部署环境复核。

## 性能口径

正式 Recall、保存、补齐服务在 Windows 11（8 逻辑处理器）、Java 21.0.10、Docker 29.9.3 和隔离 PostgreSQL 17 / pgvector 0.8.0 上计时。进程内 Embedding 使用 Mockito 返回固定合法向量，计时范围为本地服务至数据库链路。以账号 40 条为稳定基线（39 条 READY、1 条全局），补齐每次加入 10 条 PENDING，单条保存与补齐样本互相清理。每路径 5 次预热和 30 次有效样本，单线程交错执行。计时用 System.nanoTime，中位数为中间两值均值，P95 取最近秩第 29 个值，另报最大值。

| 本地服务链路 | 样本 | 中位 ms | P95 ms | 最大 ms | 对应软目标 |
| --- | ---: | ---: | ---: | ---: | --- |
| 语义召回 | 30 | 15.819 | 57.719 | 63.917 | 中位 ≤1000、P95 ≤3000 |
| 无模型关键词召回 | 30 | 8.993 | 29.764 | 34.495 | 中位 ≤100 |
| 单条保存含 READY 写回 | 30 | 22.913 | 86.505 | 158.511 | P95 ≤3000 |
| 10 条批量补齐含写回 | 30 | 107.895 | 210.179 | 242.160 | ≤5000，以样本最大值核对 |

四项离线观测均在软目标内。复现时在候选的独立副本中，将本机忽略目录 `.local/evaluation/mem-04d/perf-method.txt` 加入 DatabaseIT 类，运行 `mvn -B '-Dspotless.skip=true' '-Dtest=DatabaseIT#mem04dOfflineTiming' test`。方法 SHA-256 为 `a1e3cd45178eb59e8c765d9d22afaa04d9b9159d63bebbe1a3640ebe13941595e`，同目录 perf.log 保留原始输出。

从 MEM-04B 账本重算，43 次成功 Embedding 请求耗时中位 151 ms、最近秩 P95 2471 ms、最大 2594 ms。MEM-04C 的 24 次 Chat 生成阶段中位 1789 ms、P95 2731 ms、最大 3487 ms。实际在线 Recall、保存、补齐、完整问答端到端和目标代理时延待测。离线人工验收无需追加 LIVE 授权。若另行要求真实端到端时延，须先单独定义各路径的最少请求计划、样本量与授权。

## 回归结果与问题

Surefire 执行 798 项，784 通过、2 失败、0 错误、12 跳过，完整 verify 在 test 阶段停止。跳过包括 7 项 P3 专项回放、1 项 M4 回放、1 项 Study V3 回放、1 项手动开启的 pgvector 评估以及 2 项依赖显式本地 Markdown 清单的测试。Memory LIVE 方法在未给授权参数时直接返回，报告计作通过，供应商部分未执行。默认 Failsafe 使用 POM 明确列出的 16 个 IT 类，未启用 online-model Profile 或额外 LIVE IT。

以同一候选已编译的类单独执行 `mvn -B failsafe:integration-test failsafe:verify`，66 通过、0 失败、0 错误、0 跳过。此结果补齐迁移、文档导入、检索、索引与 Conversation 工程证据，完整 verify 仍因 Surefire 失败。

两项回归失败影响默认构建门禁。ConfigurationTests#required 仍预期仅开启模型但无密钥时属性绑定失败。OnlineAuthorizationTests#safeMissingKeyAndBinding 仍预期测试辅助类 OnlineConfiguration.model 在绑定时拒绝缺密钥。MEM-02B 已将密钥检查从 ModelProperties.afterPropertiesSet 下移至 ModelConfiguration 的实际客户端入口。建议在单独授权整改中调整旧断言及 LIVE 预检辅助类，同时保留模型关闭、未配置、未授权可启动和已授权客户端缺密钥时拒绝的覆盖。

前端 13 通过、0 失败、0 跳过，类型检查和 Vite 生产构建通过。Vite 用例结束时的后台依赖扫描报告服务器已关闭，Node 测试汇总和后续构建均成功。建议后续单独消除测试关闭阶段的日志噪声。隔离 SQL 探针复现旧 INSERT 被 V20 拒绝（23502），旧全局→主题类型 UPDATE 触发 CHECK（23514）。

同一生产候选在独立副本执行 `mvn -B '-DskipTests' '-Dspotless.skip=true' package` 成功，Maven 前端插件使用 Node 22.16.0 / npm 10.9.2 并打包 Vite 产物。通过 `jar tf` 核对包内 V20 和 `static/web/index.html`。Spotless 已由完整 verify 的前置阶段通过。独立可执行 JAR 的额外 HTTP 启动探针未执行，命令执行器预检拒绝了启动和清理临时 Java 进程的组合命令。应用启动及迁移证据来自现有 Spring 启动测试。

DatabaseIT 22 项全通过。验证 V20 新装及 V19 升级、迁移失败阻止启动、约束、历史开关与正文和 Trace、离线三种配置、账号隔离、容量、写回竞态和 Conversation 持久化及取消。数据库全部使用 Testcontainers 隔离实例。DatabaseIT 的部分 Spring 上下文按项目默认配置建立了本地 Redis 连接，部署验证范围为数据库及应用配置，未验证独立 Redis 部署。

## 阶段结论

严格 OpenSpec Validate、冻结材料复核、候选与 main 的差异空白检查及本轮文档差异检查通过。候选的生产源码、前端和评估输入文件无工作区差异。TASK 3.4 保持未勾选，13/15。浏览器离线验收材料已准备，人工结果、两个失败用例的整改和阶段确认待办。

- `MEM-04D ENGINEERING REGRESSION: FAILED`
- `DEPLOYMENT VALIDATION: PASSED`
- `PERFORMANCE VALIDATION: PARTIAL`
- `READY FOR BROWSER ACCEPTANCE: YES`
- `READY TO CLOSE TASK 3.4: NO`

## 有限整改复核与停止记录

候选仍为 `a1bf99803529daba762ebec0ea68a3458baa2e66`。MEM-02B 将凭据校验移至实际客户端构建路径。ConfigurationTests#required 仍要求仅启用模型、缺密钥时绑定上下文失败，但此时未获线上授权，模型 Bean 不应创建。OnlineAuthorizationTests#safeMissingKeyAndBinding 仍要求 OnlineConfiguration.model 在绑定后拒绝缺密钥。该辅助类目前只核对授权、绑定字段及超时，密钥检查由 ModelConfiguration 的客户端入口完成。

增量审查确认一项阻断 Finding。ModelConfiguration.validate 对 base-url 调用 URI.create，解析失败时将原异常保留为 cause。使用编译后的生产 validateEmbedding 和虚构凭据，在含空格的非法 URL 查询参数中放入虚构凭据，JShell 复现 cause 消息包含该凭据。实际客户端在创建前拒绝该 URL，异常链仍保留敏感原文，违反诊断脱敏要求。此探针未启动应用、建立网络连接或使用真实凭据。

按授权停止源码整改。测试、辅助类、生产实现及冻结数据均无差异。本轮未执行定向 Maven、Spotless、完整 verify 或独立 JAR HTTP 探针。首轮 Surefire 784 通过、2 失败、0 错误、12 跳过，Failsafe 66 通过来自单独运行。跳过原因见首轮记录。严格 OpenSpec Validate、Git 差异及空白检查通过，04B 与 04C 清单分别复核 14/14 和 78/78，跟踪的 Evaluation 内容与 HEAD 一致。新增真实 Embedding、Chat、Rerank、LLM Judge 均为 0。

V20 安装及升级与离线性能结论沿用首轮实测。旧应用写入 V20 不兼容，回退须配对恢复旧应用与升级前数据库备份。独立 JAR HTTP 启动及真实端到端性能仍待验证。D8 两项质量门禁均为 FAILED，沿用人工阶段裁决，G4 待批准。浏览器清单保留待验收，当前候选因工程阻断未就绪。TASK 3.4 保持未勾选，13/15。

- `MEM-04D REGRESSION REMEDIATION: INCOMPLETE`
- `MEM-04D ENGINEERING REGRESSION: FAILED`
- `DEPLOYMENT VALIDATION: PASSED`
- `PERFORMANCE VALIDATION: PARTIAL`
- `READY FOR BROWSER ACCEPTANCE: NO`
- `READY TO CLOSE TASK 3.4: NO`

## 授权修复与增量审查

2026-12-15，`feature/memory-v2`，基线 `a1bf99803529daba762ebec0ea68a3458baa2e66`。验收候选 SHA-256 为 `97b95d553cbdb0aeeea1a5ec0e9cfdc00f220965c93aba1eca3f45a6a0d38f68`。清单首行为 HEAD，随后按仓库相对路径字典序写入四个源码与测试文件的 LF 规范化字节摘要，格式为小写摘要、两个空格、路径。以 UTF-8 和 LF 保存清单并取 SHA-256。交接记录不计入摘要。

- P2 阻断 Finding 已关闭。非法且含凭据的 URL 可由已授权的模型配置触发，URI 解析异常原先作为原因保留，导致异常链暴露原文。`ModelConfiguration.java` 保留原拒绝条件和 IllegalStateException 类型，仅使用固定安全消息，不附原始 cause。影响范围限此配置失败路径，凭据泄露违反必需诊断要求。
- `OnlineAuthorizationTests.java` 新增非法 URL 回归测试，核对生产构建入口和 LIVE 预检的固定消息、原因链、生产异常完整堆栈及捕获输出。原缺密钥断言明确指向 LIVE 预检，实际 Chat 和 Embedding 构建入口另断言拒绝 null 和空白密钥，保留错误绑定脱敏检查。
- `ConfigurationTests.java` 使用真实模型条件配置验证，已启用、未获线上授权且缺少密钥时上下文启动成功，Chat 和 Embedding Bean 均不存在。原合法配置、非法超时和绑定类型检查保留。
- `OnlineConfiguration.java` 在原显式授权和安全绑定之后复用生产公共校验，LIVE 预检拒绝缺密钥和非法端点，客户端继续执行各自专用字段校验。
- STANDARD 增量审查沿属性绑定、生产条件化 Bean、LIVE 预检及客户端入口复核。无新增 Finding。唯一生产差异是去除可泄露的异常原因，保留合法 URL 行为、非法端点拒绝条件和授权边界。冻结 Evaluation、Gold、S3 / 0.60、D8 两项 FAILED 和人工裁决一致。
- 定向验证 41 通过、0 失败、0 错误、0 跳过，覆盖 ConfigurationTests、OnlineAuthorizationTests、ProfileConfigurationTests、ModelCapabilityTests、EmbeddingHttpStubTests 和 LoggingBoundaryTests。首轮编译发现 AssertJ 版本缺少堆栈否定断言，改用 JDK 打印完整堆栈后测试通过。Spotless apply 与 check 通过。
- 冻结复核确认 MEM-04A 三文件摘要、MEM-04B 策略与归档 14/14、MEM-04C Evidence、评审摘要及归档 78/78。实验和生产召回策略未改。

## 完整回归与当前交接

同一次隔离候选的 `mvn -B verify` 返回 `BUILD SUCCESS`，耗时 20:26。Surefire 799 项，786 通过、0 失败、0 错误、13 跳过。Failsafe 66 项，66 通过、0 失败、0 错误、0 跳过。Spotless、前端生产构建和 JAR 打包完成，包内确认 V20 及前端入口。原始日志位于 `.local/evaluation/mem-04d/remediation-final-verify.log`。

- Surefire 跳过 7 项 P3、1 项 M4、1 项 Study V3 专项回放、1 项显式启用的 pgvector 评估、2 项需显式 Markdown 样本清单的检查，以及 1 项需要本机历史评估运行记录的只读检查。隔离副本未复制本机历史评估运行记录。默认 LIVE 方法按其现有门禁短路，未启用 online-model Profile。新增真实 Embedding、Chat、Rerank 和 LLM Judge 调用各 0。
- 原工作区 Surefire 为 787 通过、0 失败、0 错误、12 跳过，随后前端 esbuild.exe 的 EPERM 中断打包。首次 Git 归档副本缺少 Git 元数据及 MEM-04B 离线夹具而未通过。最终隔离副本来自同一 HEAD，覆盖四个经字节哈希核对的源码文件，并补齐独立 Git 元数据和通过清单校验的 14 项 MEM-04B 夹具，跑通原命令。两次预备运行均未计为完整回归通过。
- DatabaseIT 22/22，包括 V20 新装、V19 升级与历史数据、离线启动及管理。复用先前前端 13 项、类型检查和构建证据。旧应用在 V20 上的 INSERT 缺少 embedding_status，跨范围更新也会违反约束。回退须恢复配套旧应用与升级前数据库备份，并评估升级后写入的保全。
- 保留先前离线服务链路达软目标的证据。独立 JAR HTTP 启动、真实端到端性能及目标代理时延未验证。浏览器按本文清单在隔离环境人工验收，尚无人工结果。D8 两项门禁仍为 FAILED，人工阶段裁决保留，G4 待批准。TASK 3.4 保持未勾选，OpenSpec 13/15。

- `SECURITY FINDING: CLOSED`
- `MEM-04D REGRESSION REMEDIATION: COMPLETE`
- `MEM-04D ENGINEERING REGRESSION: PASSED`
- `DEPLOYMENT VALIDATION: PASSED`
- `PERFORMANCE VALIDATION: PARTIAL`
- `READY FOR BROWSER ACCEPTANCE: YES`
- `READY TO CLOSE TASK 3.4: NO`

## 原开发环境功能验收与关闭

使用原 Docker Desktop 服务、IDEA local 后端及 npm dev 同源代理。Flyway 记录显示原库 V20 于 2026-12-15 14:05:23 成功应用，应用可登录并读写 V20 字段。运行前 V20 已应用，升级前备份未核实，未重放迁移。升级保全结论复用 DatabaseIT。

- 临时账号验证主题和全局记忆的新增、编辑、启停、删除与列表刷新，及总开关更新。重复新增被正确拒绝。
- 单条生成返回 READY，批量补齐尝试 1 条、就绪 1 条，其他计数及剩余均为 0。应用操作发起两次 Embedding，累计 45/100，剩余 55。未调用 Chat。
- 两次探针的临时账号及记忆均已清理。Conversation、MemoryTrace、取消及故障复用 MEM-03 确定性证据、MEM-04C 和既有测试。浏览器页面点击和目标环境端到端性能未验证。
- 复用 Surefire 786、Failsafe 66、前端 13 项及类型检查和构建的通过记录，以及 STANDARD 无新增 Finding 的结论。TASK 3.4 完成。
