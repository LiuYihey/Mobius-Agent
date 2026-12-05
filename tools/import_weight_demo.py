"""从设备导出体重插件，改成仓库里的演示案例，并修掉重复的「记一笔」。

用法：python tools/import_weight_demo.py
"""
import json
import os
import subprocess

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ADB = os.path.join(os.environ["LOCALAPPDATA"], "Android", "Sdk", "platform-tools", "adb.exe")
PKG = "com.deepfocus.app"
DST = os.path.join(ROOT, "app", "src", "main", "assets", "plugins-demo", "com.mobius.weight")


def adb(*args):
    return subprocess.run([ADB, *args], capture_output=True).stdout


def pull(path):
    return adb("shell", "run-as", PKG, "cat", path).decode("utf-8", "replace")


os.makedirs(os.path.join(DST, "ui"), exist_ok=True)

manifest = json.loads(pull("files/plugins/com.deepfocus.weight/manifest.json"))
manifest["id"] = "com.mobius.weight"
manifest["version"] = "1.1.0"
manifest["description"] = "记体重，看曲线"
with open(os.path.join(DST, "manifest.json"), "w", encoding="utf-8", newline="") as f:
    json.dump(manifest, f, ensure_ascii=False, indent=2)

html = pull("files/plugins/com.deepfocus.weight/ui/index.html")
before = html.count("记一笔")
html = html.replace("<h2>记一笔</h2>", "<h2>记录</h2>")
html = html.replace('id="add">记一笔<', 'id="add">记录<')
html = html.replace("记一笔，曲线就出来了", "记下第一条，曲线就出来了")
with open(os.path.join(DST, "ui", "index.html"), "w", encoding="utf-8", newline="") as f:
    f.write(html)

print(f"「记一笔」 {before} 处 -> {html.count('记一笔')} 处（剩下的在句子里）")
print("导出到", os.path.relpath(DST, ROOT))
