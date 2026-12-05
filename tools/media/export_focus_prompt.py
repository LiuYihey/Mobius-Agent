#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""导出《专注页视频 Prompt 包》到 docs/专注页视频Prompt.md。

视频制作环节已取消 —— 登场/喂食/换装全部改用 dsh-pet 的 GIF 动作库。
**唯一还需要视频的是专注页书房**：9:16 全屏 + 环境音，GIF 做不出沉浸感。

这一段视频的定位：
- 全屏竖屏（9:16），铺满专注计时页背景
- 循环播放，用户专注 30 分钟也不该看到重复的僵硬画面
- 大肥鱼在画面里「陪着看书」，偶尔有小动作
- 要有环境音（翻书声、鸟鸣、笔尖沙沙声）—— 沉浸感的来源

用法：python export_focus_prompt.py
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
APP = os.path.dirname(os.path.dirname(HERE))
DOCS = os.path.join(APP, "docs")
OUT = os.path.join(DOCS, "专注页视频Prompt.md")
REFS = os.path.join(APP, "artwork", "refs")

WHALE_FOCUS = os.path.join(REFS, "whale_focus_view.png")
WHALE_WINTER_FOCUS = os.path.join(REFS, "whale_winter_focus_view.png")

# 共通风格：与场景库保持一致
STYLE = """日式动漫插画风格，Q 版二头身比例，干净的粗描边线稿，柔和的赛璐璐上色，扁平淡雅的配色，明亮柔和的光线，高细节。"""

HEADER = """# 专注页视频 Prompt 包（1 段 · 9:16）

Mobius 大肥鱼专注陪伴 App

> **为什么只剩这一段视频**
>
> 原来的 9 段视频（登场 / AI 串门 / 换装 / 专注页）已全部取消制作。
> 登场、喂食、换装改用 dsh-pet 的一百多个透明 GIF 动作库
> （[仓库](https://github.com/PC2005-cloud/dsh-pet)），转码成 animated WebP，
> 体积小、动作多、随装随用。
>
> **只有专注页书房还用视频** —— 它要 9:16 全屏铺满、
> 要有环境音（翻书、鸟鸣、笔尖沙沙），
> GIF 撑不起这种沉浸感，而且全屏放大会把 220×124 的小图拉糊。

---

## 规格

| 项 | 值 |
|---|---|
| 用途 | 专注计时页全屏背景 |
| 比例 | **9:16 竖屏** |
| 时长 | **20 秒**（要能无缝循环，见下方「循环要点」） |
| 分辨率 | 1080P（1920×1080 竖版）/ 1080×1920 |
| 首尾帧 | **不传** |
| 参考图 | 见下方各段 |
| 落地路径 | `artwork/videos/focus/bigfatfish.mp4` |

> **画面重心**：大肥鱼坐在书桌前看书，占画面下方约 1/3；
> 上方留出大片干净的天空/墙面 —— **计时器要浮在那儿**，
> 主角不能占满画面，否则数字压在脸上。

---

## 常服版

**参考图**（一张，直接上传，不要重画）：

```
{whale_focus}
```

**Prompt**（整段复制进豆包/即梦的「图生视频」）：

```text
{normal_prompt}
```

---

## 冬装版

**参考图**（一张）：

```
{whale_winter_focus}
```

**Prompt**：

```text
{winter_prompt}
```

---

## 怎么用

1. 豆包 / 即梦 → 视频生成 → 选**图生视频**
2. 上传对应的参考图（**只传 1 张**）
3. 复制该段的 prompt，一个字都不要改
4. 参数：时长 20 秒、1080P、9:16、**不传首尾帧**
5. 下载后改名，放进 `MobiusAgent/artwork/videos/focus/`：
   - `bigfatfish.mp4`（常服）
   - `bigfatfish_winter.mp4`（冬装，可选 —— 没有就退回常服版）
6. 跑安装脚本：

```bat
python tools\\media\\install_videos.py
```

> 安装脚本会：压缩到 H.264 baseline + yuv420p（Android 兼容）→
> 叠一层环境音（`tools/media/ambience.mp3`，首尾各淡入淡出 0.3 秒，
> 循环时不爆音）→ 装进 `app/src/main/assets/videos/focus/`。

---

## 验收标准

出片后对着这几条看一眼，不合格就重出：

- [ ] 大肥鱼在**画面下方**，上方留白够放计时器（至少 40% 高度是空的）
- [ ] 角色形象和参考图一致（深蓝发、女仆装、深蓝鱼尾、头顶呆毛）
- [ ] 动作是**看书 + 小动作**，不是大幅走动（大幅动作在循环里会很晕）
- [ ] 整体**安静**，没有夸张表情（专注页要的是「陪着你」的感觉）
- [ ] 首尾帧的**镜头和背景几乎一致**（要能无缝循环）
- [ ] 没有文字、字幕、水印
- [ ] 冬装版有雪/冷色调，但角色五官和常服是同一个人

---

## 目录

```
MobiusAgent/
  artwork/
    videos/focus/        ← 出片放这里
      bigfatfish.mp4        常服
      bigfatfish_winter.mp4 冬装（可选）
  tools/media/
    ambience.mp3          环境音（已有）
    install_videos.py     压缩 + 叠环境音 + 安装
```
"""

NORMAL = """画面：温暖安静的书房，大肥鱼坐在书桌前的椅子上，面前摊着一本书，捧着一本小书在读，视线落在书页上。书桌上有台灯、一小摞书、插着花的白瓷瓶。窗外是午后阳光透进来的窗，窗帘被风轻轻吹动，窗台上落着一小片树影在墙上晃。背景是浅奶油色的墙和木书架，整体暖色调，明亮通透。

动作：只有细微的小动作 —— 偶尔翻一页书，抬手撩一下垂到桌前的长发，眼睛跟着书页移动，读到有趣的地方嘴角微微翘一下又低头继续读，头发因为低头的动作轻轻晃两下。身体基本不移动。

镜头：固定机位，中景偏全身，人物居中偏下，占画面高度约三分之一。画面上方留出大面积干净的墙面和窗光，什么都不要放。景深轻微，背景的书架和窗有一点点虚化，视线集中在书本和角色的脸上。

氛围：安静、专注、有人在陪你一起看书的感觉。午后阳光斜斜照进来，尘埃在光里慢慢飘。

{style}
"""

WINTER = """画面：冬天的小书房，窗外飘着小雪，玻璃上有一层薄霜。屋里很暖，暖气片旁边放着一杯热可可，杯口冒着白气。大肥鱼穿着冬装（藏青色厚外套、白色毛边围巾、鲸鱼帽），坐在书桌前的椅子上，裹着围巾捧着书在读，鼻子和脸颊被冻得有点红。书桌上有台灯、一小摞书。屋里灯光暖黄，窗外是冷蓝色的雪景，一冷一暖对比。

动作：只有细微的小动作 —— 偶尔翻一页书，读着读着呼出一口白气，抬手把围巾往上拉一拉盖住下巴，睫毛上沾了一点雪花轻轻眨掉，眼睛跟着书页移动。身体基本不移动。

镜头：固定机位，中景偏全身，人物居中偏下，占画面高度约三分之一。画面上方留出大面积干净的墙面和窗光，什么都不要放。景深轻微，背景的书架和窗有一点点虚化。

氛围：冬天在自己房间里读书的温暖和安静，外面下着雪，屋里很暖。

{style}
"""


def main():
    os.makedirs(DOCS, exist_ok=True)
    text = HEADER.format(
        whale_focus=WHALE_FOCUS,
        whale_winter_focus=WHALE_WINTER_FOCUS,
        normal_prompt=NORMAL.format(style=STYLE),
        winter_prompt=WINTER.format(style=STYLE),
    )
    with open(OUT, "w", encoding="utf-8") as f:
        f.write(text)
    print(f"OK {OUT}  {len(text) / 1024:.1f} KB")

    missing = [p for p in (WHALE_FOCUS, WHALE_WINTER_FOCUS)
               if not os.path.exists(p)]
    if missing:
        print("缺参考图：" + ", ".join(missing))


if __name__ == "__main__":
    sys.exit(main())
