# 作者智能接线方案（Author Intelligence Wiring Plan，2026-12-16）

> 新功能线唯一方案文档。规划层维护，执行层只读。
> 目标一句话：**把已经写好的作者智能学习管道接到真实创作决策点上，让「作者智能」分页活起来。**

## 一、定位与问题

「作者智能」（偏好 / 风格核心 / Author DNA / 决策模型）四层资产模型、存储、Facade、UI 读取面**全部已实现**，
但真机库 10 张 Author* 表**全 0**——因为创作链上没有任何一处调用采集入口，学习管道从未被喂过数据。
本线不新造能力，**只做接线**（外加 UI 上已标注「未接入」的写入口补齐）。

## 二、现状盘点（2026-12-16 实测 + 读码）

**已就绪资产**（复用，不重写）：
- 领域模型：`core/model/.../author/AuthorCoreModels.kt:12-129`（Core/Pattern/Candidate/EvidenceLink）、
  `AuthorObservationModels.kt:8-63`（Observation ≠ Evidence，只带决策元数据不带 Story 正文）、
  `AuthorDnaModels.kt:12-172`（DNA/Source/Version/Feature/Lite）
- 存储：`storage/.../repository/AuthorCoreRepository.kt:14-63` + `AuthorCore.sq:12-214`（upsert/get/list/delete/status/evidenceLink/learning/wipe 全查询）
- 应用层：`application/.../author/AuthorCoreFacade.kt:12-110`（Gateway：view/confirm/reject/modify/delete/learning/evidence）、
  `AuthorIntelligenceFacade.kt:13-53`（P16 偏好确认/拒绝、证据采集、AuthorContext 投影）、
  `AuthorCoreUseCases.kt:120-204`（confirmCoreCandidate 晋升 STABLE / rejectCoreCandidate REVOKED / recordCoreEvidence 聚合）、
  **`ObservationCollector.kt:10-61`（record()：持久化 AuthorObservation → 派生 Evidence → 聚合 CoreCandidate，学习核心路径已写好）**
- UI 读取面：`app/desktop/.../ui/pages/AuthorPage.kt:45-221`（authorContextProjection.project() + decisionModelUseCases.decide()，四 Tab 渲染；部分写入/确认/重建入口标注「未接入」）

**决策挂点（采集点候选，接线位置）**：
- 门决策 UI 链：`WriterController.kt:314-388` `approveGate()`（→ workflow.approveDecision() → readContext → runPostCommit）/ `rejectGate()`（→ workflow.reject()）——此处同时可得章节 id、候选上下文、决策结果
- 业务落点：`ChapterWorkflowFacade.kt:161-268`（approve/approveDecision/reject/proposeRewrite）
- diff 统计来源：`WriterFacade.kt:98-109`（候选审查投影 TextDiffer.diff()）；修改链入口 `WriterFacade.kt:223-342`（rewrite → proposeRewrite）

**库证（2026-12-16 只读查库）**：AuthorProfile/Core/CoreCandidate/CorePattern/CoreLearning/DnaVersion/DnaFeature/Observation/Preference/Evidence 全部 0 行；对照组 MemoryEntry 123 / CandidateFact 197（创作链在正常写别处）。

## 三、边界与铁律（违反即判越界）

1. **零新事实源**：Author* 表族已存在，不加表、不加列、不加迁移。
2. **Observation ≠ Evidence、不携带 Story 正文**（模型已定死）：只采集决策元数据（决策类型、来源、章节/会话/候选标识、diff 统计），小说正文不入 Author 体系。
3. **采集 fail-open**：采集失败/异常绝不阻塞门决策与创作链（best-effort，与 Activity 写入同纪律）。
4. **对话记忆 ≠ 事实源** 沿用：AgentConversationMessage 不进 Author 体系。
5. **UI 只调 Application**：接线一律落在 application 层（UseCase/Facade），桌面 UI 不直调存储。
6. **P3 不自动开工**：让 Core/DNA 影响创作 prompt 属产品深度决策，见裁决点 D-AI-1，未裁决不排期。

## 四、阶段计划与单元拆分

### P1 决策观测接线（M-36，首单）
在门决策点调 `ObservationCollector.record()`：
- `approveGate` → decisionType=APPROVED（source=USER_DECISION）
- `rejectGate` → decisionType=REJECTED
- 修改链决议（proposeRewrite 提案的批准/拒绝）→ 同上，metadata 标 rewrite 来源
- metadata 最小集：novelId / chapterId / sessionId / candidate 标识 / diff 统计（新增/删除行）
- fail-open 语义 + 采集点选位（建议 application 层 ChapterWorkflowFacade 决议函数内，UI 与业务双链各决议路径全覆盖）
- 验收：决策一次 ⇒ AuthorObservation +1、Evidence 派生、CoreCandidate 聚合可见；拒绝路径同；采集抛异常时决策照常成功；Gate 既有用例零回退

### P2 采集面扩全 + UI 写入口补齐（M-37）
- AuthorPage 标注「未接入」的入口接线：Core 候选确认/拒绝（confirmCoreCandidate / rejectCoreCandidate）、DNA 重建（文本分析 → AuthorDnaVersion）
- 观察范围裁决点 D-AI-2（见下）
- 验收：UI 上确认候选 ⇒ STABLE Core 落库并 supersede 旧 Core；DNA 重建 ⇒ 新 Version + Feature 行

### P3 影响创作（M-38，**裁决后才立项**）
- 可选方向：Core/DNA 注入 ContextPack 或写作 prompt（风格参考）
- 裁决点 **D-AI-1**：AI 参考作者风格的深度（不参考 / 只参考 STABLE Core / Core+DNA 全量）——用户拍板，默认后置

### 裁决点汇总
| 编号 | 内容 | 状态 |
|---|---|---|
| D-AI-1 | P3：Core/DNA 是否影响创作 prompt 与深度 | 待裁决（P1/P2 不受阻） |
| D-AI-2 | 观察范围：只门决策（P1 默认）vs 扩及编辑器行为（保存/回退/手动改写） | 待裁决（P2 时定） |

## 五、验收规则（对齐 qianyan-loop §10.7）

每单元对账八条：① 契约正确 ② 实现完成 ③ 自动化测试通过 ④ **真实调用链成立（真机决策一次看库行长出来）** ⑤ 符合架构边界（本文件 §三逐条） ⑥ 不影响既有创作流程（门决策语义零变化、fail-open） ⑦ 零新事实源 ⑧ 有失败/降级路径（采集失败不阻塞）。

## 六、风险与不做的事

- 采集噪声：反复点「拒绝→重发→批准」会产生多条 Observation——属真实决策流，不清洗；聚合逻辑（Evidence→CoreCandidate 阈值）已有既有实现。
- 不做：多 Agent、后台学习任务、LLM 提炼 DNA（DNA 重建先用既有文本分析实现，不够再立）；不改门语义；不动 WorkingDraft 内存语义。
