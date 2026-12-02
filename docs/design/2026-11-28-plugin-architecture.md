# 插件架构 · 技术设计（对齐 dsh 创造模式）

> 2026-11-28 · 设计阶段，未写代码
> 依据：DeepSeek Harness 创造模式官方演示、插件管理说明、本机 dsh 源码
> 取代：`workspace-genui.md` 中「单文件组件」的简化方案

---

## 一、先把 dsh 的机制搞清楚（代码级事实）

### 1.1 创造模式是什么

不是「让模型拼 JSON 组件」，而是：**模型读开发文档 + 已验证骨架 → 在独立目录里写一个插件包 → 请求单次授权安装 → 插件进入侧栏/会话/设置**。

官方演示的 7 个案例里，有改整个 App 视觉风格的、有 3D 展厅、有视频剪辑台、有论文阅读器 —— 都是**完整页面级**的东西。腾讯云那篇实测里，模型生成的是一个能编鼓、能导出 WAV 的真插件。

### 1.2 底层是 Cordis 插件系统

本机 `@deepseek-ai` 包里能看到：

- `cordis-plugin-loader` / `cordis-plugin-hmr`：插件**运行时装载 + 热更新**，装完不用重启
- `dsh-client-ui-slots`：**槽位系统**，UI 由命名槽位组合
- `dsh-client-ui-settings-plugins`：设置里的「插件」分区本身只是个壳，**每个标签页都由别的插件注册进来**
- `dsh-host-plugin-inventory`：`pluginInventory/list` 只读快照，给出每个插件条目的 id、模块标识、启用状态、存活阶段

所以 dsh 的核心不是「GenUI 协议」，是**一切皆插件 + 槽位注册 + 运行时装载**。

### 1.3 插件是「双半」的

每个插件可以有两半：

| 半 | 运行在 | 干什么 |
|---|---|---|
| host 半 | 宿主进程 | 注册工具、读写数据、生命周期 |
| client 半 | 界面 | 往槽位里注册 React 组件 |

`dsh-client-ui-settings-plugins` 的文档写得很直白：它的 host 半是**空的 `apply`**，只为占一条 Loader 行，客户端模块系统据此把浏览器半侧送出去。

### 1.4 安装与隔离

- 每次安装都要用户**单次授权**，不改整体权限
- 独立目录（`xxx-plugin/`），**无新增依赖、无网络、不读工作区外文件/凭据**
- 装完在「已安装插件」里可打开、可删除

---

## 二、映射到 Android：哪些能照搬，哪些不能

| dsh | DeepFocus | 说明 |
|---|---|---|
| Cordis 运行时装载 | **可部分** | 不能运行时编译 Kotlin/Compose；改为「写目录 + 重生注册表 + 重载 WebView」 |
| HMR 热更新 | **不可** | 改完重新加载页面即可，不做增量热替换 |
| 插件双半 | **可以** | host 半 = manifest 声明；client 半 = 沙箱 WebView 的 HTML/JS（只有这一套） |
| 槽位注册 | **可以** | 用 Compose 命名插槽 |
| 插件给 agent 加工具 | **可以** | manifest 里声明 tool，handler 在 client 半执行 |
| 单次授权安装 | **不做** | 用户开口要了就是同意；靠声明式能力 + 硬隔离 + 工作区一键删除 |

**结论：架构照搬「插件 + 槽位 + 双半」，渲染层换成 WebView；授权那一步去掉 —— 写完就热出现。**

---

## 三、槽位系统

插件不是「一个页面」，而是「往若干位置注册自己」。槽位清单（第一版）：

| slot | 位置 | 注册物 | 形态 |
|---|---|---|---|
| `workspace.entry` | 工作区入口列表 | 一行入口（图标/名称/摘要） | 声明式 |
| `workspace.page` | 工作区 | 组件自己的页面 | 全屏 WebView |
| `chat.action` | 聊天输入框上方 | 一个按钮 | 声明式 + 点击回调（2026-11-29 起聊天页暂不渲染，槽位保留） |
| `focus.overlay` | 专注页 | 角标 / 浮层 | 小尺寸 WebView |
| `home.widget` | 大肥鱼首页 | 一张卡 | 卡片 |
| `settings.section` | 设置 | 一个分区 | 全屏 WebView |
| `theme.override` | 全局主题 | token 覆盖表（非任意 CSS，见第七节） | 声明式 |

> 2026-11-29 用户要求：聊天输入框上方不再出现「记一笔」这类按钮。
> `chat.action` 的 manifest 校验和加载逻辑保留，方便以后恢复或给别的插件用；
> 日常记数据改走 `plugin.data`，不再依赖聊天页快捷按钮。

一个插件可同时注册多个槽位。例：
- 记账 = `workspace.entry` + `workspace.page` + `chat.action`（说一句就记）
- 打卡墙 = `workspace.entry` + `workspace.page` + `home.widget`
- 主题插件 = `settings.section`（改全局配色，见第七节）

槽位渲染顺序由 manifest 的 `order` 决定，同序时按安装时间先后。

---

## 四、插件包结构

```
plugins/{id}/
├── plugin.json     # manifest：槽位、能力、工具、查询
├── ui/index.html   # client 半（HTML/CSS/JS 内联）；tool handler 也住在这里，纯工具插件可是无界面的空壳页
├── assets/         # 本地图片等
└── README.md       # agent 写给用户的说明（可选）
```

另有**预装插件源**，随 APK 交付，首次启动释放到 `plugins/`：

```
assets/plugins/{id}/
├── plugin.json
└── ui/index.html
```

它就是插件的真身，不另写一份「范本」。

### 4.1 manifest

```json
{
  "id": "com.deepfocus.ledger",
  "name": "记账",
  "version": "1.0.0",
  "description": "记一笔，自动归类，月度统计",
  "slots": [
    { "slot": "workspace.entry", "label": "记账", "summaryQuery": "ledger.summary", "order": 10 },
    { "slot": "workspace.page", "entry": "ui/index.html", "title": "记账" },
    { "slot": "chat.action", "label": "记一笔", "entry": "ui/index.html" }
  ],
  "capabilities": ["db:read:ledger", "db:write:ledger"],
  "queries": ["ledger.summary", "ledger.sumByCategory", "ledger.list"],
  "tools": [
    {
      "name": "ledger.add",
      "description": "记一笔支出",
      "schema": {
        "type": "object",
        "properties": {
          "amount": { "type": "number" },
          "note": { "type": "string" },
          "category": { "type": "string" }
        },
        "required": ["amount"]
      }
    }
  ],
  "minAppVersion": 2
}
```

**关键点**：工具是**插件声明的**，agent 看到的是「当前装了哪些插件、各有啥工具」。
装一个记账插件，agent 就多出 `ledger.add` —— 这正是 dsh「给 Agent 添工具」。

### 4.2 工具的 handler 在哪执行

只有一条路：宿主起**隐藏 WebView** 加载该插件的 `ui/index.html`，
调 `window.__dfHandleTool(name, args)` 返回 JSON（Promise 也支持）。隐藏 WebView 懒加载，闲置 5 分钟后销毁。

代价：首次调用有一次 WebView 初始化（约 100–300ms）；预装插件在 App 启动后可选预热。
handler WebView 与页面 WebView **共用同一个 ≤2 的常驻池**（LRU；正在显示的页面优先）；一轮对话里连调 3 个以上不同插件的工具会有换入换出的延迟，可接受。

工具名与桥上的写入名是两层：agent 看到的是插件声明的工具（如 `ledger.add`），handler 内部再调 `DeepFocus.mutate('ledger.add', …)` 这类宿主校验过的写入。**插件被删，工具消失；宿主写入口与表保留。**

**没有原生分支** —— 预装插件也走这套，避免同一功能两份实现慢慢漂移。

---

## 五、沙箱与能力

### 5.1 能力清单（capability）

| capability | 允许做什么 |
|---|---|
| `db:read:ledger` | 读记账聚合/明细 |
| `db:write:ledger` | 写入记账 |
| `db:read:todo` / `db:write:todo` | 待办 |
| `db:read:weight` / `db:write:weight` | 体重 |
| `db:read:important_days` / `db:write:important_days` | 重要日子（写入同时由宿主重排其提醒） |
| `db:read:cycles` / `db:write:cycles` | 经期记录 |
| `notify` | 发本地通知 |
| `reminder` | 注册事件提醒（写入 `events`） |
| `prefs` | 本插件私有键值存储 |
| `data:read` | 白名单表的只读通用查询（自己组合筛选 / 分组 / 聚合，上限 500 行） |
| `storage` | 插件私有集合存储（不依赖宿主 schema） |

桥按 capability 放行：没申请 `db:write:ledger`，`DeepFocus.mutate('ledger.add')` 直接拒绝。

`data:read` 刻意做成**通用**而不是几张固定 query：宿主只管「表白名单 + 字段白名单 + 只读 + 行数上限」，
怎么筛、怎么分组、怎么聚合由插件自己决定。这样「用户想要一个现成插件没有的统计」不需要等宿主加接口 —— 通用化落在这里。
`storage` 则是另一半：自定义需求（「记录我每天喝几杯咖啡」）不必挤进宿主表，插件自己定义结构。

### 5.2 硬隔离

- `setBlockNetworkLoads(true)` —— 无网络
- `setAllowFileAccess(false)` —— 只能读自己目录
- 禁外部 `<script src>` / `<link href>`（CSP 头 + 宿主扫描）
- 单插件 ≤ 512 KB
- 常驻 WebView ≤ 2 个（LRU）
- 组件崩溃 → 显示「这个插件坏了，让它修一下」，入口保留

### 5.3 主题注入

宿主把主题 token 以 CSS 变量注入：

```css
:root{
  --df-bg:#FDF8F3; --df-surface:#FFF; --df-text:#3B322C;
  --df-primary:#7FB2C9; --df-warm:#F2B5A7; --df-calm:#A8C8B4;
  --df-radius:20px; --df-font:"Noto Sans SC", system-ui;
}
```

插件可以有自己的风格，但要**自觉用这些变量** —— 这点写进创造模式的系统提示词，而不是强制。

---

## 六、安装、更新、卸载

**没有「安装」这一步。** 和 dsh 一样：写完就出现在该出现的地方。

```
对话里提需求
  ↓
agent: plugin.create(manifest, html) → 写入 plugins/_draft/{id}/
  ↓
agent: plugin.inspect() → 自己量一遍边界（9.5），不合格自己改
  ↓
宿主：校验 manifest + 落盘 plugins/{id}/ + 写注册表 + 登进槽位
  ↓
工作区入口立刻出现；聊天里同时留一行：
     「做好了，已经放进工作区 · 能读记账、能发通知」
  ↓
想改就接着说；不想要就去工作区把它删掉
```

`inspect` 只给 agent 自己看，它不影响是否生效。

### 6.1 那权限怎么管：不靠点头，靠隔离

| 手段 | 说明 |
|---|---|
| 声明式能力 | manifest 写 `capabilities`，宿主**按声明放行**；没声明的调用直接失败 |
| 硬隔离 | 无网络、无文件、读不到别的插件的数据、单插件体积上限 |
| 写操作校验 | 只能调宿主提供的 mutation，参数按 schema 校验，不许裸 SQL |
| 通知限流 | 插件**直接发**的通知每插件 ≤3 条/天；超出不弹通知，只写进会话（经 `reminder` 设的事件提醒走事件调度，不计入） |
| 可见 | 工作区「管理」态点进入口，只读列出「它能做什么」（读写哪些数据、是否发通知）。**没有逐项开关** —— 那等于变相的授权 |
| 干净 | 删除插件时，目录、注册行、私有数据、它注册的槽位与工具、它设的提醒一并清掉 |

**用户的请求本身就是同意。** 他说「给我做个记账」，再弹窗问「允许记账插件读记账吗」是废话。
真正需要挡的是危险动作，而那些已经被沙箱和 schema 挡在门外了。

### 6.2 它也可以主动提议

没有「不许自作主张」的硬规则。
用户有时候意识不到「这件事能做成一个插件」，它可以自己提：「要不要给你做个喝水记录？」
用户点头就造；在明显需要的场景里直接做好也可以 —— 因为**删除只需要在工作区点一下**，成本极低。

### 6.3 删除就是删除

工作区右上角「管理」→ 每个入口右侧出现删除。
删掉时同步清理：插件目录、注册行、私有数据、它注册的槽位与工具、它设立的提醒。
不留孤儿文件，也不留半截入口。

**提醒的归属**：`events` 表带 `ownerPluginId`。插件设的提醒归它，插件被删时一并清掉；
宿主表（`important_days`、`cycles`）里的数据保留。重装/新造一个带对应 `db:write:*` 能力的插件时，
宿主按这些表**重建（reconcile）**提醒，所以「删了再装」生日提醒也回得来。

- **数据更新**：`plugin.data(id, name, params)` → 直接调插件在 `queries` / `tools` 里声明的数据接口，不经过页面、也不用改插件代码。日常记一笔、加待办、写经期都走它；只有插件自己的 tool 不在宿主白名单里时，才回退到页面 `__dfHandleTool` 处理器
- **代码更新**：`plugin.update(id, …)` → 版本 +1，直接生效；上一版留在磁盘，**仅供 agent 改坏时用 `plugin.update` 还原**，界面上没有「撤销/回退」按钮
- **删除**：上面说的那些，一次清干净
- 没有「停用」：状态只有「在」和「不在」

---

## 七、能力边界：插件能改到什么程度

对齐 dsh 的演示（像素风换肤、3D 展厅、视频台），我们的边界是：

| 能做到 | 做不到 |
|---|---|
| 任意布局/图表/动画（Canvas、SVG、WebAudio） | 改原生页面的代码 |
| 注册新槽位入口、新工具 | 越权读写未申请的数据 |
| 改全局配色（通过主题槽位，见下） | 访问网络、读外部文件 |
| 调用白名单查询与写入 | 卸载/篡改其他插件 |

**全局换肤**：新增槽位 `theme.override`，插件提交一份 token 覆盖表（不是任意 CSS），宿主校验后应用。
这样既满足「换 5 种风格」，又不会被插件把 UI 搞坏。

---

## 八、预装插件：就是普通插件

**没有「内置 / 第三方」这个分类，也没有 `native` 标记。** 只有一种插件。
App 出厂自带三件（用户点名），它们和 agent 后来造的东西完全同权：

| 插件 | id | 槽位 | 工具 |
|---|---|---|---|
| 待办 | `com.deepfocus.todo` | `workspace.entry` + `workspace.page` | `todo.add` / `todo.done` / `todo.listToday` |
| 重要日子 | `com.deepfocus.important-days` | `workspace.entry` + `workspace.page` | `day.add` / `day.list` / `day.remove` |
| 记账 | `com.deepfocus.ledger` | `workspace.entry` + `workspace.page` + `chat.action` | `ledger.add` / `ledger.stats` |

- **全部走同一个沙箱 WebView**，没有原生分支 —— 避免两套实现漂移
- 它们的 HTML 就是随 APK 交付的文件，放在 `assets/plugins/{id}/`，首次启动释放到 `plugins/{id}/`
- 可以更新、可以删除；删掉就是删掉，想要回来就说一句让它再造一个
- 没有任何「停用」概念：**在，或者不在**
- **体重、经期不预装**：用户开口时由 agent 现造。宿主表（`weights` / `cycles`）与 `CyclePredictor`（经期预测与提醒重排）在 M1/M5 就位，
  造出来的插件靠 `db:*:weight` / `db:*:cycles` 读写

### 8.1 它们的代码同时就是参考实现

预装插件的 `ui/index.html` 本身就是可读的完整实现，不需要另写一份。
agent 想参考就 `plugin.read("ledger")` 读它 —— 读到的**就是用户此刻在看的那个页面**，
不存在「范本与实物不一致」的问题。

**它是货架，不是课程**：agent 可以一份都不看、完全自己写；可以只挑一份参考结构；也可以全看再综合。

### 8.2 删了还能回来

说「记账我想按周看对比」→ agent 造一个新的记账插件 → 用户把旧的那个删掉。
删掉只清**插件自己的东西**（目录、注册行、私有存储、槽位、工具、它设的提醒），
**宿主表里的账目数据不动**（`ledger_entries` 是用户的账，不是插件的文件）。
所以再装回来时，历史数据还在。

好处：架构只有一套 —— 渲染一套、工具调度一套、生命周期一套。
坏处：核心页面也跑在 WebView 里，必须把冷启动与键盘体验调好（靠预热 + kit 兜底）。

---

## 九、创造模式：上下文、环境、约束与验收

这一节回答四个问题：**什么时候告诉它、它知道自己站在哪吗、什么叫「够好」、怎么证明「够好」**。

### 9.1 渐进式披露：常态聊天里看不到这些

插件文档很占地方，不能常驻。分三层：

| 层 | 何时进上下文 | 内容 | 预算 |
|---|---|---|---|
| **L0 常驻** | 永远 | 一句话：「工作区里的东西都是插件；用户提到工作区 / 插件 / 改造界面 / 记点什么时，可以加载插件开发上下文」 | ≤ 120 token |
| **L1 触发** | 用户这一轮提到相关需求 | 环境块（9.2）+ 槽位表 + capability 枚举 + 工具签名 + 硬约束速查 + **已装插件索引**（id、一句话、槽位，不给正文） | ≤ 1500 token |
| **L2 按需** | agent 主动读取 | 某个已装插件的完整源码（作参考） | 单份 ≤ 8KB |

- **L1 是一次性的**：只在触发那一轮注入，不写进历史，下轮若不再涉及就不再出现。避免多轮累积把窗口吃满。
  **续接规则**：触发那一轮内的全部工具循环都带着 L1；若最近 10 分钟内有未完成的 `_draft`，下一轮也自动再注入一次（否则「把按钮改大点」这类没有关键词的追问会丢掉环境）。
- **L2 读完即弃**：后续轮次用一行摘要代替原文（「你读过 ledger 插件：顶部摘要 + 分类占比环 + 明细列表」）。
- 同时展开的插件正文不超过 3 份，超了让 agent 先摘要再读。
- 一次造插件的会话（不含用户聊天历史）预算 ≈ 12–18k token。

触发判定：宿主侧按意图粗筛（插件 / 工作区 / 新功能 / 改界面 / 记录类需求），命中才注入 L1；是否深入由 agent 自己调工具决定。

### 9.2 环境块（让它知道自己站在哪）

L1 注入的固定文本，一字不改地给到模型：

```
# 你的运行环境
你在用户 Android 手机上一个叫 Mobius Agent 的陪伴 App 里造插件。

设备与界面
- 屏幕宽度通常 360–430dp，竖屏，单手操作
- 没有鼠标：只有点击和长按，没有 hover
- 页面内容区已扣掉状态栏/手势区；若你放了底部固定元素，自己加 env(safe-area-inset-bottom)

能用的
- 一个 WebView：HTML + CSS + 原生 JS(ES2019)、SVG、Canvas 2D、WebAudio
- 宿主桥 window.DeepFocus（接口见下）
- 主题 token（CSS 变量，见下）
- localStorage（只存小状态；结构化数据走宿主存储）

不能用的
- 任何网络：fetch / XHR / WebSocket / <script src> / <link href> / 外部字体与图片 一律被阻断
- 任何第三方库：没有 npm、没有 CDN。需要的能力自己写，或抄已装插件里的写法
- 插件目录以外的文件
```

### 9.3 硬约束：把「好看」翻译成可判定的条目

| # | 约束 | 判定 |
|---|---|---|
| C1 | 三档宽度下都不横向溢出（`scrollWidth ≤ clientWidth`） | 布局 |
| C2 | 可点击元素 ≥ 44×44dp | 布局 |
| C3 | 正文 ≥ 14sp，最小字号 ≥ 12sp | 布局 |
| C4 | 同层间距取 8 的倍数 | 静态（警告） |
| C5 | 颜色取自 token 变量，不写死十六进制 | 静态（警告） |
| C6 | 列表项 ≥ 56dp 高 | 布局 |
| C7 | 无数据时有空状态，不是白屏 | 行为 |
| C8 | 首屏有真实内容，不是空白或纯骨架 | 布局 |
| C9 | 不用 hover 表达必要交互 | 静态 |
| C10 | fixed 元素覆盖主体内容区 ≤ 30% | 布局 |
| C11 | 金额 / 日期 / 数字的格式化写法与已装插件一致 | 静态（警告） |
| C12 | 卡片嵌套不超过两层 | 量测 |

C5 / C11 只警告不拦截 —— 允许它有自己的审美，但要让它知道偏离了。
整张表是**给 agent 自己看的边界清单**，不是安装条件。

### 9.4 参考实现：货架，不是课程

参考对象就是**已装插件自己的代码**（预装三件就在 `plugins/` 里），没有单独的模板目录、没有第二份副本。

- 对外只暴露**索引**：装了哪些插件、各自解决什么问题；正文靠 `plugin.read(id)` 按需读
- **可以一份都不读**。能力上限是「任意 UI」，不看参考完全合法，只意味着多花点时间
- 常见三种用法：完全自己写（简单或很特别的需求）；挑一份看结构（列表怎么排、空状态怎么写）；全看再综合（复杂页面）
- 参考不是范本，是**同类问题的既往解法**：可以超越它、重组它、丢掉它
- 索引里写清：抄结构可以，数据用法看 capability，别照抄写死的字段

让它有自由发挥与反复迭代的空间，比让它背三份模板重要得多。

### 9.5 自检（Verifier）：用数字代替截图

目标只有一个：**让 agent 在用户看到之前，就知道自己的页面在窄屏上会撞到什么边界**。

不做截图。截图在手机上有三个坏处：要落临时文件、要清理、模型看图也不精确（1px 溢出看不出来）。
改成**量数值**——WebView 里 `getComputedStyle` + `getBoundingClientRect` 本来就是精确的，
而且量完即弃，一个临时文件都不产生。

工具 `plugin.inspect(draftId)`：在离屏 WebView 里 360 / 393 / 430 三档各跑一遍
（每档跑两次数据：一份 mock、一份空数据），返回结构化数字。

```json
{
  "viewport": 393,
  "issues": [],
  "metrics": {
    "horizontalOverflow": 0,
    "firstScreenFilled": 0.86,
    "minTapSize": 44,
    "minFontSize": 13,
    "maxCardDepth": 2,
    "distinctFontSizes": 3,
    "scrollScreens": 2.1
  },
  "baselineDiff": [
    { "what": "左右内边距", "yours": 12, "app": 16, "level": "warn" }
  ]
}
```

**关键在 `baselineDiff`**：拿预装页的实测值当基线 ——
左右内边距 16、标题栏 56、列表行 60、圆角 20、正文 15sp、次要 13sp、区块间距 24。
它不比「好不好看」（那是人的判断），只比「和 App 自己的尺度对不对得上」。
这就是**不用截图也能知道「观感会不会不一样」**的办法。

量的是这些边界：

| 项 | 怎么算 |
|---|---|
| 横向溢出 | `scrollWidth - clientWidth`，三档宽度各一次 |
| 文字被裁 | 文本节点 `scrollWidth > clientWidth + 1` 且没配省略号 |
| 点击热区 | 所有可点元素 rect 的最小边 |
| 字号 | 实际计算值的最小值 + 种类数（种类越多越乱） |
| 层级深度 | 卡片/容器最大嵌套层数 |
| 首屏填充 | 首屏内容高 / 视口高（太低=空，太高=挤） |
| 页面长度 | `scrollHeight / clientHeight`（>4 屏提醒） |
| 对比度 | 用计算后的前景/背景色算比值（<3:1 报警） |
| 空态 | 空数据时可见元素数 < 3 判为白屏 |

**它不是门禁**：报出来的问题给 agent 自己看，改不改由它判断。
用户侧只会在聊天里那一行看到一句人话（「窄屏检查过了，没有溢出」），不显示术语。
真正的视觉确认是**用户点进去看到的那张真页面**——不是截图，也不是一份报告。

### 9.6 一次完整会话长什么样

```
用户：工作区里加个「喝水量」，每天记几杯，看这一周的
  ↓ 【L1 注入：环境 + 槽位 + 能力 + 已装插件索引】
agent：我先看看记账那份参考怎么写的
  ↓ plugin.read("ledger")            【L2：8KB】
agent：写 plugins/_draft/com.user.water/
  ↓ plugin.inspect("com.user.water")
     360dp 横向溢出 18 ／ 点击热区 38 ／ 内边距 12（基线 16）
agent：改掉 .week-grid 的固定宽度，按钮补到 44
  ↓ plugin.inspect(...) → 无 issues
  ↓ 宿主落盘 + 注册（没有确认步骤）
agent：【聊天里一行：喝水量做好了，已经放进工作区 · 能记私有的记录、能发通知】
  ↓ 用户切到工作区，入口已经在那儿，点进去就是真页面
```

注意这里没有「安装」这个动作：agent 说完，东西已经在了。

---

## 十、改动清单

| 层 | 改动 |
|---|---|
| 数据 | `plugins` 表（id/version/manifestJson/installedAt）；`plugins_prefs`；`plugin_storage`（私有集合） |
| 领域 | `PluginRegistry`（扫描目录、校验 manifest、槽位解析）、`PluginInstaller`（draft→inspect→落盘注册；更新同上，直接生效；保留上一版供 agent 还原） |
| 领域 | `PluginBridge`（capability 校验 + 查询/写入路由）、`ToolDispatcher`（把插件 tools 合并进 agent 工具集） |
| 领域 | `PluginInspector`：离屏量边界 + 与预装页基线比对；**不截图、不落临时文件、不做门禁** |
| 领域 | `PluginCatalog`：已装插件索引（id / 一句话 / 槽位），正文按需读；读后转摘要 |
| Agent | 渐进式披露：L0 常驻一句 / L1 意图命中一次性注入 / L2 工具读取；注入不累积 |
| 资源 | `assets/plugins/{todo,important-days,ledger}/` 三份预装插件（本身即参考实现），首启释放到 `plugins/` |
| UI | `SlotHost`（按 slot 渲染注册物）、`SandboxWebView`、工作区「管理」态（删除、只读查看能力） |
| UI | 聊天消息里的**已完成行**（一行文字 + 能力说明），非独立卡片 |
| UI | 工作区首屏改为读 `workspace.entry` 槽位 |
| Agent | 工具 `plugin.create/update/inspect/list/remove`、`plugin.read`；**无 install 工具，写完即生效** |
| 文档 | `docs/plugin-kit.md`（token、格式化函数、边界清单 C1–C12）、`docs/plugin-inspect.md`（度量项与报告 schema） |

---

## 十一、验收标准

1. 「做一个记账插件」→ 生成目录 → 自检 → **入口直接出现在工作区**，全程无需点确认
2. 说「午饭 32」→ agent 调插件工具 `ledger.add` → 落库 → 入口摘要变化
3. 插件没申请 `db:write:todo` → 调 `todo.add` 被拒且不崩
4. 插件里 fetch 外网 → 被沙箱阻断
5. 更新插件 → 版本 +1，直接生效；agent 能用 `plugin.update` 还原到上一版（界面无撤销按钮）
6. 删除插件 → 入口消失、工具从 agent 工具集移除；宿主表里的数据不受影响
7. 全局换肤插件 → 只改 token，不改布局
8. **常态聊天**的系统上下文里没有插件文档（只有 L0 一句）；说「工作区加个喝水记录」才注入 L1
9. 故意写死 `width:400px` → `inspect` 报 `horizontalOverflow:5`，agent 自己改掉；不改也能用，只是它自己知道会挤
10. agent 读或不读已装插件的代码都能造出可用的喝水插件（两条路都验证一次）
11. 删掉记账 → 让它照着参考再造一个 → 账目数据还在、观感一致
12. 整个自检过程**不产生任何截图或临时文件**（检查应用缓存目录前后一致）
13. 主动唤醒里它主动提议造插件 → 用户回「好」就出现，没有额外权限步骤
14. 删除一个插件 → 入口消失，目录、私有数据、它设的提醒一起清掉，其他插件与数据不受影响
