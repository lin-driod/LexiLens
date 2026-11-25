#!/usr/bin/env python3
"""
SnapLingo 应用图标处理 —— v1.2 F7

输入：AI 生成的 1536x1536 方形图（浅蓝白渐变背景 + 深蓝/亮蓝/橙色主体）
输出：
  1. ic_launcher_foreground.png  432x432，透明背景，主体居中缩放到安全区 61%
  2. ic_launcher_monochrome.png  432x432，透明背景，单色剪影（Android 13+ 主题图标）
  3. preview_48.png / preview_72.png   小尺寸验证图

关键决策：
- 背景用 **flood fill from border** 而不是亮度阈值。
  因为书页内部填充 (237,244,252) 与背景 (216,233,247) 亮度只差 13，
  阈值法会把书页一起吃掉；flood fill 会被深蓝轮廓线挡住，只吃外部。
- 主体缩放到 108dp 画布的 61% —— 自适应图标会裁掉外围约 25%，
  主体超过 61% 会被圆角/圆形遮罩切到。
"""
from PIL import Image
from collections import deque
import os

import sys

# 用法：
#   python3 make_launcher_icon.py <图片路径> [--fit-vertical 0.40]
#
# --fit-vertical N：把主体纵向放大到至少占画布 N（0~1）。
#   不传则严格保持源图比例（D-51 确立的默认行为）。
_args = [a for a in sys.argv[1:]]
SRC = (_args[0] if _args and not _args[0].startswith('--')
       else '/storage/emulated/0/Download/Operit/cleanOnExit/attachment_3935069383857314529.png')
fit_vertical = None
if '--fit-vertical' in _args:
    fit_vertical = float(_args[_args.index('--fit-vertical') + 1])

OUT = '/tmp/icon_out'
os.makedirs(OUT, exist_ok=True)

BG_TARGET = (0xF2, 0xF9, 0xFF)     # 我们想要的纯色背景
CANVAS = 432                        # 108dp @ 4x
SAFE_RATIO = 0.611                  # 66/108 —— adaptive icon 内容安全区


def lum(r, g, b):
    return (r * 299 + g * 587 + b * 114) // 1000


def sat(r, g, b):
    return max(r, g, b) - min(r, g, b)


def is_light(r, g, b):
    """浅色（可能是背景，也可能是书页填充）—— 需要 flood fill 才能区分"""
    return lum(r, g, b) > 200 and sat(r, g, b) < 50


def main():
    im = Image.open(SRC).convert('RGB')
    w, h = im.size
    px = im.load()
    print(f'src {w}x{h}')

    # ---------- ① flood fill from border：标记外部背景 ----------
    outside = bytearray(w * h)          # 1 = 外部背景
    q = deque()
    for x in range(w):
        for y in (0, h - 1):
            if is_light(*px[x, y]) and not outside[y * w + x]:
                outside[y * w + x] = 1
                q.append((x, y))
    for y in range(h):
        for x in (0, w - 1):
            if is_light(*px[x, y]) and not outside[y * w + x]:
                outside[y * w + x] = 1
                q.append((x, y))

    while q:
        x, y = q.popleft()
        for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            nx, ny = x + dx, y + dy
            if 0 <= nx < w and 0 <= ny < h:
                i = ny * w + nx
                if not outside[i] and is_light(*px[nx, ny]):
                    outside[i] = 1
                    q.append((nx, ny))

    n_out = sum(outside)
    print(f'flood fill: {n_out} px ({100.0*n_out/(w*h):.1f}%) 判为外部背景')

    # ---------- ② 主体包围盒（非外部像素） ----------
    minx, miny, maxx, maxy = w, h, -1, -1
    for y in range(h):
        row = y * w
        for x in range(w):
            if not outside[row + x]:
                if x < minx: minx = x
                if x > maxx: maxx = x
                if y < miny: miny = y
                if y > maxy: maxy = y
    bw, bh = maxx - minx + 1, maxy - miny + 1
    print(f'subject bbox x{minx}..{maxx} y{miny}..{maxy}  = {bw}x{bh} '
          f'({100.0*bw/w:.1f}% x {100.0*bh/h:.1f}%)')

    # ---------- ③ 生成 foreground：外部背景 → 全透明 ----------
    fg = Image.new('RGBA', (w, h), (0, 0, 0, 0))
    fgp = fg.load()
    for y in range(h):
        row = y * w
        for x in range(w):
            i = row + x
            if outside[i]:
                continue                    # 外部 → 透明
            r, g, b = px[x, y]
            # 书页内部仍然是很浅的颜色，需要稍微「压白」以免和背景糊在一起
            if is_light(r, g, b):
                fgp[x, y] = (BG_TARGET[0], BG_TARGET[1], BG_TARGET[2], 255)
            else:
                fgp[x, y] = (r, g, b, 255)

    # ---------- ④ 裁主体 + 缩放 + 居中 ----------
    # ⚡ v1.3.0：支持 --fit-vertical 可选放大
    #
    # 背景（D-51 / D-52）：v1.2.1 确立"尊重源图比例，脚本不归一化"。
    # 但用户换了一张主体只占 45.5% x 29.7% 的新图（宽高比 1.53，更扁），
    # 实测 48px 下主体只有 13px 高，封面上的"翻译"字样完全糊掉。
    #
    # 所以加一个**可选的**放大参数：默认仍严格尊重源图（不传就不放大），
    # 需要时用 `--fit-vertical 0.40` 指定"纵向至少占画布 40%"。
    #
    # 为什么不用固定常量：D-51.4 立的规矩是"审美参数不该写死在脚本里"。
    # 这里参数由调用方（我，在跟用户确认后）显式传入，脚本本身仍然无审美判断。
    crop = fg.crop((minx, miny, maxx + 1, maxy + 1))

    # 源比例下的尺寸（这是基线，任何放大都不会小于它）
    nw = int(round(bw * CANVAS / w))
    nh = int(round(bh * CANVAS / h))
    print(f'源比例：主体 {nw}x{nh} '
          f'（占画布 {100*nw/CANVAS:.1f}% x {100*nh/CANVAS:.1f}%）')

    if fit_vertical is not None and nh < CANVAS * fit_vertical:
        scale = (CANVAS * fit_vertical) / nh
        cand_w = int(round(nw * scale))
        cand_h = int(round(nh * scale))
        # 横向兜底：不允许超过 66%（方形主体四角会贴圆边）
        max_w = int(round(CANVAS * 0.66))
        if cand_w > max_w:
            s2 = max_w / cand_w
            cand_w, cand_h = max_w, int(round(cand_h * s2))
            print(f'  横向被 66% 上限压回 → {cand_w}x{cand_h}')
        print(f'放大到纵向 {100.0*fit_vertical:.0f}% → {cand_w}x{cand_h} '
              f'（占画布 {100*cand_w/CANVAS:.1f}% x {100*cand_h/CANVAS:.1f}%）')
        nw, nh = cand_w, cand_h
    else:
        print('（未放大，保持源图比例）')

    crop = crop.resize((nw, nh), Image.LANCZOS)

    # ---- 安全区校验：四角是否落在圆内 ----
    corner_dist = ((nw / 2.0) ** 2 + (nh / 2.0) ** 2) ** 0.5
    radius = CANVAS / 2.0
    ratio = corner_dist / radius
    print(f'四角到画布中心 {corner_dist:.0f}px = 圆半径的 {100*ratio:.1f}%')
    if ratio > 1.0:
        print('⚠️  警告：四角超出圆形遮罩，会被裁切！')
    elif ratio > 0.95:
        print('⚠️  注意：四角贴着圆边（>95%），建议再缩一点留余量。')
    else:
        print('✅ 安全区内，圆形/方圆形遮罩下不会被裁')
    canvas = Image.new('RGBA', (CANVAS, CANVAS), (0, 0, 0, 0))
    canvas.paste(crop, ((CANVAS - nw) // 2, (CANVAS - nh) // 2), crop)
    canvas.save(f'{OUT}/ic_launcher_foreground.png')
    print(f'foreground {CANVAS}x{CANVAS}, subject {nw}x{nh} '
          f'({100.0*max(nw,nh)/CANVAS:.1f}% 占比)')

    # ---------- ⑤ monochrome：所有不透明像素 → 纯白剪影 ----------
    mono = Image.new('RGBA', (CANVAS, CANVAS), (0, 0, 0, 0))
    mp = mono.load()
    cp = canvas.load()
    for y in range(CANVAS):
        for x in range(CANVAS):
            if cp[x, y][3] > 8:
                mp[x, y] = (255, 255, 255, 255)
    mono.save(f'{OUT}/ic_launcher_monochrome.png')
    print('monochrome ok')

    # ---------- ⑥ 小尺寸预览（模拟启动器渲染） ----------
    def preview(size, tag):
        p = Image.new('RGBA', (size, size), (0, 0, 0, 0))
        # 圆形遮罩，模拟系统图标
        base = canvas.resize((size, size), Image.LANCZOS)
        from PIL import ImageDraw
        mask = Image.new('L', (size, size), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, size - 1, size - 1), fill=255)
        bg = Image.new('RGBA', (size, size),
                       (BG_TARGET[0], BG_TARGET[1], BG_TARGET[2], 255))
        p.paste(bg, (0, 0))
        p.paste(base, (0, 0), mask)
        p.save(f'{OUT}/preview_{tag}.png')
        print(f'preview_{tag}.png')

    for s, t in ((48, '48'), (72, '72'), (108, '108'), (192, '192')):
        preview(s, t)


if __name__ == '__main__':
    main()