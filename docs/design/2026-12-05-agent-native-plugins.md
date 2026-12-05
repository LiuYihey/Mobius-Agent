# Agent-native 插件契约（2026-12-05）

> 这是插件页面（沙箱 WebView 里的单文件 HTML）与宿主之间的**唯一**接口说明。
> 宿主侧实现在 `plugin/PluginHostApi.kt` / `plugin/PluginJavascriptBridge.kt` / `plugin/PluginPageFacade.kt`。
> 页面作者（人或 agent）只需要照这份写。

## 0. 一个插件由什么组成

```
plugins/<pluginId>/
  manifest.json      声明 id / 槽位 / 能力 / 查询 / 工具
  ui/index.html      单文件页面（HTML + CSS + JS 全部内联）
```

- **只有一种插件**：预装的三个（待办 / 记账 / 重要日子）和对话里当场造的同权，都能更新、删除、被更好的版本顶掉。
- **待办（`com.mobius.todo`）不可删除**，其余插件都可以删。
- 页面跑在沙箱 WebView 里：**不联网、不读本地文件、不能跳转外链**。内联 SVG / Canvas / CSS 动画都可以用。

## 1. 页面可用的 JS API（`window.Mobius`）

| 调用 | 签名 | 说明 |
|---|---|---|
| `Mobius.query(name, params)` | `(string, object) => string` | 只读查询，返回 JSON 字符串 |
| `Mobius.mutate(name, params)` | `(string, object) => string` | 写入，返回 JSON 字符串 |
| `Mobius.emit(event, payload)` | `(string, object) => string` | **把「用户刚刚做了什么」上报给宿主**，宿主会排进 agent 信箱，让 agent 重新推理 |
| `Mobius.theme()` | `() => string` | 当前主题 token（JSON 字符串） |
| `Mobius.toast(msg)` | `(string) => void` | 底部轻提示 |
| `Mobius.setSummary(text)` | `(string) => void` | 告诉宿主工作区入口那一行摘要显示什么 |
| `Mobius.pluginId()` | `() => string` | 自己的插件 id |
| `Mobius.capabilities()` | `() => string` | 自己申请到的能力，逗号分隔 |

**错误语义**：`query` / `mutate` 失败时**抛 `Error`**（`{"error": "..."}` 会被解包成异常），页面必须 `try/catch`，不要把失败当空数据。

**宿主回调页面**（必须实现）：

| 钩子 | 何时被调用 | 页面该做什么 |
|---|---|---|
| `window.__dfOnChange()` | 数据在别处被改了（通常是 agent 写了数据） | 重新查询并重绘 |
| `window.__dfHandleTool(name, args)` | agent 调用本插件声明的工具 | 直接改数据并返回结果对象 |

## 2. 主题：只用 CSS 变量

宿主在 `<head>` 注入下面 8 个变量，深浅色自动切换。**页面不许写死颜色**（强调色也用 `color-mix(in srgb, var(--df-primary) 12%, transparent)` 这类派生）。

```css
:root {
  --df-primary;          /* 主色（深海蓝） */
  --df-bg;               /* 页面底 */
  --df-surface;          /* 卡片 */
  --df-surface-variant;  /* 卡片上的次级块 */
  --df-text;             /* 正文 */
  --df-text-secondary;   /* 次要文字 */
  --df-accent;           /* 唯一暖色点缀 */
  --df-radius: 20px;     /* 圆角基准 */
}
```

宿主同时注入 `html, body { margin:0; background: var(--df-bg); color: var(--df-text); font-family: -apple-system, 'PingFang SC', 'Noto Sans SC', sans-serif; }`。

## 3. 宿主数据接口

manifest 的 `queries` 必须列出要用的接口名，`capabilities` 必须申请对应能力。

### 读

| 接口 | 参数 | 返回 |
|---|---|---|
| `todo.todaySummary` | — | `{ text }` |
| `todo.listToday` | — | `{ items: [{ id, content, done }] }` |
| `ledger.summary` | — | `{ text }` |
| `ledger.sumByCategory` | — | `{ items: [{ category, totalCents }], totalCents }`（本月） |
| `ledger.list` | `{ from?, to? }` | `{ items: [{ id, amountCents, note, category, occurredAt }], from, to }` |
| `weight.summary` | — | `{ text, latestKg, count, firstKg, changeKg, latestAt }` |
| `weight.list` | — | `{ items: [{ id, kg, recordedAt, note }] }` |
| `day.list` | — | `{ items: [{ id, title, type, month, day, year, note, remindBeforeDays, direction, daysLeft, daysSince, nextDate, weekday }] }` |
| `day.summary` | — | `{ text }` |
| `cycle.status` | — | `{ records: [{ id, startDate, periodDays, cycleLength }], averageLength, nextStart, nextStartDate, daysUntilNext, reminders: [{ id, title, atMillis }], text }` |
| `cycle.prediction` | — | `{ nextStart, averageLength, text }`（`cycle.status` 的精简版） |
| `prefs.get` | `{ key }` | `{ value }` |
| `storage.list` | `{ collection }` | `{ items: [ { ...doc, _id } ] }`（`_id` 是这一行的 id） |

`day.list` 字段说明：

- `direction`：`"countdown"`（倒数日：距离下一次发生还有 `daysLeft` 天）或 `"countup"`（正数日：从那天起已经 `daysSince` 天）。
- `nextDate`：`yyyy-MM-dd`，下一次发生的日期（`countup` 时为起始日）。
- `weekday`：下一次发生是星期几（1=周一 … 7=周日）。

### 写

| 接口 | 参数 | 返回 |
|---|---|---|
| `todo.add` | `{ content }` | `{ id }` |
| `todo.setDone` | `{ id, done }` | `{}` |
| `todo.remove` | `{ id }` | `{}` |
| `ledger.add` | `{ amount \| amountCents, note, category?, occurredAt? }` | `{ id, category }` |
| `ledger.setCategory` | `{ id, category }` | `{ ok }` |
| `weight.add` | `{ kg, recordedAt?, note? }` | `{ id }` |
| `weight.remove` | `{ id }` | `{ ok }` |
| `day.add` | `{ title, type?, month, day, year?, note?, remindBeforeDays?, direction? }` | `{ id, remindAt }` |
| `day.remove` | `{ id }` | `{ ok }` |
| `cycle.add` | `{ startDate: "yyyy-MM-dd", periodDays?, cycleLength? }` | `{ id }` |
| `cycle.remove` | `{ id }` | `{ ok }` |
| `prefs.set` | `{ key, value }` | `{}` |
| `storage.put` | `{ collection, doc }` | `{ id }` |
| `storage.remove` | `{ id }` | `{ ok }` |

`day.add` 的 `direction`：

- `"countdown"`（默认）：生日、纪念日、未来的某一天。宿主每年自动排一条提前 `remindBeforeDays` 天的提醒。
- `"countup"`：正数日 / 纪念日，**必须给 `year`**。从那天开始算「已经第 N 天」。只有显式传 `remindYearly: true` 才会每年提醒。

## 4. 用户动作即事件（agent-native 的关键）

页面上**用户自己做的每一次写操作**，都要紧跟一次 `Mobius.emit`：

```js
Mobius.mutate('todo.setDone', { id: 12, done: true });
Mobius.emit('todo.done', { id: 12, content: '交房租', remaining: 2 });
```

- 事件名用 `领域.动作`（`todo.done` / `ledger.added` / `day.added` / `cycle.recorded` …）。
- payload 要带上**agent 重新推理需要的事实**（改了什么、现在还剩什么），不要只报一个 id。
- 宿主会**去抖合并**（同一插件短时间内的多次写合成一次 agent 回合），不会每点一下都调一次模型。
- agent 收到后可以：重新推理 → 调整预测 / 改插件页面 / 设新的 timer → 也可以决定**不说话**（`stay_silent`）。

**页面里不要放「让 agent 做」「问 agent」这类入口** —— 所有和 agent 的交互都在聊天页。

## 5. 页面设计规范（审美底线）

- **数据决定可视化**：趋势用折线/面积，占比用环或条，日期用日历，倒数/正数用大数字卡，分布用分段条。不要所有插件都长成一张列表。
- 层级靠**明度分层**（`--df-bg` → `--df-surface` → `--df-surface-variant`），不靠堆阴影；浮层才用阴影。
- 圆角统一走 `--df-radius` 的倍数（10 / 14 / 20）；同类组件同圆角。
- 字号只用 4 档：11 / 13 / 15 / 22+，数字一律 `font-variant-numeric: tabular-nums`。
- 动效克制：入场 180–260ms 淡入 + 6px 上移；数字变化有过渡；不要弹跳堆叠。
- 点击热区 ≥ 44×44dp；正文 15px 起；不出现横向滚动。
- 空态要有一句人话（不是「暂无数据」）。
- 文案短，不解释标题，不堆副标题。

## 6. 最小骨架

```html
<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<title>插件名</title>
<style>
  * { box-sizing: border-box; -webkit-tap-highlight-color: transparent; }
  body { margin: 0; padding: 20px 18px 120px; }
  .card { background: var(--df-surface); border-radius: var(--df-radius);
          border: 1px solid color-mix(in srgb, var(--df-text) 7%, transparent); padding: 16px; }
</style>
</head>
<body>
  <div id="root"></div>
<script>
(function () {
  function query(name, params) { return JSON.parse(Mobius.query(name, JSON.stringify(params || {}))); }
  function mutate(name, params) { return JSON.parse(Mobius.mutate(name, JSON.stringify(params || {}))); }
  function emit(event, payload) { try { Mobius.emit(event, JSON.stringify(payload || {})); } catch (e) {} }
  function render() { /* 查数据 → 画页面 */ }
  window.__dfOnChange = render;
  window.__dfHandleTool = function (name, args) { /* agent 工具入口 */ };
  render();
})();
</script>
</body>
</html>
```

## 7. 可视化范式库

`assets/skills/plugin-viz.md` 是内置 skill，agent 在造/改插件前先读它（工具 `plugin.skill`），里面按「数据长什么样 → 用哪种可视化」给了范式和反例。
