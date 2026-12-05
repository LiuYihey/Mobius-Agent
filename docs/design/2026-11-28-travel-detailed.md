# 赛博旅游 · 详细设计（D1–D9 的落地）

> 2026-11-28 · 设计阶段，未写代码
> 上游：`2026-11-28-companion-agent.md`

---

## 一、状态机

一次专注 = 一次 `Trip`，有五个状态：

```
IDLE ──(开始专注)──> NOT_STARTED ──(elapsed ≥ 15min)──> IN_FLIGHT
                          │                                  │
                          │                                  ├─(elapsed ≥ T-5min)──> PREPARING
                          │                                  │                          │
                          │                                  │                          └─(elapsed ≥ T)──> DELIVERED
                          │                                  │
                          └──────────(用户提前结束)───────────┴──> ABORTED
```

| 状态 | 进入条件 | 用户可见 | 副作用 |
|---|---|---|---|
| `NOT_STARTED` | 专注开始 | 普通专注界面 | 无 |
| `IN_FLIGHT` | `elapsed ≥ 15min` | 单行 `在去 X 的路上` + 细进度线 | 无（不烧 token） |
| `PREPARING` | `elapsed ≥ T-5min` | **外观不变**（仍是「在途」） | 调 LLM 写故事 + 画面 prompt，产物写**临时目录** |
| `DELIVERED` | `elapsed ≥ T` | 慢节奏端上 | 临时产物 commit 进数据库 |
| `ABORTED` | `elapsed < T` 且用户结束 | 一句话说明 | 删除临时目录，**不落库** |

**关键：`PREPARING` 对用户不可见。** 进度线接近满格时文案从 `在去 X 的路上` 换成 `快到了`，
其余不变 —— 不出现「正在生成」这种出戏的字。

`elapsed ≥ T` 且恰好到点 → 按 D4 算 `DELIVERED`。

---

## 二、数据模型改动

### 2.1 新表 `focus_trips`（Room 18 → 19）

一次专注一行，`sessionId` 唯一。

| 字段 | 类型 | 说明 |
|---|---|---|
| `id` | Long PK | |
| `sessionId` | Long | 对应 `focus_sessions.id`，**唯一索引**（防重建后重复跑） |
| `destination` | String | 目的地名 |
| `destinationSource` | String | `user` / `fish` |
| `plannedMinutes` | Int | T |
| `startedAt` | Long | 专注开始时间戳 |
| `state` | String | 上表五态 |
| `storyJson` | String? | 日记（第三步产物），交付后才有 |
| `plotJson` | String? | 故事情节（第一步产物），交付后才有 |
| `reactionJson` | String? | agent reaction（第二步产物），交付后才有；追问时注入上下文 |
| `imagePath` | String? | 交付后的正式图片路径 |
| `createdAt` | Long | |

`takeoffAt / prepareAt / deliverAt` **不存**，全部由 `startedAt + plannedMinutes` 现算 —— 少三个字段，
也就没有「存的值和算的值不一致」这种 bug。

### 2.2 `focus_sessions` 加一列

`plannedMinutes: Int = 0` —— 统计页要能区分「专注了 45 分钟（有目标）」和「随手记的 20 分钟」。

### 2.3 迁移

`MIGRATION_18_19`：建 `focus_trips` + `ALTER TABLE focus_sessions ADD COLUMN plannedMinutes INTEGER NOT NULL DEFAULT 0`。

---

## 三、临时产物：让「中止即作废」成为天然属性

这是 D5 × D8 冲突的解法 —— **不靠删，靠不落库**。

```
开始
 └─ 目的地 + T 定下 → insert focus_trips(state=NOT_STARTED)
      └─ T-5min：故事 + reaction 写进 filesDir/trip_staging/{tripId}/
           ├─ 检测到生图 API key → 同时写好生图 prompt 并在筹备期就把图画好
           └─ 没有生图 key → 不生图，**也不生成 prompt**（省 token，不留无用产物）
                ├─ 到点 → story/reaction/图片 写进正式位置 → DELIVERED
                └─ 提前停 → deleteRecursively(trip_staging/{tripId}) → ABORTED
```

于是中止路径只有一句 `deleteRecursively`，不需要「记住生成过哪些东西再逐个删」。
`trip_staging` 在 App 私有目录，不进相册、不进游历本、用户看不见。

启动时顺手扫一遍 `trip_staging` 下没有对应 `DELIVERED` 记录的目录，全部删掉（防进程被杀留下的孤儿）。

---

## 四、触发与恢复

### 4.1 前台驱动

专注页在前台时，一个协程按 `startedAt` 算下一个时点并 `delay`。
App 本来就在专注期保活（`MobiusGuardService` + 防分心），这是主路径。

### 4.2 重建 / 回到前台

Activity 重建、切走再回来时，**不 delay，直接按 `now` 重算状态**：

- `now ≥ deliverAt` 且库里有未 commit 的 staging → 补 commit 并交付
- `now ≥ prepareAt` 且没筹备过 → 立刻补跑一次筹备
- 已 `DELIVERED` → 不重复生成

这就是为什么状态要落库而不是只放 ViewModel：现有代码用 `SharedPreferences` 记
`last_travel_session`，只解决了「别重复跑」，解决不了「跑到一半被杀怎么办」。

### 4.3 不做的事（本轮）

后台 `WorkManager` 一次性任务兜底**不做** —— 专注场景本来就要求 App 在前台/保活，
先按 4.1 + 4.2 跑通。留作后续里程碑，若实测掉链子再补。

---

## 五、交付的「慢」

节奏表全部由前端编排（D9），不依赖模型输出速度：

| 时间偏移 | 动作 |
|---|---|
| 0 ms | 一句台词淡入（它回来了） |
| 700 ms | 卡片从底部上滑 |
| 1400 ms | 日记正文逐行显示（每行 120ms） |
| 2600 ms | 相片淡入（**只有检测到生图 key 时才有这一步**） |
| 3200 ms | 底部「收下」按钮淡入 |

`LaunchedEffect` 串起来即可，总时长约 3.5 秒，用户可点击跳过。

---

## 六、追问：注入 reaction，不注入日记

**旅行日记的三段式 workflow 保持不变**（用户 2026-11-28 明确要求）：

1. 结合目的地风土/历史/传说/景点 → 生成 **plot 故事情节**
2. 结合当前人格卡 → 生成 **agent reaction**（它读到这趟经历时的反应与感想）
3. 汇总前两步 → 撰写 **日记**

改动只在「什么进聊天上下文」：

- 交付后把**完整的 agent reaction** 推给 `FishBrain` 上下文 → 聊天里追问「那边冷不冷」时，它带着这份 reaction 继续聊
- **日记不进上下文** —— 它短，且已经在界面上给用户看过了，再塞进上下文是浪费
- `focus_trips` 同时存 `plotJson` / `reactionJson` / `storyJson`（日记），追问需要细节时走工具 `trip_detail` 取

---

## 七、失败降级

| 失败点 | 处理 |
|---|---|
| 筹备时 LLM 超时/空返回 | 重试 1 次；仍失败 → 交付时走**规则文案**（「去了 X，那边天气不错」+ 目的地），不阻塞专注结束 |
| 生图失败 | 只交付文字，**不补、不留按钮**（没配生图 key 时本来就没有图，两种情况观感一致） |
| 用户没配 AI | 不进 `PREPARING`，直接跳到普通专注结束（无旅行） |
| 用户没配位置 | bootstrap 强制填，理论上不会有；缺失时按 60min 兜底 |

---

## 八、交互稿（专注页）

### 8.1 出发前

```
┌──────────────────────────┐
│      今天想去哪？         │
│  ┌────────────────────┐  │
│  │ 输入一个地名        │  │
│  └────────────────────┘  │
│      [ 让它自己决定 ]     │
│                          │
│  去京都 · 约 1,900 km     │
│  建议专注  45 分钟  ▾     │   ← 可改：30/45/60/75/90
│                          │
│      [ 开始专注 ]         │
└──────────────────────────┘
```

- 输入地名 → 防抖 400ms → 算距离 → 显示建议档
- 点「让它自己决定」→ 一次短调用拿目的地 → 同样的结果区
- 若已满 15 分钟仍未定目的地，则本趟无旅行（不允许中途补）

### 8.2 未出发（`elapsed < 15min`）

计时器照旧，无旅行元素。

### 8.3 在途（`15min ≤ elapsed < T`）

```
        24:31
     ────────────────     ← 细进度线，低对比度
     在去京都的路上
```

进度线用「在途段」填充（15min → T-5min 映射为 0→100%），筹备期不涨也不显示。

### 8.4 交付

按第五节节奏表播放。

### 8.5 中止

用户点结束 → 确认框文案改为：
`还有 12 分钟就到京都，现在结束这趟就白跑了` → `确定结束`。
结束后一句话：`京都那趟没去成，下次吧。`

---

## 九、改动清单（工程阶段执行）

| 层 | 文件 | 改动 |
|---|---|---|
| 数据 | `FocusSessionEntity` / `AppDatabase` | 加 `plannedMinutes`；新表 `focus_trips`；`MIGRATION_18_19` |
| 数据 | 新 `FocusTripDao` | insert / 按 sessionId 查 / 更新 state / 清理 staging |
| 领域 | `TravelWorkflow` | 拆成「定目的地」与「按已定目的地筹备」两阶段；筹备阶段内部仍是 plot → reaction → 日记三次调用；支持用户指定目的地 |
| 领域 | 新 `TripOrchestrator` | 状态机 + 临时目录 + commit/abort |
| 领域 | 新 `GeoTable`（地名词典 + haversine + 档位） | 约 60 城市 + 20 目的地坐标 |
| 领域 | `FishToolkit` | 加 `trip_detail` |
| UI | `FocusViewModel` | 删掉 `TRAVEL_THRESHOLD_MS` 那条逻辑，改走 `TripOrchestrator` |
| UI | `FocusScreen` | 出发前表单 / 在途仪表 / 交付动画 / 中止文案 |
| 引导 | `bootstrap` | 加「所在城市」必填 |
| 测试 | 状态机纯逻辑单测 | 五态转移 + 边界（恰好 T、T-1s、提前停） |

---

## 十、验收标准

1. 45 分钟专注：15min 出现「在去 X 的路上」，T-5 开始筹备（用户无感），45min 到点按慢节奏交付。
2. 44:59 结束 → 中止，`focus_trips` 无记录，`trip_staging` 为空，游历本无新条目。
3. 45:00 结束 → 交付成功。
4. 交付后杀进程重进 → 不重复生成，卡片仍在。
5. 筹备期杀进程重进 → 状态机按时间补算，不产生重复产物。
6. 没配生图 key：全程不生成 prompt、不生图；交付节奏表里跳过「相片」一步。
7. 交付后聊天追问这趟旅行 → agent 的上下文里有 reaction、没有日记正文。
