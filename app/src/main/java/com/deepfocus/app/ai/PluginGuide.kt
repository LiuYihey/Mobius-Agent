package com.deepfocus.app.ai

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
2. plugin.create 一次给全 manifest + html；只改槽位/入口/能力时用 plugin.update 只传 manifest。
3. 装完可以 plugin.inspect 看布局数字（横向溢出、点击区），不是门禁。
4. 改坏了（页面空白、工具返回 null）→ plugin.restore(id) 还原上一版，再重写。
5. 日常读写数据用 plugin.data(id, name, params)，不用为了记一笔去改插件。

【manifest 骨架】
{"id":"com.you.thing","name":"显示名","version":"1.0.0","description":"一句话",
 "slots":[
   {"slot":"workspace.entry","label":"入口名","order":10,
    "summaryFrom":{"collection":"records","field":"kg","sortBy":"at"},
    "summaryTemplate":"{{latest}} kg · 较上次 {{delta}} kg（累计 {{total}} kg）"},
   {"slot":"workspace.page","entry":"ui/index.html","title":"页面标题"}],
 "capabilities":["storage"],
 "queries":["storage.list","storage.put"],
 "tools":[{"name":"thing.add","description":"记一笔","schema":{"type":"object","properties":{"kg":{"type":"number"}},"required":["kg"]}}]}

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
- DeepFocus.query(name, params) / DeepFocus.mutate(name, params)：同步返回 JSON 字符串，自己 JSON.parse。
  params 传对象或 JSON.parse 后的字符串都行；**失败会抛 Error**，不要静默当空数据。
- DeepFocus.toast('…')：底部提示。
- DeepFocus.setSummary('…')：数据变化后推一行入口摘要，工作区立刻刷新（推荐每个写操作后都调）。
- DeepFocus.theme()：主题 token。
- 主题变量：--df-primary / --df-bg / --df-surface / --df-surface-variant / --df-text / --df-text-secondary / --df-accent / --df-radius
- 页面必须给用户留手动输入/编辑入口；你负责读写同一份数据。

【宿主数据接口】
读：todo.todaySummary / todo.listToday / ledger.summary / ledger.sumByCategory / ledger.list /
    weight.summary / weight.list / day.list / day.summary / cycle.prediction / prefs.get / storage.list
写：todo.add / todo.setDone / todo.remove / ledger.add / ledger.setCategory / weight.add / weight.remove /
    day.add / day.remove / cycle.add / prefs.set / storage.put
storage.list(collection) 返回 {items:[…]}；storage.put(collection, doc) 追加一条。

【最小可运行模板】
manifest 用上面的骨架；页面直接照抄这份，改字段和文案即可：
""" + "```html" + """
<!doctype html><html lang="zh"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>
:root{--df-primary:#2F5D8C;--df-bg:#FFFFFF;--df-surface:#FBFCFD;--df-surface-variant:#F3F6F9;--df-text:#1C2A38;--df-text-secondary:#6B7A8B;--df-accent:#E8A87C;--df-radius:20px}
body{margin:0;padding:16px;background:var(--df-bg);color:var(--df-text);font-family:-apple-system,'PingFang SC',sans-serif}
.card{background:var(--df-surface);border-radius:var(--df-radius);padding:16px}
.row{display:flex;gap:8px;margin-top:12px}
input{flex:1;min-height:44px;box-sizing:border-box;border:1px solid var(--df-surface-variant);border-radius:12px;padding:0 12px;font:inherit;background:#fff;color:var(--df-text)}
button{min-height:44px;border:0;border-radius:12px;background:var(--df-primary);color:#fff;padding:0 18px;font:inherit}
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
  var data = parse(await DeepFocus.query('storage.list', {collection:C}));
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
  await DeepFocus.mutate('storage.put', {collection:C, doc:{value:value, at:Date.now()}});
  input.value = '';
  await load();
  var all = await items();
  DeepFocus.setSummary(value + '（共 ' + all.length + ' 条）');
}
window.__dfHandleTool = async function(name, args){
  if(name === 'demo.add'){
    await DeepFocus.mutate('storage.put', {collection:C, doc:{value:Number(args.value), at:Date.now()}});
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
""".trimIndent()
}
