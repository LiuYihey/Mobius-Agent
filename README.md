<img src="./docs/screenshots/banner.png" alt="Mobius Agent" width="100%" />

<p align="center">
  <strong>一只住在手机里、会自己造工具的大肥鱼 Agent</strong><br/>
  <sub>专注 · 养成 · 对话 · 工作区</sub>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Kotlin-2.x-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/License-MIT-blue" alt="MIT" />
</p>

<p align="center">
  <a href="https://github.com/LiuYihey/MobiusAgent/releases">下载 APK</a>
  ·
  <a href="#agent-设计范式会话--对话分离">Agent 设计范式</a>
  ·
  <a href="#快速开始">自行编译</a>
</p>

---

## 它是什么

**Mobius Agent** 不是一个「会聊天的番茄钟」。

它是一只真正住在你手机里的大肥鱼：

- 你专注，它才有大白饭；你投喂，它会长大、换称号、解锁人格卡。
- 你找它聊天，它会用自己的性格、记忆和此刻的状态回应你。
- 你让它干活，它会先在后台把插件造好、自检完，再用自己的语气告诉你结果。

> 名字里的 **Mobius**，来自莫比乌斯环：
> 工作和对话是同一条带子的两个面，分开，但永远连着。

## 一眼看懂

<table>
  <tr>
    <td width="50%" align="center"><img src="./docs/screenshots/home.png" width="100%" alt="首页" /><br/><sub><b>首页</b> · 专注、投喂、好感度与称号</sub></td>
    <td width="50%" align="center"><img src="./docs/screenshots/chat.png" width="100%" alt="聊天" /><br/><sub><b>对话</b> · 人格、记忆、表情包</sub></td>
  </tr>
  <tr>
    <td width="50%" align="center"><img src="./docs/screenshots/workspace.png" width="100%" alt="工作区" /><br/><sub><b>工作区</b> · 它自己造的插件都在这里</sub></td>
    <td width="50%" align="center"><img src="./docs/screenshots/focus.png" width="100%" alt="专注" /><br/><sub><b>专注</b> · 全屏旅行影像与大白饭</sub></td>
  </tr>
</table>

## Agent 设计范式：会话 / 对话分离

普通陪伴 App 只有一个聊天窗口：工具调用、代码、自检数字和人格化回复全挤在同一条消息里。Mobius Agent 把这条链路拆成两层：

<img src="./docs/screenshots/agent-paradigm.svg" width="100%" alt="会话与对话分离架构图" />

**核心会话（行动层）**
- 不注入人格卡、用户画像、记忆、世界感知。
- 只拿工具和事实：做插件、查数据、设提醒、跑自检。
- 工具轮次不向聊天页吐字；聊天页只显示「大肥鱼工作中…」。

**对话层（人格表达）**
- 行动层调用 `reply_to_user` 之后才启动。
- 注入人格卡、用户资料、长期记忆、交接笔记、此刻状态和表情包清单。
- 把「做了什么、结果如何」写成它真正会说的那句话。
- 这一层不带工具，只负责表达。

**两条落库链路**
- `agent_work_logs`：工具调用、自检数字、执行轨迹。聊天页永远不读。
- `chat_messages`：用户消息和最终回复。只存对话，不存过程。

<img src="./docs/screenshots/agent-paradigm-art.png" width="100%" alt="工作与对话的两种状态" />

### 为什么这样做

- **不泄漏过程**：插件版本号、`plugin.inspect` 的 dp/px、工具名不会出现在聊天里。
- **不需要额外的意图分类**：模型自己决定什么时候调用 `reply_to_user`；这也是「开始对用户说话」的标记。
- **人格只出现在该出现的地方**：行动层保持冷静，对话层才有温度。
- **可追问、可排查**：工作记录独立留存，用户问「上次那个插件怎么改的」时有据可查。

### 一些小而重要的巧思

- 工作阶段固定显示「大肥鱼工作中…」；纯等待才轮换「思考中 / 发呆中 / 摸鱼中」。用户能一眼分清「在干活」和「在想」。
- 行动层用流式接口保活，但回调留空：长任务不会被整体读超时掐断，过程也不会漏到聊天页。
- 删除会话时，`agent_work_logs` 和 `chat_messages` 一起删；不会出现「对话删了，过程还在」。
- 首页「陪伴档案」直接显示当前好感度 / 下一档终点，不再用一句模糊的「多陪陪它」。

## 它自己造工具

工作区里的插件不是预置的，是它按需写出来的：

- 一个 `manifest` 声明 id、槽位、能力、工具和数据接口。
- 一个单文件 HTML/CSS/JS 页面，直接跑在宿主的 WebView 里。
- 造完自己跑 `plugin.inspect` 做布局自检（360 / 393 / 430dp，横向溢出、点击区）。
- 数据可以通过 `plugin.data` 读写，不依赖页面。
- 改坏了可以 `plugin.restore` 回到上一版。

> 「帮我做一个喝水打卡」——它会先看工作区有没有同功能插件，有就更新，没有才新建；做完用自己的人话说结果，而不是甩一段自检数字。

## 陪伴不是提示词装饰

- **人格卡**：内置 6 张，按好感度自动换卡；也可以自己写一张。
- **记忆**：明确的事实直接记住，含糊的进候选区等你点头；删对话会一起删记忆。
- **状态**：会饿、会困、会自己选一个状态词显示在首页胶囊上。
- **主动消息**：不是随机弹窗；它有自己的动机和冷却，没话说时会安静收尾。
- **表情包**：按语境自己挑，不是关键词匹配。
- **图片对话**：发一张图，它真的能看到图，而不是只收到一个文件路径。

<p align="center">
  <img src="./docs/screenshots/chat-image.png" width="58%" alt="带图对话" /><br/>
  <sub><b>带图对话</b> · 它真的能看到图，也能认出自己</sub>
</p>

## 专注与养成

- 全屏 9:16 旅行影像 + 计时器，进入即开始。
- 每专注 30 分钟攒 1 份大白饭，单次最多 5 份。
- 投喂会播放「抱碗猛吃」动画，增加好感度。
- 好感度会解锁称号和人格卡；首页「陪伴档案」直接显示当前好感度和下一档终点。

## 桌面与游历

<table>
  <tr>
    <td width="50%" align="center"><img src="./docs/screenshots/pet.png" width="100%" alt="桌宠" /><br/><sub><b>桌面桌宠</b> · 安静待着，不打扰</sub></td>
    <td width="50%" align="center"><img src="./docs/screenshots/travel.png" width="100%" alt="游历本" /><br/><sub><b>游历本</b> · 每趟旅行都有日记和插画</sub></td>
  </tr>
</table>

- **桌宠**：1:1 跟手拖动、四档尺寸；不点击就安静待着，不随机冒台词。
- **游历本**：专注满 15 分钟，它会在路上写日记；退出专注后才提醒你查收。

## 隐私与本地优先

- 聊天、记忆、专注数据全部存在本机 SQLite。
- API Key 用 Android Keystore 加密后存 SharedPreferences，不经过中转服务器。
- 没有埋点、没有统计 SDK、没有广告。
- 工作记录与聊天分表存放；删除会话时两者一起删除。
- README 截图里的生日、体重等个人数据已做模糊处理。

## 快速开始

### 直接安装

从 [GitHub Releases](https://github.com/LiuYihey/MobiusAgent/releases) 下载最新 APK。

### 自行编译

环境：Android Studio Hedgehog+ / JDK 17 / Android SDK 35。

```bash
git clone git@github.com:LiuYihey/MobiusAgent.git
cd MobiusAgent
./gradlew assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

签名配置写在 `gradle.properties`（已在 `.gitignore` 中忽略，不会进仓库）。

## 技术栈

| 层 | 选型 |
|---|---|
| 语言 | Kotlin |
| UI | Jetpack Compose + Material 3 |
| 架构 | MVVM + Hilt |
| 数据库 | Room（KSP，v21） |
| 视频 | Media3 ExoPlayer |
| 后台 | WorkManager + 前台服务 + 无障碍 |
| Agent | OpenAI 兼容端点 + 本地工具运行时 |

## 项目结构

```
MobiusAgent/
├── app/
│   ├── src/main/java/com/deepfocus/app/
│   │   ├── ai/             # Agent 运行时、人格、记忆、工具
│   │   ├── data/           # Room、仓库、插件存储
│   │   ├── ui/             # Compose 页面
│   │   └── plugin/         # 插件安装、注册、WebView、自检
│   └── src/main/assets/    # 立绘、表情包、人格卡、旅行视频
├── docs/
│   ├── screenshots/        # README 配图
│   └── design/             # 设计与架构文档
├── tools/                  # 素材与本地调试脚本
└── gradle/
```

## 素材版权

- **桌宠动态素材**：来自 [dsh-pet](https://github.com/PC2005-cloud/dsh-pet) 的
  `assets/webm/*.webm`（640×360 VP9-alpha 母版，转码成 animated WebP）
  - `assets/pet/anim/all/`（109 段 animated WebP，640×360）
  - **素材禁止商用**，二创在公开渠道须署名
- **主形象**：以用户提供的设定图 `大肥鱼.jpg` 为基准**原创生成**，可商用
  - 立绘 `assets/fish/bigfatfish.png`、无文字大立绘 `assets/stickers/st_{情绪}_big.webp`（11 张）
  - 视频 `assets/videos/focus/`（专注页背景，9:16 竖版，当前为「夜间航班」）
- 表情包（`assets/stickers/`，共 58 张 = 47 张带文字梗 + 11 张无文字大立绘）
  中的 47 张带文字梗来自 [fisharchive.cc](https://fisharchive.cc)「蓝色大肥鱼档案馆」，
  **二创同人素材，CC BY-NC-SA 4.0，禁商用**
- 内置人格卡正文（`assets/personas/builtin_cards.json`，6 张）来自 dsh 生态的
  高 star 开源仓库，MIT 许可，署名见 `artwork/persona_sources/MANIFEST.md`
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
