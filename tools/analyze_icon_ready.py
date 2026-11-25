#!/usr/bin/env python3
"""
成品图图标的结构量化分析（诊断工具，不产出资源）

## 为什么需要它

v1.3.1 / v1.3.2 两次判断都建立在"猜构图"上，结果反复推翻：
  - 第一次以为「圆角半径 398px」
  - 第二次以为「白圆 1333x1333，占 86.8%」
  - 第三次发现白环其实只占 43%

每次都是因为**用了错误的假设**（比如"圆心 = 图心"）导致采样点落在
意料之外的位置。所以这个脚本改成**完全依赖连通域分析**，不含任何
"图心/正圆/对称"的假设。

## 分层模型

成品 App 图标通常是这几层自外向内：

    L0 外部白   —— 圆角方块外侧的空白（flood fill from 图像边缘，颜色=白）
    L1 外部蓝   —— 圆角方块本体（flood fill from 边缘内侧，颜色=蓝）
    L2 白环     —— 环状装饰（包住 L3）
    L3 环内蓝   —— 环内部的底
    L4 内容     —— 书 / 箭头等主体

L0+L1 之外的所有像素统称 "interior"（L2+L3+L4）。
interior 的 bbox 就是**白环外沿**，也就是作者真正设计的"图标视觉主体"。
这个 bbox 才是应该被缩放到安全区里的东西 —— 而不是整张画布。

## 用法
    python3 tools/analyze_icon_ready.py <图片路径>
"""
import sys
from collections import deque

from PIL import Image

SRC = sys.argv[1] if len(sys.argv) > 1 else (
    '/storage/emulated/0/Download/Operit/cleanOnExit/attachment_5077562008050740747.png')

im = Image.open(SRC).convert('RGB')
w, h = im.size
px = im.load()
print(f'src {w}x{h} = {w * h} px')


def lum(r, g, b):
    return (r * 299 + g * 587 + b * 114) // 1000


def sat(r, g, b):
    return max(r, g, b) - min(r, g, b)


def is_white(r, g, b):
    return lum(r, g, b) > 232 and sat(r, g, b) < 20


def is_blue(r, g, b):
    return b > 195 and b > r + 22


def flood(seeds, pred):
    """从 seeds 出发 flood fill（4 邻接），返回像素集合"""
    seen = bytearray(w * h)
    q = deque()
    for x, y in seeds:
        if 0 <= x < w and 0 <= y < h and not seen[y * w + x] and pred(*px[x, y]):
            seen[y * w + x] = 1
            q.append((x, y))
    while q:
        x, y = q.popleft()
        for nx, ny in ((x + 1, y), (x - 1, y), (x, y + 1), (x, y - 1)):
            if 0 <= nx < w and 0 <= ny < h:
                i = ny * w + nx
                if not seen[i] and pred(*px[nx, ny]):
                    seen[i] = 1
                    q.append((nx, ny))
    return seen


CORNERS = [(0, 0), (w - 1, 0), (0, h - 1), (w - 1, h - 1)]
MID_EDGES = [(w // 2, 0), (w // 2, h - 1), (0, h // 2), (w - 1, h // 2)]

# ---------- L0 外部白：从四角 + 四边中点出发 ----------
l0 = flood(CORNERS + MID_EDGES, is_white)
n0 = sum(l0)
print(f'L0 外部白  {n0:>8} px = {100 * n0 / (w * h):5.2f}%')

# ---------- L1 外部蓝：从四条边的内侧（跳过 L0）出发 ----------
edge_seeds = []
for cx_ in range(0, w, 4):
    for y in range(0, h // 3):
        if not l0[y * w + cx_]:
            edge_seeds.append((cx_, y))
            break
for cx_ in range(0, w, 4):
    for y in range(h - 1, h * 2 // 3, -1):
        if not l0[y * w + cx_]:
            edge_seeds.append((cx_, y))
            break
l1 = flood(edge_seeds, lambda r, g, b: is_blue(r, g, b) and True)
# flood 内部不要越过 L0
for y in range(h):
    for x in range(w):
        if l0[y * w + x]:
            l1[y * w + x] = 0
n1 = sum(l1)
print(f'L1 外部蓝  {n1:>8} px = {100 * n1 / (w * h):5.2f}%')

# ---------- interior = 非 L0 非 L1 ----------
INT = bytearray(w * h)
for i in range(w * h):
    INT[i] = 0 if (l0[i] or l1[i]) else 1
nint = sum(INT)
xs = [i % w for i in range(w * h) if INT[i]]
ys = [i // w for i in range(w * h) if INT[i]]
if not xs:
    print('!! interior 为空，说明颜色阈值不匹配这张图')
    sys.exit(1)
bx0, bx1, by0, by1 = min(xs), max(xs), min(ys), max(ys)
print(f'interior   {nint:>8} px = {100 * nint / (w * h):5.2f}%')
print(f'  bbox x[{bx0},{bx1}] y[{by0},{by1}] => {bx1 - bx0 + 1} x {by1 - by0 + 1} px')
print(f'  占画布  {100 * (bx1 - bx0 + 1) / w:.1f}% x {100 * (by1 - by0 + 1) / h:.1f}%')
print(f'  bbox 中心 ({(bx0 + bx1) // 2},{(by0 + by1) // 2})  图心 ({w // 2},{h // 2})  '
      f'偏移 ({(bx0 + bx1) // 2 - w // 2},{(by0 + by1) // 2 - h // 2})')

# ---------- 白环：interior 里贴着 interior 边界的白 ----------
ring = bytearray(w * h)
for i in range(w * h):
    if INT[i]:
        x, y = i % w, i // w
        if x in (bx0, bx1) or y in (by0, by1):
            r, g, b = px[x, y]
            if is_white(r, g, b):
                ring[i] = 1
# 从这些种子向内扩散，但只留在 interior 范围
ring = flood([(i % w, i // w) for i in range(w * h) if ring[i]],
             lambda r, g, b: is_white(r, g, b))
nr = sum(1 for i in range(w * h) if ring[i] and INT[i])
print(f'L2 白环    {nr:>8} px = {100 * nr / (w * h):5.2f}%')

# ---------- 用白环内沿求「环内区」bbox ----------
# 沿 bbox 中心向右/下/左/上扫描：穿过白环后第一个非白像素 = 环内起点
cxb, cyb = (bx0 + bx1) // 2, (by0 + by1) // 2
print(f'\n=== 从 bbox 中心 ({cxb},{cyb}) 四向扫描 ===')
gaps = {}
for name, dx, dy in (('右', 1, 0), ('下', 0, 1), ('左', -1, 0), ('上', 0, -1)):
    t = 0
    limit = max(w, h)
    while t < limit:
        x, y = cxb + dx * t, cyb + dy * t
        if not (0 <= x < w and 0 <= y < h):
            break
        if not ring[y * w + x] and is_white(*px[x, y]):
            break
        t += 1
    gaps[name] = t
    print(f'  {name}: 白环外沿在 {t}px => 白环厚度约 {t}px')

# ---------- 内容（环内非白、非蓝底）bbox ----------
inner = []
for i in range(w * h):
    if INT[i] and not ring[i]:
        inner.append(i)
ninner = len(inner)
print(f'\nL3+L4 环内  {ninner:>8} px = {100 * ninner / (w * h):5.2f}%')

print(f'\n=== 结论 ===')
print(f'应该被缩放的是 interior（白环外沿）{bx1 - bx0 + 1}x{by1 - by0 + 1}，'
      f'而不是整张 {w}x{h} 画布')
print(f'interior 占画布 {100 * (bx1 - bx0 + 1) / w:.1f}%，'
      f'缩到安全区 62% 后实际内容只占 {62 * (bx1 - bx0 + 1) / w:.1f}%')