# Tasks

## 1. 实施与任务关闭验证

- [x] 1.1 经 G3 授权后，实现「生成请求上下文快照分类」的单一 Delta，补齐下列断言。实现和断言就绪后保持本任务未勾选，暂缓定向测试。显式调用项目级 `code-review` Skill 进行首次 STANDARD 只读审查，记录候选标识及未执行的测试。预期受影响场景为 `UNVERIFIED`，验证缺口单列且不赋 P 级，`READY TO CLOSE TASK: NO`。
- [x] 1.2 在同一业务代码与测试候选上运行 `node --test frontend/tests/trace-context.test.mjs`。记录候选标识、Node 版本、命令、断言及结果。由新会话读取四类 Artifact、Git 差异及测试证据，显式调用项目级 Skill 复审。预期证据齐备且无其他阻塞时报告 `READY TO CLOSE TASK: YES`，再关闭任务 1.1 和 1.2。

| Scenario | 必需断言 |
| --- | --- |
| 可用快照 | 三类对象内容与脱敏文本完整保留，返回 `ready` |
| 明确空数组 | 三个空数组均保留，返回 `ready` |
| 旧快照省略可选字段 | Evidence 保持空数组，History 和 Memory 为 `undefined`，返回 `ready` |
| 快照缺失或截断 | 缺失为 `missing`，截断为 `truncated` |
| 无效根值 | JSON 正文 `null` 返回 `invalid` |
| Evidence 部分可用 | 混有 `null` 时保留原顺序的有效对象，返回 `ready` |
| Evidence 全部不可用 | `evidence: [null]` 返回 `invalid`，静态核对现有组件提示分支 |

## 2. 归档前验证

- [x] 2.1 运行 `openspec validate --all --strict --no-interactive --json`，完成完整 Change 的规范符合性与工程审查并记录结果。

## 归档交接

完成必需任务后取得 G4 交付验收、同步与归档授权，再使用 Archive Skill。归档后复核 Main Spec 的 Delta 与保留场景、Archived Change 的 Artifact 完整性、活动列表、严格 Validate 和最终完整 Git diff。核对复用的证据仍对应同一业务代码和测试候选。试点使用本地确定性验证。

## SDD-05C / SDD-05D 实施与验证交接

- **SDD-05C 首次审查（SDD-05D 人工补录）**：任务 1.1 已实现 Evidence 分类并补齐断言。项目级 `code-review` Skill 完成首次 STANDARD 只读审查，核对完整差异、Baseline、Delta、Design 与调用方。实现复用 `isEntry`，静态确认 `invalid` 触发现有提示。未发现确认缺陷，`git diff --check` 通过。定向测试按计划暂缓，适用场景为 `UNVERIFIED`，证据缺口不赋 P 级，`READY TO CLOSE TASK: NO`，进度 0/3。
- **首次跨会话恢复受阻**：仓库当时缺少首次审查报告及其候选标识，SDD-05D 首次恢复无法确认连续性，暂缓测试并保持 0/3。随后由人工提供 SDD-05C 实际报告，以上历史记录为本轮补录。
- **SDD-05D 候选核对**：分支 `feature/spec-driven-development`，HEAD `b8bd36cdcee683b0fd11c3ccec599d7e97184e6c`。`frontend/src/trace-context.ts` Blob 为 `a5932ef54823490683fe93a0269bbc7cc42d4cdb`，`frontend/tests/trace-context.test.mjs` Blob 为 `4ad326c5497efe44f5186489de70093f5cf1c7df`。分支、HEAD 和两个 Blob 与人工报告一致，测试前后 HEAD 和 Blob 一致。静态核对完整工作区差异、四类 Artifact 和 Baseline，暂存区为空，未跟踪内容均为本 Change 规划产物及 Baseline，未发现无法解释的差异。`git diff --check` 通过。
- **SDD-05D 定向验证及 STANDARD 复审**：Windows x64、Node `v24.15.0`，仓库根目录执行 `node --test frontend/tests/trace-context.test.mjs`，退出码 0，7 通过、0 失败、0 跳过。覆盖上表七组场景，另含改写历史回归；组件提示通过静态核对 `TraceDetails.vue` 至 `TraceContext.vue` 的入口、状态分支和模板确认。规范与关键设计一致，无确认 Finding，定向验证缺口已关闭，`READY TO CLOSE TASK: YES`。任务 1.1 和 1.2 满足完成条件。
- **流程改进**：跨会话暂停前，在现有 Tasks 中保存候选分支、HEAD、业务代码及测试 Blob、差异范围、审查结论和未执行验证，供接手会话独立核对。


## SDD-05E 归档前 FULL 审查交接

- TASK 授权覆盖 2.1 的工程验收和审查。分支 `feature/spec-driven-development`，HEAD `b8bd36cdcee683b0fd11c3ccec599d7e97184e6c`。实现 Blob `a5932ef54823490683fe93a0269bbc7cc42d4cdb`，测试 Blob `4ad326c5497efe44f5186489de70093f5cf1c7df`，均与 SDD-05D 一致。暂存区为空。完整候选为两处前端差异、Change 元数据与四类 Artifact，以及 Main Spec Baseline。上游领先的三个提交属于此前 SDD 基础工作。
- 已核对 G3 APPROVED、任务 1.1/1.2 的关闭证据及完整 Change 的 Scope、Requirement、Scenario、Design、Task 和 Spec 一致性。MODIFIED 保留同一 Requirement 与六个原场景，仅新增 Evidence 全部不可用场景。Main Spec 仍为基线。七个场景均有解析器断言，最后一组的页签提示依已确认标准通过组件调用链静态核对。
- FULL Findings 无，必需工程验证缺口无。Trace 获取仍经登录主体和会话归属检查。生成请求 USER 正文经解析器分类，全部 Evidence 不可用时进入现有提示及元数据回退，History/Memory 正文按现有 invalid 分支处理。保留对象判定、顺序、空数组、旧快照、脱敏文本、截断优先级及独立改写历史。
- 复用同一候选上的 SDD-05D STANDARD 复审和定向测试 7/7。SDD-05E 在 Windows x64、Node v24.15.0 下，从 frontend 执行 `node --test 'tests/*.test.mjs'`，12 通过、0 失败、0 跳过。首次从仓库根目录运行全集有一项 Vite SSR 路径解析失败，切换目录后通过。通过的运行伴有 Vite 关闭时依赖扫描诊断。frontend 的 `npm run typecheck` 和 `npm run build` 均退出 0。
- OpenSpec 2.4.1 执行 `openspec validate --all --strict --no-interactive --json`，Change 与 Main Spec 共 2 项通过，0 问题。完整候选 diff 与 Git 空白检查通过。浏览器运行态未执行，组件提示由静态证据覆盖。后端回归、Docker、在线模型和 AI 质量评估不适用于本次局部解析器变更。
- 2.1 的 Checklist 完成条件为严格校验和完整 Change 审查记录。G4 人工验收、同步与归档的授权及归档后复核列于独立归档交接。READY FOR G4: YES。READY TO ARCHIVE: NO。待用户确认行为与现有提示的静态验收证据，并明确授权同步和归档。当前轮次停在 G4。
- **SDD-PILOT-01** 首次 STANDARD 报告和候选标识仅存于会话报告，首次跨会话恢复无法独立确认连续性，测试暂缓且进度保持 0/3。人工提供原报告后补录分支、HEAD、Blob、审查和验证证据。SDD-05D 完成连续性核对，本轮再次匹配同一候选。建议在 SDD-06 统一评估是否将跨会话必要交接证据持久化从可选建议提升为明确要求。

## SDD-05F G4 与归档

- 2026-12-13，用户确认 G4 人工交付验收通过，并授权 Main Spec 同步、Archive、归档后复核及 SDD-05 阶段记录。G3 确认、候选 Blob、七组验收证据及 FULL Review 已复核，无阻塞性 Finding 或必需验证缺口。归档前 READY TO ARCHIVE: YES。
- SDD-05E 完成归档前工程验收。本轮明确 2.1 还包含归档及归档后复核，因此移动前保持 2/3。用户已明确授权在此状态下执行归档，复核完成后关闭 2.1。
- 归档后增量复核通过。Main Spec 保留标题、Purpose、原 Requirement 和六个场景，新增场景与 Delta 一致。归档保留元数据和四类 Artifact，活动列表为空。严格校验通过，最终候选差异与空白检查通过，前端两个 Blob 与 SDD-05E 一致。复用 FULL Review 及既有自动化证据，2.1 完成，归档任务 3/3。
