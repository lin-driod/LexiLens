#!/usr/bin/env python3
"""临时校验：检查 ic_launcher_foreground.png 四角是否为纯蓝、边缘是否齐整。"""
import os
import sys

from PIL import Image

P = sys.argv[1] if len(sys.argv) > 1 else '/tmp/icon_out/ic_launcher_foreground.png'


def sat(r, g, b):
    return max(r, g, b) - min(r, g, b)


def lum(r, g, b):
    return (r * 299 + g * 587 + b * 114) // 1000


im = Image.open(P).convert('RGBA')
w, h = im.size
px = im.load()
print(f'{P}  {w}x{h}')

print('\n=== 四角颜色 ===')
for nm, (x, y) in (('TL', (1, 1)), ('TR', (w - 2, 1)),
                   ('BL', (1, h - 2)), ('BR', (w - 2, h - 2))):
    r, g, b, a = px[x, y]
    print(f'  {nm}: #{r:02X}{g:02X}{b:02X} sat={sat(r, g, b):3d} a={a}')

print('\n=== 顶边 y=0，x=0..30 步长 3 ===')
print('  ' + ' '.join(f'{px[x, 0][0]:02X}{px[x, 0][1]:02X}{px[x, 0][2]:02X}'
                      for x in range(0, 31, 3)))

print('\n=== 四角三角区（15% 边长，对角线内）===')
C = int(w * 0.15)
for oy, ox, nm in ((0, 0, 'TL'), (0, w - C, 'TR'),
                   (h - C, 0, 'BL'), (h - C, w - C, 'BR')):
    bad = ok = 0
    for y in range(oy, oy + C):
        for x in range(ox, ox + C):
            if abs(x - ox) + abs(y - oy) > C * 0.6:
                continue
            r, g, b, a = px[x, y]
            if sat(r, g, b) < 45 or lum(r, g, b) > 225:
                bad += 1
            else:
                ok += 1
    print(f'  {nm}: 蓝 {ok}  非蓝 {bad}')

print('\n=== 边缘 12% 环带里的纯白像素 ===')
bad = 0
for y in range(h):
    for x in range(w):
        r, g, b, a = px[x, y]
        if min(x, y, w - 1 - x, h - 1 - y) < w * 0.12 and r > 235 and g > 235 and b > 235:
            bad += 1
print(f'  {bad} px  ' + ('OK' if bad == 0 else 'FAIL'))

print('\n=== 四条边是否齐整（非透明像素到达画布边界）===')
bad = 0
for y in range(0, h, 24):
    lx = 0
    while lx < w and px[lx, y][3] < 250:
        lx += 1
    rx = w - 1
    while rx >= 0 and px[rx, y][3] < 250:
        rx -= 1
    if lx != 0 or rx != w - 1:
        bad += 1
        print(f'  行 y={y}: x[{lx},{rx}] 未齐边')
for x in range(0, w, 24):
    ty = 0
    while ty < h and px[x, ty][3] < 250:
        ty += 1
    by = h - 1
    while by >= 0 and px[x, by][3] < 250:
        by -= 1
    if ty != 0 or by != h - 1:
        bad += 1
        print(f'  列 x={x}: y[{ty},{by}] 未齐边')
print(f'  未齐边处数 {bad}  ' + ('OK 完整铺满' if bad == 0 else 'FAIL'))

print('\n=== 六种遮罩下的纯白像素数（应完全一致）===')
from PIL import ImageDraw

for size in (48, 72, 108, 192):
    base = im.resize((size, size), Image.LANCZOS)
    counts = {}
    for shape in ('circle', 'squircle', 'square'):
        plate = Image.new('RGBA', (size, size), (0, 0, 0, 255))
        if shape == 'square':
            plate.alpha_composite(base, (0, 0))
        else:
            mask = Image.new('L', (size, size), 0)
            d = ImageDraw.Draw(mask)
            if shape == 'circle':
                d.ellipse((0, 0, size - 1, size - 1), fill=255)
            else:
                d.rounded_rectangle((0, 0, size - 1, size - 1),
                                    radius=int(size * 0.33), fill=255)
            plate.paste(base, (0, 0), mask)
        pp = plate.load()
        n = 0
        for y in range(size):
            for x in range(size):
                r, g, b, a = pp[x, y]
                if r > 235 and g > 235 and b > 235:
                    n += 1
        counts[shape] = n
    same = len(set(counts.values())) == 1
    print(f'  {size:3d}px: ' + '  '.join(f'{k}={v}' for k, v in counts.items())
          + ('  ✅ 一致' if same else '  ⚠️ 不一致'))
