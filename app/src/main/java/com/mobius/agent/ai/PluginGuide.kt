package com.mobius.agent.ai

/**
 * 插件开发规范（给 agent 看的一份完整说明）
 *
 * 为什么不放在系统提示里常驻
 * --------------------------
 * 规范很长，每轮都塞会把上下文和注意力一起吃掉；
 * 但它又必须**一次拿全** —— 之前 agent 靠 plugin.read 读别人的插件去猜写法，
 * 一读就是五六轮。现在改成：要造/改插件时调一次 plugin.guide，
 * 规范、骨架、最小模板一起给，下一步直接写。
 */
object PluginGuide {

    /** 给模型看的完整规范 */
    val TEXT: String = """
【插件是什么】
一个插件 = manifest（JSON）+ 单文件页面（ui/index.html），页面跑在沙箱 WebView 里。
agent 和工作区共用同一套宿主接口，所以「页面上能做的事」和「你调工具能做的事」是同一套校验。

【工作流】
1. 要造/改插件，先调用一次 plugin.guide（本说明），下一步直接写，不需要读别人的插件源码。
2. **写页面前再读一次 plugin.skill** —— 里面是「什么数据该配什么图」的范式库（趋势/占比/日历/倒数日/正数日…）和反例清单。
3. plugin.create 一次给全 manifest + html；只改槽位/入口/能力时用 plugin.update 只传 manifest。
4. 装完可以 plugin.inspect 看布局数字（横向溢出、点击区），不是门禁。
5. 改坏了（页面空白、工具返回 null）→ plugin.restore(id) 还原上一版，再重写。
6. 日常读写数据用 plugin.data(id, name, params)，不用为了记一笔去改插件。
7. 已经有现成的演示插件（com.mobius.calorie 拍照算卡路里、com.mobius.cycle 经期记录与预测），
   用户提这类需求时先 plugin.demo 装上，再按需要改；不要从零重写。
8. 你发现用户可能需要某个新功能时，**先用 plugin.propose 提出来**，等用户点了「让它做」再 plugin.create。
   不打招呼就造东西是错的。

【manifest 骨架】
{"id":"com.you.thing","name":"显示名","version":"1.0.0","description":"一句话","theme":"mint",
 "slots":[
   {"slot":"workspace.entry","label":"入口名","order":10,
    "summaryFrom":{"collection":"records","field":"kg","sortBy":"at"},
    "summaryTemplate":"{{latest}} kg · 较上次 {{delta}} kg（累计 {{total}} kg）"},
   {"slot":"workspace.page","entry":"ui/index.html","title":"页面标题"}],
 "capabilities":["storage"],
 "queries":["storage.list","storage.put"],
 "tools":[{"name":"thing.add","description":"记一笔","schema":{"type":"object","properties":{"kg":{"type":"number"}},"required":["kg"]}}]}

theme：页面主色系，必填其一 —— sky（待办/计划）、mint（记账/习惯）、peach（生日/回忆）、
lavender（体重/健康）、rose（情绪/关系）、sand（旅行/收藏）。按需求选，不要一律 sky。
槽位：workspace.entry / workspace.page / chat.action / focus.overlay / home.widget / settings.section / theme.override
能力：db:read|write:{ledger,todo,weight,important_days,cycles} / notify / reminder / prefs / data:read / storage
queries：页面和你都能调的名字（读和写都列进来）；你调 plugin.data 时只能用它里面或 tools 里声明过的名字。
tools：页面负责执行的工具，页面必须实现 window.__dfHandleTool(name, args)（返回对象或 Promise）。

【入口摘要：优先声明式】
数据放在插件自己的 storage 里时，用 summaryFrom 让宿主直接算 —— 不经过页面，同步、零延迟、冷启动也准：
  "summaryFrom":{"collection":"weights","field":"kg","sortBy":"at"}
  doc 里 deleted:true 视为软删除，不参与统计。
模板可用：{{latest}} {{prev}} {{delta}} {{first}} {{total}} {{count}} {{sum}} {{avg}}
（latest 最新值，delta 与上一次的差，total 与第一次的差，count 条数，sum 求和，avg 平均）
只有页面才算得出来的摘要，才写成 "summaryQuery":"前缀.summary"（名字要在 queries 或 tools 里声明），
页面返回 {text:"…"} 或字段 + summaryTemplate。

【页面协议】
- Mobius.query(name, params) / Mobius.mutate(name, params)：同步返回 JSON 字符串，自己 JSON.parse。
  params 传对象或 JSON.parse 后的字符串都行；**失败会抛 Error**，不要静默当空数据。
- Mobius.emit(event, params)：**用户刚做了什么，要告诉宿主** —— 宿主会把它当事件送给你，让你重新推理。
  事件名用「领域.动作」（todo.done / ledger.added / day.added / cycle.recorded…），
  params 里带上你需要的事实（改了什么、现在还剩什么）。
  **每一次用户写操作之后都要 emit 一次**：你才知道数据变了，可以改预测、挂 timer、改页面。
  同一插件短时间内的多次写会被合并，不会每点一下都跑一轮模型。
- Mobius.toast('…')：底部提示。
- Mobius.setSummary('…')：数据变化后推一行入口摘要，工作区立刻刷新（推荐每个写操作后都调）。
- Mobius.theme()：主题 token。
- 主题变量：--df-primary / --df-bg / --df-surface / --df-surface-variant / --df-text / --df-text-secondary / --df-accent / --df-warm / --df-info / --df-positive / --df-caution / --df-on-primary / --df-radius-sm / --df-radius-md / --df-radius-lg
- 颜色只用这些变量和 color-mix 派生，不写死十六进制，不抄模板里的深蓝色值。
- 主色用于主要按钮/数字/图表，accent 与 info 只用于协调的第二分类或对照分组；状态色只表达状态。
- 页面底色可以用 color-mix(in srgb, var(--df-primary) 5%, var(--df-bg))，主卡片用 var(--df-surface)。
- 同一屏不要重复同义标题和按钮（例如标题「记录」+ 按钮「记录」）；按钮写清动作，如「保存这次体重」。
- 页面必须实现 window.__dfOnChange()：别处（尤其是你）改了数据，宿主会调它，页面要能重画。
- 页面必须给用户留手动输入/编辑入口；你负责读写同一份数据。
- **长期使用**：流水、账目、体重、日记等必须预留月份/日期切换、筛选或分页入口，不能只显示当前月或最近一屏；
  宿主列表接口支持 from/to 时，把选择的区间传给 summary / sumByCategory / list。查看历史区间时不要覆盖当前状态摘要。
- 分类、标签等要允许用户以后自定义和修正；大量历史记录按时间区间或分页读取，不假设数据永远只有几十条。
- **不要有 unnecessary secondary descriptions**：不写重复副标题、产品原理、提前辩解、安抚或“你可以……”式教学；
  只留字段标签、必要权限/风险说明、真实错误原因和不可恢复操作确认。空态只留一句必要引导。
- **页面里不要放「让 agent 做 / 问 agent」这类入口** —— 所有对话都在聊天页，页面只管数据和展示。

【宿主数据接口】
读：todo.todaySummary / todo.listToday / ledger.summary / ledger.sumByCategory / ledger.list /
    weight.summary / weight.list / day.list / day.summary / cycle.prediction / cycle.status /
    prefs.get / storage.list
写：todo.add / todo.setDone / todo.remove / ledger.add / ledger.setCategory / weight.add / weight.remove /
    day.add / day.remove / cycle.add / cycle.remove / prefs.set / storage.put / storage.remove
storage.list(collection) 返回 {items:[…]}，每项带 _id（宿主那一行的 id，删它要用）；
storage.put(collection, doc) 追加一条；storage.remove(id) 删一条。
day.add 支持 direction：countdown（倒数日，默认，每年自动提醒）/
  countup（正数日，从 year 那天起算「已经第 N 天」，必须给 year，默认不每年提醒）。
day.list 每项带 direction / daysLeft / daysSince / nextDate / weekday。
cycle.status 返回最近记录、平均周期、下次预计日期和已经排好的提醒（你要重新推理时先查它）。

【最小可运行模板】
manifest 用上面的骨架；页面直接照抄这份，改字段和文案即可：
""" + "```html" + """
<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
:root{--r-lg:var(--df-radius-lg,20px);--line:color-mix(in srgb,var(--df-text) 9%,transparent)}
body{margin:0;padding:16px;background:color-mix(in srgb,var(--df-primary) 3%,var(--df-bg));color:var(--df-text);font-family:-apple-system,'PingFang SC',sans-serif}
.card{background:var(--df-surface);border:1px solid var(--line);border-radius:var(--r-lg);padding:16px}
.row{display:flex;gap:8px;margin-top:12px}
input{flex:1;min-height:44px;box-sizing:border-box;border:1px solid var(--line);border-radius:12px;padding:0 12px;font:inherit;background:var(--df-bg);color:var(--df-text)}
button{min-height:44px;border:0;border-radius:12px;background:var(--df-primary);color:var(--df-on-primary);padding:0 18px;font:inherit}
#list{line-height:1.9;color:var(--df-text-secondary)}
</style></head><body>
<div class="card">
  <div id="list">还没有记录</div>
  <div class="row"><input id="value" inputmode="decimal" placeholder="记一笔"><button onclick="save()">保存</button></div>
</div>
<script>
var C = 'records';
function parse(text){ try { return JSON.parse(text) } catch(e){ return {} } }
async function items(){
  var data = parse(await Mobius.query('storage.list', {collection:C}));
  return (data.items || []).filter(function(d){ return !d.deleted });
}
async function load(){
  var all = await items();
  document.getElementById('list').textContent = all.length ? all.map(function(d){ return d.value }).join(' · ') : '还没有记录';
}
async function save(){
  var input = document.getElementById('value');
  var value = Number(input.value);
  if(!value) return;
  await Mobius.mutate('storage.put', {collection:C, doc:{value:value, at:Date.now()}});
  input.value = '';
  await load();
  var all = await items();
  Mobius.setSummary(value + '（共 ' + all.length + ' 条）');
  // 告诉宿主「用户刚做了什么」：宿主会把它当事件送给你，让你重新推理
  Mobius.emit('demo.added', {value:value, count:all.length});
}
// 别处（尤其是你）改了数据 → 宿主会调这个，页面要能重画
window.__dfOnChange = function(){ load(); };
window.__dfHandleTool = async function(name, args){
  if(name === 'demo.add'){
    await Mobius.mutate('storage.put', {collection:C, doc:{value:Number(args.value), at:Date.now()}});
    await load();
    return {ok:true};
  }
  return {error:'unknown tool: ' + name};
};
load();
</script></body></html>
""" + "```" + """

【硬规则】
- html 只写单文件：不引外部脚本/字体/图片，不联网。
- 不要回写「已截断」的 html；要改整页就重写完整的一份。
- 上面这个骨架就是唯一格式，不用再读别的插件来模仿。
- 少读多写：规范和模板都在这里，读完直接交付。
- 同一屏里不要出现两个意思相同的按钮或标签：主按钮把动作说清楚（「记录」「记下来」「存这一笔」），次级区域不要再重复同一个词；每个按钮只回答一件事。
""".trimIndent()
}
