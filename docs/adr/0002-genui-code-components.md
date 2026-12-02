# ADR 0002 · 自定义组件由 agent 写代码，沙箱 WebView + 白名单数据桥

- 日期：2026-11-28
- 状态：**已采纳（取代 0001）**；渲染层结论保留，
  粒度已由 [0003](./0003-plugin-slots.md) 从「组件」扩展为「插件 + 槽位 + 工具」
- **已被 0003 修订**：下文的「双轨 / 内置原生组件 / 用户确认后生效 / 晋升为原生」均作废。
  现行规则：只有一种插件，全部沙箱 WebView，无内置与第三方之分，写入即生效，无确认步骤。

## 背景

工作区里要能长出任意形态的组件：todo 区域、自动画曲线的体重区、记账分类区……
001 提出的「8 个固定组件 + JSON DSL」被否决：它能保证样式统一，但**表达能力封顶**，
用户想要的往往就是白名单外的那一种。

## 先看 dsh 是怎么做的（代码级）

我在本机 `~/.dsh/profiles/node_modules/@deepseek-ai/` 读了 dsh 的实现：

- dsh 的 UI 能力单位是**插件包**（`dsh-client-ui-*`），页面由 **slot** 组合而成
- agent 的产出是**文件**，由 `dsh-client-ui-deliverables` 统一渲染成卡片与预览
- 搜遍 `src/`，**没有** `artifact` / `iframe` / `srcdoc` —— dsh 不做「agent 现场写 UI 再沙箱渲染」这件事

也就是说，dsh 的「创造模式」本质是：**agent 产出物 = 文件，宿主负责统一入口与预览**。
它没有给我们现成的沙箱渲染方案，但给了两条可借鉴的原则：

1. 能力以「可注册的单元」组织（对应我们的「组件」）
2. 产物与展示分离：产物是文件，展示是统一的容器

## 决定

### 1. 双轨

- **内置组件**（待办 / 记账 / 体重 / 生日 / 经期）→ 原生 Compose，性能与手感最好
- **自定义组件** → agent 产出**单文件 HTML/CSS/JS**，存 `components/{id}/index.html`，
  用 `WebView` 加载

### 2. 自定义组件是「代码级」的

不是 JSON 拼组件，是 agent 真的写页面代码。这才有「极大的可能性」。
组件注册信息（名称、入口图标、用到的查询）存 Room，代码存文件。

### 3. 数据走白名单桥

agent 不能直连数据库，只能调宿主暴露的方法：

```
bridge.query(name, params)    // 只读，白名单
bridge.mutate(name, params)   // 写入，白名单
bridge.theme()                // 主题 token
bridge.onChange(cb)           // 数据变更通知
```

白名单示例：`ledger.sumByCategory` / `ledger.add` / `todo.listToday` / `todo.add` /
`weight.series` / `event.list`。

### 4. 安全边界（不可协商）

- `setAllowFileAccess(false)`、`setBlockNetworkLoads(true)`
- 只加载 App 私有目录下的本地文件，不加载 http(s)
- 禁 `addJavascriptInterface` 之外的任何注入；桥方法逐个校验参数
- 组件代码变更只在用户确认后生效（先预览再入工作区）

## 理由

- 满足「任意形态」：agent 能画任何布局，不再受组件白名单限制
- 与 dsh 的原则一致：产物（文件）+ 统一入口（工作区）
- 数据仍受控：UI 自由，但读写只能走白名单，不会出现「组件把数据删了」

## 代价

- WebView 比原生重：每个自定义组件页懒加载，内置组件不走 WebView
- 视觉一致性要靠 CSS 变量注入主题来维持，不如原生组件稳
- 需要一套桥协议 + 参数校验 + 组件沙箱测试

## 何时重新考虑

如果自定义组件的交互复杂度普遍逼近原生（长列表、复杂手势），
说明 WebView 成了瓶颈，届时评估把高频自定义件「晋升」为内置原生组件。
