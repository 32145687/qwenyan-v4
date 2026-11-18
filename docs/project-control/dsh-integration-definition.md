# 千言 × DSH 本体接入 · 定义文件（v1 草案，2026-11-17）

> ⚠️ **状态：已归档（2026-11-18）**——D-E 裁决选定「自研深化 + MCP 生态」路线，本文件所述
> 「DSH 本体 JSON-RPC 接入」方案被 `agent-base-plan-20261118.md` 取代。本文件连同 00R 摸底
> 报告留档，未来通用平台需求触发时可重启评估。以下原文仅供历史参考。

> 状态：**草案**——经用户确认后成为 DSH-13 spike（POC）的执行依据；确认前不接入任何生产路径。
> 依据：DSH-00R 摸底报告（dsh报告\DSH-00R-T-DSH-PROBE-20261117-报告.txt）+ 既有 Runtime 契约
> （docs/project-control/dsh-runtime-contract.md）+ 用户诉求「要生态、要通用底座，解决任务分配和工具调用」。

---

## 一、一句话定义

**千言 = 小说领域智能产品（保留全部七相位语义、数据治理与 Human Gate 主权）；DSH 本体 = 通用
Agent Runtime 子进程（agent-loop / 工具 / 会话 / 流式 / 权限协议全由它原生提供）；两者经
stdio JSON-RPC 通信，千言的 Runtime Adapter 从「内存假件」换成「DSH 本体客户端」。**

## 二、目标与非目标

**目标**
1. 继承 DSH 生态：MCP、subagent、上下文压缩、会话持久化、技能体系直接可用（不再自研）；
2. 任务分配与工具调用交给 DSH agent-loop（模型按需申请工具，预算/超时/沙箱由 DSH 策略管）；
3. 千言侧数据投影不变：AgentSession / Activity / ToolCallLog / 对话记忆照常由千言记录与展示。

**非目标（本定义明确排除）**
- DSH 直接写入 Canonical / 正式 Draft（铁律③：产出只作为候选回传，门在千言）；
- 替换千言 provider 层的既有用途（写作链非流式路径保持可用）；
- 一次性替换全部自研单元（替换范围由 spike 事实决定，新裁决点 D-E）。

## 三、进程拓扑

```
千言桌面进程（Kotlin）                      DSH 本体进程（Node，子进程长驻）
┌────────────────────────────┐   stdio    ┌──────────────────────────────┐
│ DshJsonRpcRuntime          │ ──请求───▶ │ dsh --profile minimal        │
│  （实现既有 DshRuntime 接口）│            │  ├ dsh-agent-loop（编排）     │
│ RuntimeEventMapper         │ ◀─通知──── │  ├ dsh-llm-deepseek（流式）   │
│  → Activity/ToolCallLog    │            │  ├ dsh-tool-*（原生工具）      │
│ 审批 UI（Human Gate）       │ ──应答───▶ │  ├ dsh-session-persistence   │
│ WorkingDraft → Gate→Commit │ ◀─result── │  └ dsh-mcp-client（生态）     │
└────────────────────────────┘            └──────────────────────────────┘
生命周期：任务首用时 spawn；空闲超时/退出时收尾；崩溃 → 重启 + 会话恢复（DSH 持久化）。
```

**选型**：stdio JSON-RPC 长驻（`dsh-sdk-jsonrpc-server` + `dsh-sdk-protocol`）。
理由：会话建立/任务下发/事件通知/权限应答都需要**双向多轮通道**，单发 headless 只覆盖一次
问答；minimal 档已含 JSON-RPC + DeepSeek 适配 + 持久 shell + JSONL 会话，是最小自洽形态。

## 四、协议契约（四组消息；方法名以 dsh-sdk-protocol 类型定义为准，spike 第一步核对）

| 组 | 方向 | 消息（示意形状） | 千言侧动作 |
|---|---|---|---|
| 会话 | 请求/应答 | `session.open / close / resume` | DshSessionStore 投影（复用既有表） |
| 任务 | 请求/应答 | `task.dispatch(input, allowedTools, budget)` | 生成 runId、登记取消令牌 |
| 事件 | 通知（DSH→千言，流） | `event(kind, name, detail, resultCount?, ok?)` | RuntimeEventMapper → Activity/ToolCallLog（DSH-08 已建） |
| 权限 | 双向 | `permission.request` ⇄ `permission.respond(APPROVED/DENIED/TIMEOUT)` | 转千言审批 UI；判定权在千言 |
| 结果 | 应答/通知 | 候选文本回传 | 只进 WorkingDraft → Human Gate（铁律③） |

流式：模型增量经 DSH 事件通知转发（或 stream 增量通知组），千言侧 onDelta 管道（DSH-07 已建）消费。

## 五、千言侧组件改造清单

| 组件 | 现状 | 接入后 |
|---|---|---|
| `DshRuntime` 接口 | 不变 | 不变（契约复用） |
| `InMemoryDshRuntime`（假件） | 保留 | 保留（测试用） |
| **`DshJsonRpcRuntime`（新增）** | — | 进程管理（spawn/健康/收尾）+ JSON-RPC 收发 + 事件翻译 |
| `DshSessionStore` | 落 AgentSession 表 | 不变（openOrCreate/activate/finish 由 dispatch 生命周期驱动） |
| `RuntimeEventMapper` | 已建 | 不变（事件 → Activity/ToolCallLog） |
| `DshToolCatalog` 四件 | 契约冻结 | 注册为 **DSH 自定义工具**（经 profile/patch 或 MCP 暴露给 agent-loop） |
| `AgentRunCancellation` + 停止按钮 | 已建 | 令牌置位 → 发取消请求（或终止任务） |
| NovelAgent 七相位 | 进程内编排 | **编排职责迁移由 spike 事实决定（D-E）**：A=DSH loop 跑全任务、千言出 skill/工具；B=DSH 仅作执行层、NovelAgent 保留编排。spike 两种都探 |

## 六、安全与主权边界（红线，全程不变）

1. **千言给 DSH 的工具只有只读四件** + DSH 原生工具按需白名单（bash/文件类默认不给；
   dsh-sandbox-* 策略包可配）；写路径工具永久禁入（D-B 冻结）；
2. DSH 产出一律是**候选**——Canonical 写入只有千言 Change Layer 一条路；
3. 权限判定权唯一在千言（DSH permission 只等应答）；
4. 对话记忆 ≠ 事实源；DSH 侧会话文件是它自己的存储，千言侧 Activity/AgentSession 投影照常；
5. 凭据：DSH 账号文件（.credentials.yaml 等）千言**不读取不解析**；模型 key 共配见 §七。

## 七、账号与模型共配（spike 第一优先确认项）

- DSH 本体自带 DeepSeek 账号登录态（dsh-deepseek-account / dsh-llm-deepseek-api-key 包）；
- 待确认：① 千言能否把 provider 层已有的 API Key 注入 DSH 配置（避免双账号）；② 模型选择
  （flash/pro）由谁定（建议：任务下发参数携带，DSH 侧 profile 提供）；③ 计费归属与用量账本
  （千言 usage.json 的 token 记录在 DSH 路径下如何对齐——可能需要读 DSH 的 token-meter 事实）。

## 八、阶段计划

| 阶段 | 内容 | 验收 | 状态 |
|---|---|---|---|
| **DSH-13 spike（POC）** | ① 协议核对（读 dsh-sdk-protocol 类型定义，产出真实方法名表）② spawn `dsh --profile minimal` 起子进程 ③ JSON-RPC 跑通「open → dispatch → 收事件 → 收结果」最小回路 ④ 账号共配确认 ⑤ 产出 spike 报告 + 真实方法名表 | 最小回路真跑通 + 事件可观测 + 账号方案明确 | **下一步** |
| D-E 裁决 | 依据 spike 事实决定：编排归属（§五 A/B）+ 替换范围与批次 | 用户裁决记录 | 待 spike |
| DSH-11 Permission 翻译 | DSH 权限请求 ↔ 审批 UI（协议层） | 请求/应答/超时/取消 ≥4 例 | 待 D-E |
| DSH-10D 空结果短路 | 自研 loop 的空观察提前收敛（若保留自研路径） | 重复查询不再发生 | 待 D-E |
| DSH-12 里程碑回归 | 真机全流程 + 完整 Mimosa 审计（D-A）+ 铁律逐条 | 真机全绿 | 收口 |

## 九、风险与开放问题

1. **协议版本 0.2.0-rc.2**：rc 版协议可能变动——spike 锁定版本号，升级走变更记录；
2. **账号共配**：若 DSH 强制自有账号登录且无法注入 key → 千言双账号并行（成本与体验问题，
   spike 第一项确认）；
3. **Windows 进程管理**：子进程 spawn/优雅收尾/崩溃重启（node child_process 语义）；
4. **编排归属**（§五 A/B）是最大架构变量——spike 两种形态都探再裁（D-E）；
5. 七相位语义迁移若走 A：千言的 skill（规划/写作/评审 prompt 链）需封装为 DSH skill 包——
   工作量在 spike 后评估。

## 十、纪律

- 本定义文件是**设计与计划**，不构成完成事实；一切「已接入」结论以 spike/后续单元的对账为准；
- 每阶段仍走 qianyan-loop：提示词先行 → 实施 → Gate → 真机 → 报告 → 用户对账；
- 修改本定义 = 新裁决（D-E 及后续），须用户点头并记录于任务树。

（定义文件 v1 完）
