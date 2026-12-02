# 提醒 · 用户画像 · 引导 · 详细设计（D15–D18 的落地）

> 2026-11-28 · 设计阶段，未写代码

---

## 一、两套调度必须分开

现在只有一个「随机主动唤醒」：`ProactiveScheduler` → `ProactiveWorker`，约 30 分钟一轮，掷骰决定要不要说话。
它回答的是「我现在想不想找你」。

新需求回答的是「**在某件具体的事上，到点必须找你**」。两者语义、触发条件、可靠性要求都不同。

| | 主动唤醒（已有） | 事件提醒（新增） |
|---|---|---|
| 触发 | 周期 + 随机 | 精确时刻 |
| 内容 | 自由发挥 | 与那件事强相关 |
| 调度 | `ProactiveWorker` 周期任务 | `WorkManager` 一次性延迟任务 |
| 失败容忍 | 高（这轮不说没事） | 低（生日不能漏） |
| 频控 | 有（一天几次） | 无（每个事件一次） |

**不合并。** 只共用：通知通道、`FishBrain` 的措辞人格、免打扰时段判断。

---

## 二、`events` 表

| 字段 | 说明 |
|---|---|
| `id` | PK |
| `title` | 事件名（「小美生日」） |
| `kind` | `birthday` / `cycle` / `anniversary` / `custom` |
| `atMillis` | 首次触发时刻 |
| `repeatRule` | `none` / `yearly` / `monthly` / `cycle` |
| `notifyBeforeMin` | 提前多久（由它决定，可 0） |
| `note` | 交给它的上下文（「她不喜欢惊喜」） |
| `ownerPluginId` | 设它的插件 id（宿主/agent 直设则为空）；删插件时据此清理 |
| `createdBy` | `user` / `agent` |
| `lastFiredAt` | 上次触发时间（防重复） |

`repeatRule=cycle` 是特殊值：触发后不按日历推，而是重算下次经期日再排。

---

## 三、它自己决定怎么做

用户只说事实：「我生日 3 月 12 日」「我周期大概 28 天」「下周三提醒我交房租」。
它负责：什么时候提醒、提前几天、说什么、要不要关心。

实现 = 一个工具 + 一个触发回路：

### 3.1 工具 `set_reminder`

```
set_reminder(title, at, repeat?, note?, notifyBeforeMin?)
```
模型自己填 `notifyBeforeMin`（生日可能提前 3 天，交房租提前 1 小时）。

### 3.2 触发回路（event-triggered agent loop）

```
WorkManager 到点
  ↓
读 event + note + 相关画像（生日几岁、经期第几天）
  ↓
FishBrain 跑一轮「带事件的系统提示」：
  「今天是 X 的生日，你之前记着：她不喜欢惊喜。说一句话，20 字内。」
  ↓
产出 → 通知栏（FishNotifier，沿用现有通道）
      → 同时写进聊天记录（她回来能看到，不是一次性丢失）
```

同一事件只跑一次：`lastFiredAt` 落库后重排（yearly → 明年；cycle → 下次预测日）。

### 3.3 免打扰

23:30–08:00 之间触发的事件：
- 不即时通知，顺延到 08:00
- 但「经期关怀」这类不打扰也无所谓的，仍按原时刻静默写入聊天，不响铃

---

## 四、经期与生日

### 4.1 经期

- 经期不预装：用户开口时 agent 现造经期插件；宿主表 `cycles` 与 `CyclePredictor` 先备好
- 用户记录 → 写 `cycles(startDate, periodDays, cycleLength)`；插件被删后重装，宿主按 `cycles` 表对账重建事件
- 预测：最近 3 次 `cycleLength` 均值，不足 3 次用 28
- 自动挂两条 `events(kind=cycle, repeatRule=cycle)`：
  - 经期前 2 天：`过两天你可能会不太舒服`
  - 经期第 1 天：`今天别太勉强`
- 用户每记一次新周期 → 重算预测并重排事件

### 4.2 重要日子

生日、纪念日、自定义日子统一在一张 `important_days` 表里，用 `type` 区分（`birthday` / `anniversary` / `other`）：

- 写 `important_days` + `events(kind 跟随 type，repeatRule=yearly 或 none)`
- `important_days(id, title, type, month, day, year?, note, remindBeforeDays)`；提前量由模型定（默认 3 天）
- 生日触发时带上「第几岁」这个事实，让它说得具体
- 工作区里是预装插件 `com.deepfocus.important-days`，可更新、可删除

---

## 五、用户画像

### 5.1 `user_profile`（单行）

| 字段 | 来源 |
|---|---|
| `city` / `lat` / `lon` | 引导必填 |
| `birthdayMonth` / `birthdayDay` | 选填 or 聊天 |
| `cycleEnabled` / `cycleDefaultLength` | 选填 |
| `quietStart` / `quietEnd` | 默认 23:30 / 08:00 |
| `wakeAt` / `sleepAt` | 选填，影响主动唤醒时机 |

非结构化偏好（「我不喜欢香菜」）继续走现有 `fish_memories`，**不塞进这张表**。

### 5.2 引导流程

现有首次启动 = `FishSelectionScreen`（选装扮 + 起名）。
在起名之后加**一步**：

```
┌──────────────────────────┐
│  你在哪个城市？           │
│  ┌────────────────────┐  │
│  │ 例如：杭州          │  │
│  └────────────────────┘  │
│  用来算你的大肥鱼飞多远   │
│      [ 下一步 ]           │
└──────────────────────────┘
```

- 必填：没有城市就算不出赛博穿越时间
- 不在本地城市表里 → 仍可下一步，距离按 60min 兜底（不阻断引导）
- 之后可在设置里改

`PermissionSetupScreen` 不动。

---

## 六、改动清单

| 层 | 改动 |
|---|---|
| 数据 | 新表 `events` / `user_profile` / `cycles` / `important_days`（合并进 `MIGRATION_18_19`） |
| 领域 | 新 `EventScheduler`（WorkManager 一次性 + 重排）、`EventLoop`（触发时跑 FishBrain） |
| 领域 | `FishToolkit` 只加宿主级 `set_reminder`；`ledger.add` 等业务工具由插件 manifest 声明，不进 `FishToolkit` |
| 领域 | 新 `CyclePredictor`（均值 + 重排） |
| UI | `FishSelectionScreen` 加城市步；设置页加「关于我」 |
| UI | 工作区「提醒」折叠区读 `events` |
| 兼容 | 现有 `ProactiveScheduler/Worker` **不改** |

---

## 七、验收标准

1. 「下周三提醒我交房租」→ 落 `events`，到点通知，通知文案是它本人的口吻
2. 重复触发不会发生：重进 App、重启手机都不重复
3. 生日设 3 月 12 日 + 提前 3 天 → 3 月 9 日触发一次，明年自动重排
4. 经期开启 → 自动挂两条事件，记新周期后预测日更新
5. 23:40 触发的事件不响铃，08:00 补发
6. 引导里必须填城市才能进主界面
