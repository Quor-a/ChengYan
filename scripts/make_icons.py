#!/usr/bin/env python
# -*- coding: utf-8 -*-
"""
从一张方形吉祥物原图生成 Android 图标全套资源。

为什么要脚本而不是手抠：图标一共 11 个文件、5 种密度，主色/安全区/单色层
只要有一个不一致，桌面上就会出现「某个 ROM 上偏小一圈」「主题图标是块实心砖」。
这里把「去背 → 裁切 → 按安全区缩放 → 各密度重采样」固化下来，换图只改 SOURCE。

只依赖 Pillow（不装 numpy：这台机器 pip 拉包会卡住，纯 PIL 的逐像素操作
在 1080² 上也就一两秒，没必要为它引一个依赖）。

用法：
    python scripts/make_icons.py [原图路径]

产物：
    res/mipmap-*/ic_launcher_foreground.png   自适应图标前景（透明底，内容压在 60% 安全区内）
    res/mipmap-*/ic_launcher_monochrome.png   主题图标单色层（纯白剪影，系统自己染色）
    res/drawable-nodpi/brand_cat.png          应用内品牌图（SeltranMark 用，几乎铺满）
"""
import os
import sys

from PIL import Image, ImageChops, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
RES = os.path.join(ROOT, "app", "src", "main", "res")
# 🔴 原图必须**跟着仓库走**，不能再指向 Downloads 里的临时文件。
#    历史上默认值指向上一次用户给的图，换图时忘了传参 → 生成的还是旧猫，
#    用户连提两次「还用旧的」。现在唯一权威 = scripts/icon-source.jpg，
#    换图流程固定为：覆盖这个文件 → 跑脚本 → 不传任何参数。
SOURCE = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
    os.path.dirname(os.path.abspath(__file__)), "icon-source.jpg"
)

# adaptive-icon 的 108dp 画布里，安全区是中间 66dp 的圆。
# 前景内容按 60% 摆，任何形状的遮罩（圆/方圆/水滴）都不会切到猫耳朵和尾巴。
ADAPTIVE_FILL = 0.60
DENSITIES = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}
BRAND_PX = 256
BRAND_FILL = 0.92
BG_TOL = 22          # 与底色的灰度差小于它就当作「可能是背景」
FEATHER = 1.1        # 边缘羽化半径（px）


def border_color(img: Image.Image) -> int:
    """取边框灰度中位数当底色（原图是均匀米白，四周没有渐变）。"""
    g = img.convert("L")
    w, h = g.size
    vals = []
    for x in range(0, w, 7):
        vals += [g.getpixel((x, 3)), g.getpixel((x, h - 4))]
    for y in range(0, h, 7):
        vals += [g.getpixel((3, y)), g.getpixel((w - 4, y))]
    vals.sort()
    return vals[len(vals) // 2]


def cut_background(img: Image.Image) -> Image.Image:
    """把与四边同色的**连通**区域去掉，返回带 alpha 的图。

    不能按颜色阈值全图抠：猫的脸是浅灰，与米白底只差 ~32 个灰阶，
    一抠就把脸抠没了。所以先取边框底色，再从四条边做连通扩散 ——
    只有与外部相连的同色像素才算背景；脸被黑边包着，永远扩散不进去。
    """
    g = img.convert("L")
    bg = border_color(img)
    diff = ImageChops.difference(g, Image.new("L", g.size, bg))
    near_bg = diff.point(lambda v: 255 if v < BG_TOL else 0)

    # 连通扩散：MaxFilter(15) 每轮向四周长 7px，与 near_bg 取交集限制在背景色内
    seed = Image.new("L", g.size, 0)
    seed.paste(255, (0, 0, g.width, 4))
    seed.paste(255, (0, g.height - 4, g.width, g.height))
    seed.paste(255, (0, 0, 4, g.height))
    seed.paste(255, (g.width - 4, 0, g.width, g.height))
    seed = ImageChops.multiply(seed, near_bg)
    for _ in range(400):
        grown = ImageChops.multiply(seed.filter(ImageFilter.MaxFilter(15)), near_bg)
        if ImageChops.difference(grown, seed).getbbox() is None:
            break
        seed = grown

    alpha = ImageChops.invert(seed).filter(ImageFilter.GaussianBlur(FEATHER))
    out = img.convert("RGBA")
    out.putalpha(alpha)
    return out


def trimmed(img: Image.Image, thr: int = 12) -> Image.Image:
    """按 alpha 裁到内容外接框。"""
    bbox = img.getchannel("A").point(lambda v: 255 if v > thr else 0).getbbox()
    return img.crop(bbox) if bbox else img


def fit(cat: Image.Image, canvas: int, fill: float) -> Image.Image:
    """把猫等比缩进 canvas 的 fill 比例内，居中，透明底。"""
    box = int(round(canvas * fill))
    scale = min(box / cat.width, box / cat.height)
    size = (max(1, int(round(cat.width * scale))), max(1, int(round(cat.height * scale))))
    scaled = cat.resize(size, Image.LANCZOS)
    out = Image.new("RGBA", (canvas, canvas), (0, 0, 0, 0))
    out.paste(scaled, ((canvas - size[0]) // 2, (canvas - size[1]) // 2), scaled)
    return out


def silhouette(fg: Image.Image) -> Image.Image:
    """主题图标单色层：用 alpha 当形状，填纯白（系统会按壁纸染色）。"""
    out = Image.new("RGBA", fg.size, (255, 255, 255, 255))
    out.putalpha(fg.getchannel("A"))
    return out


def main() -> None:
    cat = trimmed(cut_background(Image.open(SOURCE)))
    print("内容框:", cat.size, " 宽高比 %.2f" % (cat.width / cat.height))

    for dens, px in DENSITIES.items():
        d = os.path.join(RES, "mipmap-" + dens)
        os.makedirs(d, exist_ok=True)
        fg = fit(cat, px, ADAPTIVE_FILL)
        fg.save(os.path.join(d, "ic_launcher_foreground.png"), optimize=True)
        silhouette(fg).save(os.path.join(d, "ic_launcher_monochrome.png"), optimize=True)
        print("   ", dens, px, "ok")

    brand_dir = os.path.join(RES, "drawable-nodpi")
    os.makedirs(brand_dir, exist_ok=True)
    fit(cat, BRAND_PX, BRAND_FILL).save(os.path.join(brand_dir, "brand_cat.png"), optimize=True)
    print("    brand_cat.png", BRAND_PX, "ok")

    # 自检预览：贴到图标底色上看实际观感（写 build/，不进 res）
    os.makedirs(os.path.join(ROOT, "build"), exist_ok=True)
    preview = Image.new("RGBA", (432, 432), (250, 246, 236, 255))
    preview.alpha_composite(fit(cat, 432, ADAPTIVE_FILL))
    preview.convert("RGB").save(os.path.join(ROOT, "build", "icon_preview.png"))
    print("    预览: build/icon_preview.png")


if __name__ == "__main__":
    main()
