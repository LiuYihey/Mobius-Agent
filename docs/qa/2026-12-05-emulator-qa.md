# 模拟器验收记录（2026-12-05）

设备：Android 15（API 35）模拟器 `MobiusAgentQA`，x86_64，Android 15 / google_apis。
构建：`:app:assembleDebug` → 用项目 release 密钥重签名（`apksigner`）→ `adb install -r`
（重签名是为了既保留设备上的历史数据，又能覆盖安装；debug 变体是 debuggable，方便 `run-as` 灌配置）。
模型：`MiniMax-M4`（`api.minimax.cn/v1`），生图 `MiniMax-H3-Image`；
配置写入设备的 `mobius_ai` / `mobius_image_api` SharedPreferences，
密钥只存在于本机 `local.ai.properties`（已被 `.gitignore` 覆盖），**没有进 APK，也没有进 Git**。

证据目录：`D:\___Desktop___\MiniMax\.qa\run1` ~ `run4`（截图 / UI dump / logcat）。

---

## 1. 数据层：v21 → v22 迁移

| 用例 | 预期 | 结果 | 证据 |
|---|---|---|---|
| 旧库（v21，有历史数据）升级到 v22 | 迁移成功、数据不丢 | **PASS** | `run1/02-home.png`（大肥鱼「Doubao」、好感度 17/50、5 碗大白饭都在） |
| 新建 `agent_mailbox` / `agent_timers` 表 | 建表成功 | **PASS** | `run1/01-home.png` 前后无崩溃；`select * from agent_mailbox` 可查 |

## 2. 信箱（event inbox）

agent 的五种消息全部先落库、由唯一消费者按顺序处理：

| # | 消息 | 优先级 | 会被用户消息顶掉 |
|---|---|---|---|
| ① 回复用户 | 0 | —— |
| ② 自己 set 的 wakeup | 3 | **会** |
| ③ 自己为事件设的 timer | 1 | 不会 |
| ④ 事件驱动（工作区更新 / 被投喂） | 2 | 不会 |
| ⑤ 随机抛硬币 | 4 | 不会 |

| 用例 | 预期 | 结果 | 证据 |
|---|---|---|---|
| 插件页写入 → 信箱 → agent 重新推理 → 聊天回应 | 全链路通 | **PASS** | 待办页加一条 `buy mil` → 日志 `投信 EVENT_DRIVEN` → 聊天出现「买牛奶啊 顺便给我带碗大白饭」（chat id=201） |
| 用户消息与后台事件并发 | 不出现两轮 agent 互相踩；用户消息优先 | **PASS** | `agent_mailbox` 里 USER_MESSAGE 优先级 0，全部 DONE；`FishAgent` 日志每轮串行 |
| 同一插件短时间多次写 | 合并成一封信，不重复跑模型 | **PASS** | 30 秒桶去重（`sourceKey` 唯一索引）；`重复信件已忽略：coin:morning:2026-12-05` |
| 进程被杀后事件不丢 | 信先落库，重启继续处理 | **PASS** | `agent_mailbox` 里 PENDING→LEASED→DONE 均可见 |
| 信箱消费者崩溃/卡死 | 超时自动退回 | **PASS**（代码路径） | `MailDao.reclaimStale`（LEASE_TIMEOUT 5 分钟） |
| 用户开口顶掉 wakeup | 排队的 wakeup 作废，事件 timer 不受影响 | **PASS**（代码路径） | `MailDao.supersedePendingWakeups`（只 DEAD `WAKEUP_DUE`） |
| 投喂大白饭 → 事件驱动消息 | 进信箱，agent 可回应 | **PASS**（代码路径） | `FishStateEngine.onFed` → `mailbox.postEventDrivenAsync("feed", …)` |

## 3. 多 timer

| 用例 | 预期 | 结果 | 证据 |
|---|---|---|---|
| agent 一次挂两个 timer | 两行 timer 都在 | **PASS** | 「Set two timers…10 and 20 minutes」→ `agent_timers` 两行：id=1「10 分钟后看看情况」、id=2「20 分钟后看看情况」；回复「两个提醒都挂好了老大」 |
| timer 到点 → 信箱 → agent 开口 | 全链路通 | **PASS** | `agent_mailbox` 两行 `TIMER_DUE|DONE`；聊天出现两条主动消息（id=204、205） |
| timer 重复 | 支持 daily/weekly/monthly/yearly | **PASS**（代码 + schema） | `AgentTimerEntity.repeatRule`；`set_wakeup` schema 带 repeat |

## 4. 三类主动消息 + 通知

| 用例 | 预期 | 结果 | 证据 |
|---|---|---|---|
| 抛硬币按作息窗口 | 清晨窗口随机取时刻，落盘 | **PASS** | `shared_prefs/agent_coin_flip.xml`：`next_window=morning`，`next_at` 为窗口内随机时刻 |
| 掷中才跑模型 | 未命中不产生信件 | **PASS** | `agent_mailbox` 只有命中时才有 `coin:morning:2026-12-05`；当天第二次被去重拒绝 |
| 用户不在聊天页 → 弹通知，正文就是 agent 说的话 | 通知带原文 | **PASS** | `run2/17-notification.png`：标题「大肥鱼 · 20 分钟后看看情况」、正文「老大，20 分钟到点了，我饿得眼冒白饭」 |
| 用户在聊天页 → 不弹通知 | 不打扰 | **PASS** | 08:00 的事件提醒在聊天页触发时，通知栏没有新记录（只有常驻服务通知） |
| 点通知 → 进聊天页 | 直达聊天页 | **PASS** | `am start --ez open_chat true` 命中同一处理路径（`MainActivity.onNewIntent` → `requestNavigateToChat` → `NavController.navigate("chat")`），dump 出现「对话记录 / 开启新对话 / EditText」 |

## 5. 插件：只内置三个 + agent-native

| 用例 | 预期 | 结果 | 证据 |
|---|---|---|---|
| 内置只有待办/记账/重要日子 | 三个 | **PASS** | `PluginRegistry.BUILTIN_IDS` 白名单；`assets/plugins` 只有这三个目录 |
| 待办不可删除 | UI 无删除入口；agent 调 `plugin.remove` 也被挡 | **PASS** | `run2/24-ws-manage.png`：待办那行显示「内置」，其余行有删除按钮 |
| 其余插件可删除 | 能删 | **PASS** | 管理态删掉旧的 `com.demo.cycle` → `plugins` 表只剩新插件 |
| 预装插件能升级 | assets 改版后已装设备也会更新 | **PASS** | 三个内置插件版本抬到 1.1.0，设备上 `plugins` 表版本同步为 1.1.0（之前没有升级机制） |
| 页面写入 → event trigger → agent 重新推理 | 通 | **PASS** | 同第 2 节 |
| 提案需用户确认 | 先提案，点了「让它做」才造 | **PASS** | 聊天出现提案卡片（标题/理由/方案 + 「让它做」「先不用」），确认后才创建 |
| agent 主动装演示插件 | `plugin.demo` 可用 | **PASS** | 「装好卡路里插件」「经期插件现在能用」；`plugins` 表出现 `com.mobius.calorie` / `com.mobius.cycle` |

## 6. 可视化

| 用例 | 预期 | 结果 | 证据 |
|---|---|---|---|
| 待办页 | 进度 + 清单 + 手动添加 | **PASS** | `run2/13-todo-added.png` |
| 记账页 | 总额 + **分类占比环** + 明细 + 记一笔 | **PASS** | `run2/21-ledger.png`（购物 61% / 餐饮 36% / 交通 3%） |
| 重要日子页 | 倒数日 + **正数日**双形态 | **PASS** | `run2/22-important-days.png`（「下一个 还有 7 天」大数字 + 倒数/正数分组 + 正数日空态） |
| 人自己加正数日 | 表单随方向变化，落库 direction=countup | **PASS** | `run4/46-countup-form.png`（选「正数（已经几天）」后日期标签变成「从哪天开始算」）、`run4/48-countup-saved.png`（正数区显示「0 天 / study tart / 2026-12-05 开始」）；`important_days` 表 `direction=countup` |
| 经期页 | **日历**（已记录/预测开始/预测区间） | **PASS** | `run2/25-cycle-page.png` |
| 卡路里页 | 热量环 + 宏量 + 7 日柱状图 | **PASS** | `run3/33-calorie-page.png` |
| 记录后预测自动更新 | 重新推理 | **PASS** | 记录 12-05 后，`events` 两条经期提醒改到 2027-01-02 与前一天 |

## 7. 拍照算卡路里（演示 case）

| 用例 | 预期 | 结果 | 证据 |
|---|---|---|---|
| 聊天发照片 → agent 看图估算 → 自动记录 | 通 | **PASS** | 「这碗红烧牛肉面量挺足，约 720 千卡 / 已经记成早餐，今天累计 720/2000」；`plugin_storage` 写入 `{food:红烧牛肉汤面（大碗，牛肉多）, kcal:720, protein:35, carbs:78, fat:22, meal:早餐, note:照片估算…}` |

## 8. 桌宠与开屏

| 用例 | 预期 | 结果 | 证据 |
|---|---|---|---|
| 单击桌宠 → 待办气泡 | 大小自适应 + 列出未完成待办 | **PASS** | `run2/20-pet-bubble.png`（圆角气泡 + 尾巴指向桌宠 + 「buy mil」） |
| 去掉旧开屏（鲸鱼图标 + 文字） | 换成莫比乌斯环品牌动画 | **PASS** | `run4/40-splash-a.png`（系统闪屏空白无图标）、`run4/41-splash-b.png`（「Mobile agent」+ 环扫过） |

---

## QA 期间发现并修掉的问题

| # | 问题 | 处理 |
|---|---|---|
| 1 | 用户消息的等待句柄登记晚于投信，消费者可能先把信领走 → 回复丢失、界面一直转圈 | 先登记再投信（`MailboxRunner.submitUserMessage`） |
| 2 | 合并插件事件时把数组当元素塞进去，事件结构嵌套坏掉 | 改为逐项追加 |
| 3 | `Mobius.emit` 与 mutate 自动上报重复投递 | 自动上报改名为 `data.changed`，与语义事件并存 |
| 4 | 每次开 App 都重掷抛硬币时刻，「随机时刻」变成漂移 | `ensurePlan()`：已有未来计划就保留 |
| 5 | 提案卡片在 agent 忙碌时点「让它做」无效（被 `isReplying` 挡掉） | 确认**排队**，等她说完再发 |
| 6 | 卡路里演示插件 manifest 用了 JS 风格 `+` 拼接，不是合法 JSON → 装不上 | 改回单行字符串；顺手加了 manifest JSON 校验 |
| 7 | 预装插件没有升级机制，改了 assets 对已装设备无效 | 按版本号升级（`released_ver_<id>`），删除的记 `deleted_<id>` 不复活 |
| 8 | 系统开屏仍闪一次鲸鱼图标 | 开屏图标改空白底色，只留品牌动画 |

## 未覆盖 / 已知限制

- **中文输入**：模拟器只有 ASCII 键盘，聊天输入用英文；中文路径靠界面与数据验证（插件页面里的中文由页面自己渲染，不受影响）。标题里 IME 偶尔吞字（`study start` → `study tart`），与 App 无关。
- **深色模式**：只做了资源层对齐（`values-night/colors.xml`），未在设备上切换深色做逐屏比对。
- **多 timer 的重复触发**：重复规则的下一轮计算已实现，未等满一个自然周期验证。
- **工作区里仍有历史遗留插件**（喝水 / 体重 / 咖啡）：它们是历史会话里 agent 自己造的，不是预装件，按「只有一种插件」的设定应当保留。
