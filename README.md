<img src="./docs/screenshots/agent-paradigm-art.gif" alt="Mobius Agent" width="100%" />

<p align="center">
  <strong>Mobius Agent · 一只住在手机里、会自己造工具的大肥鱼 Agent</strong><br/>
  <sub>专注 · 养成 · 对话 · 工作区</sub>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-2.x-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/License-MIT-blue" alt="MIT" />
</p>

<p align="center">
  <a href="https://mobiusai.traesite.cn/">官网</a>
  ·
  <a href="https://github.com/LiuYihey/Mobius-Agent/releases/latest">下载 APK</a>
  ·
  <a href="#agent-设计范式">Agent 设计范式</a>
</p>

---

## 它是什么

**Mobius Agent** 不是一个「会聊天的番茄钟」。

它是一只真正住在你手机里的大肥鱼：

- 你专注，它才有大白饭；你投喂，它会长大、换称号、解锁人格卡。
- 你找它聊天，它会用自己的性格、记忆和此刻的状态回应你。
- 你让它干活，它会先提出方案；你确认后，它在后台造好插件、跑完自检，再告诉你结果。

> 名字里的 **Mobius**，来自莫比乌斯环：
> 工作和对话是同一条带子的两个面，分开，但永远连着。

## 给大肥鱼完整的一生

首页管状态、投喂和成长；聊天里有性格、记忆、表情包和主动消息；发一张照片给它，它也能真的看见。

<table>
  <tr>
    <td width="33%" align="center"><img src="./docs/screenshots/home.png" width="100%" alt="首页" /><br/><sub><b>首页</b><br/>专注与投喂</sub></td>
    <td width="33%" align="center"><img src="./docs/screenshots/chat-image.png" width="100%" alt="识图" /><br/><sub><b>识图</b><br/>旅行照片</sub></td>
    <td width="33%" align="center"><img src="./docs/screenshots/chat.png" width="100%" alt="对话" /><br/><sub><b>对话</b><br/>主动发送消息和表情包</sub></td>
  </tr>
</table>

## 选择好目的地就出发

每专注 30 分钟攒 1 份大白饭，背包最多存 5 份；选择目的地后它就开始这趟赛博旅行，最后 10 分钟在暗处写故事和日记，到点把旅程、日记和生成成功的相片交给你。游历本收好每一趟的日记和插画，随时可以翻回去看。

<table>
  <tr>
    <td width="33%" align="center"><img src="./docs/screenshots/focus.png" width="100%" alt="专注" /><br/><sub><b>专注</b><br/>全屏旅行影像</sub></td>
    <td width="33%" align="center"><img src="./docs/screenshots/focus_end.png" width="100%" alt="旅行交付" /><br/><sub><b>旅行结束</b><br/>故事、日记与相片</sub></td>
    <td width="33%" align="center"><img src="./docs/screenshots/travel.png" width="100%" alt="游历本" /><br/><sub><b>游历本</b><br/>日记与插画</sub></td>
  </tr>
</table>

## 大肥鱼会工作

聊天只是入口。它会记住你，会替你把活干完，也能按你的偏好换一副人格；桌宠可以拖动和调整大小，双击就把今天还没完成的待办带到桌面上。

<table>
  <tr>
    <td width="33%" align="center"><img src="./docs/screenshots/workspace.png" width="100%" alt="工作区" /><br/><sub><b>工作区</b><br/>待办、提醒与造新插件</sub></td>
    <td width="33%" align="center"><img src="./docs/screenshots/agent-doing.png" width="100%" alt="干活" /><br/><sub><b>干活</b><br/>造插件 · 记账 · 提醒</sub></td>
    <td width="33%" align="center"><img src="./docs/screenshots/pet.png" width="100%" alt="桌宠" /><br/><sub><b>桌宠</b><br/>双击出现今日未完成的待办</sub></td>
  </tr>
</table>

## 缺什么，就让它造什么

工作区不是一屏写死的功能——**你需要什么功能，就让它造什么功能**。缺喝水打卡、缺一个只有你会用的东西，直接跟它说：它当场写插件、装进工作区、跑一遍布局自检，不满意就改，改坏了还能回到上一版。待办、记账、重要日子、体重都已内置，新需求可以继续长成插件。

它想给你造新东西时，会先**提出来问你**：要不要一个「喝水打卡」？你点「让它做」，它就开始创建；点「先不用」，这张建议卡就会收起。

<table>
  <tr>
    <td width="33%" align="center"><img src="./docs/screenshots/important-days.png" width="100%" alt="重要日子" /><br/><sub><b>重要日子</b><br/>倒数日 + 正数日</sub></td>
    <td width="33%" align="center"><img src="./docs/screenshots/ledger.png" width="100%" alt="记账" /><br/><sub><b>记账</b><br/>自动归类 + 手记</sub></td>
    <td width="33%" align="center"><img src="./docs/screenshots/weight.png" width="100%" alt="体重曲线" /><br/><sub><b>体重曲线</b><br/>趋势记录</sub></td>
  </tr>
</table>

> 工作区是人和它共用的：人和 agent 读写同一份数据，谁都能添一笔。页面按用途使用不同色系，待办是雾蓝、记账是薄荷、重要日子用暖桃与冷青区分倒数和正数。

## 陪伴不是提示词装饰

- **人格卡**：内置 6 张，按好感度自动换卡，也可以自己写一张。
- **记忆**：只记你反复露出来的喜好、习惯、身份、态度和工作方式，不记「今天做了什么」这类流水账；抽出来就直接记住，删对话会一起删记忆。
- **好奇**：会挑合适的时机问一句你是个什么样的人、喜欢什么、最近在忙什么，一次只问一件，不查户口。
- **状态**：会饿、会困、会自己选一个状态词显示在首页胶囊上。
- **常驻主动消息**：随机、自己安排的 wakeup、事件 timer、工作区/投喂事件和用户回复统一进 mailbox；抛中或事件命中后就开口，不再让模型决定是否沉默。
- **表情包**：按语境自己挑，不是关键词匹配。
- **图片对话**：发一张图，它真的能看到图，而不是只收到一个文件路径。

## Agent 设计范式

它不是「一个聊天框 + 一堆工具」。下面七条设计线，是 Mobius Agent 真正的地基。

### 1. 会话 / 对话分离

<img src="./docs/screenshots/agent-paradigm-session-dialog.svg" width="100%" alt="会话与对话分离" />

每一轮先由当前人格直接回应。人格卡、用户画像、相关记忆和近期对话固定进入上下文，普通闲聊在这条首轮路径上结束；查资料、记数据都能在首轮内直接调工具完成，再回答。

需要创建、修改、提醒或插件任务时，它先给出一句自然回应；造插件或改插件在这一轮只能提一个提案（`plugin.propose`），对方点「让它做」后才进后台 loop。完整工具在后台按需加载，内部正文、工具调用、自检数字和执行轨迹不会显示在聊天里。任务结束后，只有值得追加的结果才通过 `report_to_user` 成为一条 `REPORT` 消息；草稿没测过、没推送时闸门会拒绝汇报，更新首页状态这类隐藏操作不需要汇报。

工具过程落在独立的 `agent_work_logs`；聊天页读取 `chat_messages` 中的 `CHAT`、`REPORT`、`PROACTIVE` 等可见消息。追问上次操作时，`work_history` 才会显式检索少量工作记录。

### 2. Personal Agent 的上下文管理

<img src="./docs/screenshots/agent-context.svg" width="100%" alt="Personal Agent 上下文管理" />

会话可以切换，记忆不会随新会话归零：最近 6 个其它会话中，最多 4 段非空摘要组成跨会话索引，每段截取前 500 字，按最近活动时间挑选。自动记住的内容保存在记忆页，可置顶或逐条删除；新记忆只保存稳定的身份、偏好、习惯和持续安排，并统一用「对方……」表达。更老的聊天原文不全部塞回提示词，`chat_history` 按关键词取回少量相关记录。

当前会话只保留压缩水位之后的最近原文，条数和字符量任一接近预算就提前压缩，并始终留下最近一段对话。摘要调用不设输出上限：模型自己决定写多长，不再被固定 token 预算掐断。

工具详细接口、插件数据协议和场景提示不做全量累积：首轮只给只读能力、插件提案和已有插件的数据接口，`context.wiki`、`plugin.guide`、`plugin.skill`、`plugin.update.skill` 在需要时读取，写草稿与推送这类工具只在后台阶段展开。每轮的工具调用、工具结果以及最终回复的思考内容会作为**隐藏 transcript** 随该条助手消息落库，下一轮原样回放给模型，保证多轮工具协议与 interleaved thinking 连续；聊天页不显示这些隐藏内容。`agent_work_logs` 仍不会自动进入下一轮，只有 `work_history` 在明确复盘时取回少量记录。

### 3. 常驻主动 Agent

<img src="./docs/screenshots/agent-paradigm-proactive.svg" width="100%" alt="常驻主动 Agent" />

它的五种消息**全部先进同一个信箱（mailbox）**，由唯一一个消费者按顺序处理 —— 这样两个事件同时到也不会跑出两轮互相踩的 agent，尚未领取的信在进程重启后仍会保留。

| # | 消息 | 触发源 | 优先级 | 会被用户消息顶掉吗 |
|---|---|---|---|---|
| ① | **回复用户** | 聊天页发消息 | 0 | —— |
| ② | **自己 set 的 wakeup** | 它说「我等会儿再看一眼」 | 3 | **会**：用户一开口，它就别插嘴了 |
| ③ | **自己为事件设的 timer** | `set_reminder`：生日、交房租、重要日子 | 1 | 不会（不能漏的事） |
| ④ | **事件驱动** | 工作区状态更新 / 被投喂了大白饭 | 2 | 不会 |
| ⑤ | **随机抛硬币** | 按作息窗口掷一次：清晨 7-9、中午 11-14、傍晚 17-20、深夜 23-1 | 4 | 不会 |

信箱的规矩有四条：**先落库再处理**、**一个信箱同一时刻只有一个活跃 worker**、**一次只领取一封信**、**同一来源短时间内的多次变化合并成一封**。停止生成会取消当前用户轮，而不是只清空界面；进程中断后，已开始执行的用户消息不会整轮自动重放，避免重复插入用户消息或重复执行写操作。wakeup 还在排队时会被用户消息直接作废；事件 timer、事件驱动和随机消息不作废。

是否开口由触发层决定：随机抛硬币命中、wakeup 或事件到点、工作区/投喂事件抵达，这一轮就直接生成并送出一句话；模型没有「保持沉默」或「要不要回复用户」的分支。空回复、未配置 API 或暂时故障时不伪造一句聊天消息，这一轮安静结束。③④⑤ 主动说话时，若用户不在聊天页，同一句话会原样进通知栏 —— 不用点开就知道她说了什么。

### 4. 专注 → 目的地 → 旅行

<img src="./docs/screenshots/agent-paradigm-travel.svg" width="100%" alt="专注与赛博旅游 workflow" />

一次专注只走一趟。出发前，目的地可以由用户指定，也可以交给本地随机：景点池以国内城市和山水为主，兼顾少量国外目的地；去过的地方会降低抽中权重，但不会被永久排除。

目的地决定建议时长 T（20 / 30 / 40 / 50 / 60 分钟）：周边城市约 20 分钟，国内远端约 30 分钟，短途跨国约 40 分钟，东南亚和海岛约 50 分钟，极地或跨洲目的地约 60 分钟。没有可用距离或模型建议时显示 40 分钟，界面不出现“兜底”提示；趣味地点也可由 agent 建议 40–60 分钟。所有时长出发即进入旅途；最后 10 分钟开始筹备故事和画面，到点才端上来。生成顺序为 plot → reaction → 日记，心情和结尾由具体经历自然展开。生图 Key 不可用、请求失败或返回空图时只跳过相片，文字日记照常交付。提前结束则整趟作废，不进游历本。旅行故事、日记与相片只在交付页和游历本里呈现，不往聊天里写固定播报。

### 5. 好感度与人格卡

<img src="./docs/screenshots/agent-paradigm-affinity.svg" width="100%" alt="好感度与人格卡" />

好感度是唯一的成长数值，只涨不跌。来源只有两个：专注时长（主路径）和喂一次大白饭 +1（次路径）。喂饭的量级刻意压低，不能替代专注。

六个里程碑（0 / 10 / 50 / 100 / 200 / 350）一一对齐六张内置人格卡。跨档时自动切到新卡，用户对旧卡的改动作为覆盖层继续叠加；也可以手动切回任何一张已解锁的卡。记忆跨卡保持一致：换的是语气，不是脑子。

### 6. GenUI 与工作区插件

<img src="./docs/screenshots/agent-paradigm-genui.svg" width="100%" alt="GenUI 与工作区插件" />

工作区里的东西不是固定组件，而是插件：一个 `manifest` 声明 id、槽位、能力、工具和数据接口，一个单文件 HTML/CSS/JS 页面跑在沙箱 WebView 里。预装件和它当场造的插件同权，都能更新、删除、被更好的版本顶掉。

造插件走「草稿 → 测试 → 推送」：`plugin.draft.write` 落盘（长页面分段追加）、`plugin.draft.read` 查看、`plugin.draft.edit` 局部改、`plugin.draft.test` 跑测试（manifest 校验、页面协议、离屏渲染、工具试跑、接口声明核对），测过才 `plugin.draft.publish`。改已装插件是另一条闭环：先读 `plugin.update.skill` 说明书，再 `plugin.update(id)` 打开更新会话——只有它能把已装插件的完整代码读进草稿——看清结构再改、测、推，测过推过才能汇报。推送后可以用 `plugin.inspect` 做布局自检（只报数字）；数据通过白名单数据桥 `plugin.data` 读写；改坏了可以 `plugin.restore` 回到上一版。工作区支持日常记录、提醒查看、插件展示与删除；改造或新增插件，可以从「造一个新插件」入口去聊天里说明需求。

### 7. 缺少开发的 tools，agent 自己先补充上

<img src="./docs/screenshots/agent-paradigm-tools.svg" width="100%" alt="缺少开发的 tools，agent 自己先补充上" />

插件不是它操作空间的全部。带界面的功能走上面的插件工厂；日常的数据类动作（改 / 删提醒、组合查询、批量整理）它还有一条更轻的路：**缺哪个动作，它先看资源目录，再给自己写一张工具配方**。

权限边界是 capability，而不是预设的 actions。宿主把事件提醒、待办、记账、体重、重要日子这些资源按完整 CRUD 暴露成可自省的目录（`host.describe`）；缺某个动作时，它写一份 JSON 配方（`tool.recipe.create`）——`{"steps":[{"op":"events.update","args":{"id":"$id","title":"$title"}}]}`，存进 `agent_tools`，下一轮工具表里就多了一个它自己造的工具。`reminder.edit`、`reminder.cancel`、两步组合的 `daily.brief`（待办 + 提醒一次查完）都是这么来的；资源自带的副作用钩子（改提醒自动重排调度）和能力闸门照常生效。

所以现在它的操作空间是两层：**工具配方**（工具即数据，无界面、多步组合、即建即用）和**插件**（工具即页面，WebView、复杂逻辑与界面）。两条路共用同一套 capability 边界和「草稿 → 测试 → 发布」门禁；`prefs` / `storage` 属于插件私有数据，不进入工具配方。

### 一些小而重要的巧思

- 等它的时候，聊天里会出现「大肥鱼工作中」等待气泡，后台任务期间出现得更勤；纯等待时轮换「思考中 / 发呆中 / 摸鱼中」。
- 后台 loop 使用流式接口保活，但内部正文不显示：长任务不会被整体读超时掐断，过程也不会漏到聊天页。
- 首页「陪伴档案」直接显示当前好感度 / 下一档终点，花环与卡片同容器布局，并随系统字体和屏幕尺寸调整。
- 删除会话时，`agent_work_logs` 和 `chat_messages` 一起删；记忆、日记、插件等永久删除都先经过确认弹窗。
- 主动触发命中后直接生成；空回复或接口失败时不写入固定模板，聊天页不会出现伪造的大肥鱼消息。

## 隐私与本地优先

- 聊天、记忆、专注数据全部存在本机 SQLite。
- API Key 用 Android Keystore 加密后存 SharedPreferences，不经过中转服务器。
- 没有埋点、没有统计 SDK、没有广告。
- 工作记录与聊天分表存放；删除会话时两者一起删除。
- README 截图使用演示数据；生日、体重等私人信息不来自真实用户。

## 下载安装

<p align="center">
  <a href="https://github.com/LiuYihey/Mobius-Agent/releases/latest">
    <b>下载 Mobius Agent APK</b>
  </a>
</p>

覆盖安装即可保留数据。当前版本 1.0.0（versionCode 100），支持 Android 8.0 及以上。

## 技术栈

| 层 | 选型 |
|---|---|
| 语言 | Kotlin |
| UI | Jetpack Compose + Material 3 |
| 架构 | MVVM + Hilt |
| 数据库 | Room（KSP，v22；沿用 `deepfocus.db` 保留历史数据） |
| 视频 | Media3 ExoPlayer |
| 后台 | WorkManager + 前台服务 + 无障碍 |
| Agent | OpenAI 兼容端点 + 本地工具运行时 |

## 项目结构

```
Mobius-Agent/
├── app/
│   ├── src/main/java/com/mobius/agent/
│   │   ├── ai/             # Agent 运行时、人格、记忆、工具
│   │   ├── data/           # Room、仓库、插件存储
│   │   ├── ui/             # Compose 页面
│   │   └── plugin/         # 插件安装、注册、WebView、自检
│   └── src/main/assets/    # 立绘、表情包、人格卡、旅行视频
├── docs/screenshots/       # README 配图与架构图
├── tools/db/               # 数据库迁移检查
└── gradle/
```

## 素材版权

- **桌宠动态素材**：来自 [dsh-pet](https://github.com/PC2005-cloud/dsh-pet) 的
  `assets/webm/*.webm`（640×360 VP9-alpha 母版，转码成 animated WebP）
  - `assets/pet/anim/all/`（109 段 animated WebP，640×360）
  - **素材禁止商用**，二创在公开渠道须署名
- **主形象**：以用户提供的设定图 `大肥鱼.jpg` 为基准**原创生成**，可商用
  - 立绘 `assets/whale/bigfatfish.png`、无文字大立绘 `assets/stickers/st_{情绪}_big.webp`（11 张）
  - 视频 `assets/videos/focus/`（专注页背景，9:16 竖版，当前为「夜间航班」）
- 表情包（`assets/stickers/`，共 58 张 = 47 张带文字梗 + 11 张无文字大立绘）
  中的 47 张带文字梗来自 [fisharchive.cc](https://fisharchive.cc)「蓝色大肥鱼档案馆」，
  **二创同人素材，CC BY-NC-SA 4.0，禁商用**
- 内置人格卡正文（`assets/personas/builtin_cards.json`，6 张）来自 dsh 生态的
  高 star 开源仓库，MIT 许可，署名见 [NOTICE.md](./NOTICE.md)
- 未打包任何 Sketchfab / MakerWorld 的 NC 授权 3D 模型（避免授权风险）

## 致谢

- [FocusCat](https://github.com/LiuYihey/FocusCat) —— 本项目的地基，双引擎拦截与专注逻辑来自它
- [dsh-pet](https://github.com/PC2005-cloud/dsh-pet) —— 桌宠动作库与交互思路的蓝本
- [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) —— dsh 插件生态本体
- [dsh-speak-up](https://github.com/Yuuyoko-uu/dsh-speak-up) —— 主动开口的命中线公式
- [dsh-whale-musume](https://github.com/Sutera-Diffusus/dsh-whale-musume) —— 双档冷却与本地台词库的思路
- [dsh-fish-memory](https://blog.csdn.net/m0_73859037/article/details/169645300) —— 记忆半衰期与注入上限的参数
- [Michitop 桌宠用户研究](https://edwardyi.me/pdf/Michitop_Paper.pdf) —— 桌宠交互的反面清单

## License

代码以 MIT 协议开源。素材部分不适用 MIT，请遵守各自来源的授权。

<p align="center">
  <sub>Made with care by LiuYihey</sub>
</p>
