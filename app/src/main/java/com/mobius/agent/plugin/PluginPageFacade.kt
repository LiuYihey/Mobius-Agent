package com.mobius.agent.plugin

/**
 * 插件页的宿主接口门面
 *
 * 原生 bridge 只认 JSON 字符串，参数传对象会变成 "[object Object]"，
 * 页面拿到空数据还以为是「没有记录」—— 这是最难查的一类静默失败。
 *
 * 所以注入一个纯 JS 门面：
 * - query / mutate 的第二个参数**对象和字符串都收**；
 * - 返回里的 `{"error":…}` 直接抛 Error，页面不会再把失败当空数据；
 * - 其余方法原样转发。
 *
 * 页面侧统一只认 `window.Mobius`，不直接碰原生接口。
 */
object PluginPageFacade {

    /** 原生接口的注入名（页面不要直接用） */
    const val NATIVE_NAME = "__MobiusNative"

    /** 在页面脚本之前注入的门面 */
    val SCRIPT: String = """
        <script>
        (function(){
          var n = window['${NATIVE_NAME}'];
          if (!n) return;
          function norm(p){ return typeof p === 'string' ? p : JSON.stringify(p || {}); }
          function unwrap(text){
            var data = null;
            try { data = JSON.parse(text); } catch (e) {}
            if (data && data.error) {
              var error = new Error(data.error);
              if (data.code) error.code = String(data.code);
              if (data.cancelled) error.cancelled = true;
              throw error;
            }
            return text;
          }
          window.Mobius = {
            query: function(name, p){ return unwrap(n.query(name, norm(p))); },
            mutate: function(name, p){ return unwrap(n.mutate(name, norm(p))); },
            emit: function(event, p){ if (n.emit) return n.emit(String(event), norm(p)); },
            theme: function(){ return n.theme(); },
            toast: function(msg){ return n.toast(String(msg)); },
            setSummary: function(text){ if (n.setSummary) return n.setSummary(String(text)); },
            pluginId: function(){ return n.pluginId(); },
            capabilities: function(){ return n.capabilities(); }
          };
          // 旧插件仍使用 window.Mobius；新插件统一用 window.Mobius。
          window.Mobius = window.Mobius;
        })();
        </script>
    """.trimIndent()
}
