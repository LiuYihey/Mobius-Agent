package com.mobius.agent.ai

/**
 * 插件开发规范（给 agent 看的一份完整说明）
 *
 * 为什么不放在系统提示里常驻
 * --------------------------
 * 规范很长，每轮都塞会把上下文和注意力一起吃掉；
 * 但它又必须**一次拿全** —— 这份说明就是完整的接口契约，
 * 读完直接动手写，不用去翻别的插件源码。
 */
object PluginGuide {

    /** 给模型看的完整规范 */
    val TEXT: String = """
【插件是什么】
一个插件 = manifest（JSON）+ 单文件页面（ui/index.html），页面跑在沙箱 WebView 里。
agent 和工作区共用同一套宿主接口，所以「页面上能做的事」和「你调工具能做的事」是同一套校验。

【工作流：草稿 → 测试 → 推送】
1. plugin.skill 读可视化范式与配色，plugin.guide（本说明）读接口契约。
2. 造新插件：plugin.draft.write 落盘（先 manifest，再 html；页面长就 append 分几次写完）。
3. plugin.draft.read 随时看已经落盘的内容；plugin.draft.edit 改其中一段。
4. plugin.draft.test 跑测试：manifest 校验、页面协议、离屏渲染、工具试跑、接口声明核对。
5. 测试通过后 plugin.draft.publish 推送进工作区；没过就改草稿再测。
6. 改已装插件走另一条路：plugin.update.skill 读说明书 → plugin.update(id) 打开更新会话
   （只有它能把已装插件的完整代码读进草稿）→ draft.read 看结构 → draft.edit / draft.write 改 →
   draft.test → draft.publish。草稿测过、推过之后才能 report_to_user 汇报。
7. 改坏了（页面空白、工具返回 null）→ plugin.restore(id) 还原上一版，再开草稿重写。
8. 日常读写数据用 plugin.data(id, name, params)，不用为了记一笔去改插件。
9. 已经有现成的演示插件（com.mobius.calorie 拍照算卡路里、com.mobius.cycle 经期记录与预测），
   用户提这类需求时先 plugin.demo 装上，再按需要改。
10. 你发现用户可能需要某个新功能时，先用 plugin.propose 提出来，等用户点了「让它做」再动手。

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
槽位：workspace.entry / workspace.page（只有这两个，别的宿主还没实现）
能力：db:read|write:{ledger,todo,weight,important_days,cycles,events} / prefs / storage
queries：读接口必须在这里声明（宿主会校验）；写接口只校验能力，但建议也列上。
tools：页面负责执行的工具，页面必须实现 window.__dfHandleTool(name, args)（返回对象或 Promise）。
页面调用的每个宿主接口都要在 capabilities 里申请对应能力 —— 测试会逐个核对。

【入口摘要：优先声明式】
数据放在插件自己的 storage 里时，用 summaryFrom 让宿主直接算 —— 不经过页面，同步、零延迟、冷启动也准：
  "summaryFrom":{"collection":"weights","field":"kg","sortBy":"at"}
  doc 里 deleted:true 视为软删除，不参与统计。
模板可用：{{latest}} {{prev}} {{delta}} {{first}} {{total}} {{count}} {{sum}} {{avg}}
（latest 最新值，delta 与上一次的差，total 与第一次的差，count 条数，sum 求和，avg 平均）
只有页面才算得出来的摘要，才写成 "summaryQuery":"前缀.summary"（名字要在 queries 或 tools 里声明），
页面返回 {text:"…"} 或字段 + summaryTemplate。
名字写在 tools 里 = 页面算（宿主拉一次页面）；写在 queries 里且宿主认识 = 宿主算，页面不用管。

【页面协议】
- Mobius.query(name, params) / Mobius.mutate(name, params)：同步返回 JSON 字符串，自己 JSON.parse。
  params 传对象或 JSON.parse 后的字符串都行；失败会抛 Error，不要静默当空数据。
- Mobius.emit(event, params)：用户刚做了什么，要告诉宿主 —— 宿主会把它当事件送给你，让你重新推理。
  事件名用「领域.动作」（todo.done / ledger.added / day.added / cycle.recorded…），
  params 里带上你需要的事实（改了什么、现在还剩什么）。
  每一次用户写操作之后都要 emit 一次：你才知道数据变了，可以改预测、挂 timer、改页面。
  同一插件短时间内的多次写会被合并，不会每点一下都跑一轮模型。
- Mobius.toast('…')：底部提示。
- Mobius.setSummary('…')：只在入口摘要走页面工具（summaryQuery 的名字同时在 tools 里、宿主没有同名查询）时用 ——
  把刚算好的那行提前落缓存，省一次页面反查。用 summaryFrom 或宿主查询时不用调，宿主在写入后自己会重算。
- Mobius.theme()：主题 token。
- 主题变量：--df-primary / --df-bg / --df-surface / --df-surface-variant / --df-text / --df-text-secondary / --df-accent / --df-info / --df-positive / --df-caution / --df-on-primary / --df-warm / --df-radius-sm / --df-radius-md / --df-radius-lg
- 颜色只用这些变量和 color-mix 派生，不写死十六进制。
- 主色用于主要按钮/数字/图表，accent 与 info 只用于协调的第二分类或对照分组；状态色只表达状态。
- 页面底色可以用 color-mix(in srgb, var(--df-primary) 5%, var(--df-bg))，主卡片用 var(--df-surface)。
- 页面必须实现 window.__dfOnChange()：别处（尤其是你）改了数据，宿主会调它，页面要能重画。
- 页面必须给用户留手动输入/编辑入口；你负责读写同一份数据。
- 长期使用：流水、账目、体重、日记等要预留月份/日期切换、筛选或分页入口；
  宿主列表接口支持 from/to 时，把选择的区间传给 summary / sumByCategory / list。查看历史区间时不要覆盖当前状态摘要。
- 分类、标签等要允许用户以后自定义和修正；大量历史记录按时间区间或分页读取。
- 页面只管数据和展示，人机对话都在聊天页。

【宿主数据接口】
读：todo.todaySummary / todo.listToday / todo.listByDay / ledger.summary / ledger.sumByCategory / ledger.list /
    weight.summary / weight.list / day.list / day.summary / cycle.prediction / cycle.status /
    events.list / events.get / prefs.get / storage.list
写：todo.add / todo.update / todo.setDone / todo.setZone / todo.remove /
    ledger.add / ledger.update / ledger.setCategory / ledger.remove /
    weight.add / weight.update / weight.remove /
    day.add / day.remove / cycle.add / cycle.remove /
    events.add / events.update / events.remove / prefs.set / storage.put / storage.remove
宿主接口只要插件 capabilities 允许就能被 agent 通过 plugin.data 直接调用，
不要求 manifest 的 queries/tools 把每个动作逐条列出来；manifest 的 tools 主要给页面自定义动作。
events 是事件提醒资源：events.list / events.get / events.add / events.update / events.remove；
写完宿主自动重排提醒调度，kind=cycle 的经期提醒拒绝直接改删。
todo 不再按天删除：没做完的待办（重要 / 佛系一样）会自动顺延出现在 todo.listToday 里；
完成项保留 done=true 与 doneAt，仍留在列表里（只有 todo.remove 才永久删除）。
todo.listToday 返回今天 + 顺延来的未完成项 + 今天完成的顺延项；每条带 dayKey / doneAt / carried。
todo.listByDay(dayKey=yyyyMMdd) 查过去某一天原本的清单（含已完成状态，历史可回看）。
agent 缺某个动作时可以用 host.describe 看宿主资源目录，再用 tool.recipe.create 把资源操作组合成自己的工具配方（立即生效，不用改 App）。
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
body{margin:0;padding:16px;background:color-mix(in srgb,var(--df-primary) 3%,var(--df-bg));color:var(--df-text);line-height:1.65;font-family:'ChillRound',-apple-system,'PingFang SC',sans-serif}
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
  // 告诉宿主「用户刚做了什么」：宿主会把它当事件送给你，让你重新推理
  Mobius.emit('demo.added', {value:value, count:(await items()).length});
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

【单文件页面的约束】
- html 只写单文件：不引外部脚本/字体/图片，不联网。
- 同一屏里不要出现两个意思相同的按钮或标签：主按钮把动作说清楚（「记录」「记下来」「存这一笔」），次级区域不要再重复同一个词。
""".trimIndent()
}
