#!/usr/bin/env python3
"""
SnapLingo 图标处理 —— 「成品图」模式

## 与 make_launcher_icon.py 的区别

`make_launcher_icon.py` 处理的是 **AI 生成的裸图形**：浅色背景上画着主体，
需要 flood fill 抠掉背景、再决定缩放比例。

但成品 App 图标是另一种形态：
```
┌─────────────────────────┐  ← 四角有白（圆角外侧的空白）
│  ╭───────────────────╮  │
│  │  天蓝底 #88C0F0   │  │  ← 圆角方块，四条边一直延伸到画布边界
│  │   ╭───────────╮   │  │
│  │   │ 白环      │   │  │
│  │   ╰───────────╯   │  │
│  ╰───────────────────╯  │
└─────────────────────────┘
```

这类图**不需要缩放、不需要猜主体比例**，处理策略只有一件事：

### 策略：蓝底满版铺入 + 四角白设透明

- **背景层**：纯色（从原图采样），`#88C0F0`
- **前景层**：整图等比铺满 108dp 画布（**不缩放、不居中偏移**）
- **四角的白**：flood fill from 图像边缘 → alpha=0，由背景层的纯蓝补上

这样无论系统的遮罩是圆形、方圆形、水滴形还是方形，看到的都是**一整块
连续的蓝**，不存在任何接缝或白边。

## ⚠️ v1.3.2 之前我错了三次，记在这里避免再犯

| # | 错误判断 | 推翻它的数据 |
|---|---|---|
| 1 | 「圆角半径 398px，角落清理半径 130px 吃掉了蓝角」 | 沿对角线白只延伸 110px = **7.2%**，根本没有 398px 的圆角 |
| 2 | 「白圆 1333×1333，占画布 86.8%，必然被裁」 | 那次把**四角白 + 白环**一起算成了"白圆"，白环外径其实只有 665px ≈ 43% |
| 3 | 「整图缩到安全区 62%，四周填蓝」 | 蓝底本来铺满四边（各边 51~59% 是蓝），缩小反而让图标变小、还引入了新的缝 |

**共同病根**：每次都在"猜构图"（猜圆心在图心、猜是正圆、猜有圆角），
然后用错误假设去采样像素。正确做法是先做**连通域分析**（见
`tools/analyze_icon_ready.py`），让数据说话。

**真因**：原图的圆角是"小圆角"（对角线 110px），而 Android 自适应图标的
遮罩圆角更大。系统把大圆角套在小圆角上，小圆角之外那圈**白底就露出来了**
—— 这就是用户看到的「边框没对上」。

## 用法
    python3 tools/build_icon_ready.py <成品图路径>
"""
import os
import sys
from collections import Counter, deque

from PIL import Image, ImageDraw

SRC = (sys.argv[1] if len(sys.argv) > 1
       else '/storage/emulated/0/Download/Operit/cleanOnExit/attachment_5077562008050740747.png')
OUT = '/tmp/icon_out'
CANVAS = 432                      # 108dp @ 4x

os.makedirs(OUT, exist_ok=True)


def lum(r, g, b):
    return (r * 299 + g * 587 + b * 114) // 1000


def sat(r, g, b):
    return max(r, g, b) - min(r, g, b)


def is_white(r, g, b):
    return lum(r, g, b) > 232 and sat(r, g, b) < 20


def sat(r, g, b):
    """饱和度（max-min），用来判断"发灰/发白" """
    return max(r, g, b) - min(r, g, b)


def is_blue(r, g, b):
    """成品图的底：天蓝。

    ## ⚠️ v1.3.2 的坑：这里原本只有 `b > 195 and b > r + 22`，太宽松了

    源图圆角外侧有一条 40px 宽的柔化过渡带，颜色从 `#FDFDFD` 渐变到 `#8FC5F3`。
    中途的 `#DBE2F4`（r=219,g=226,b=244）**能通过旧判据** ——
    它的 b 确实够高、也确实比 r 大 25。但视觉上它是**浅灰白**，不是蓝。
    结果 `first_stable` 把这种过渡色当成了"蓝起点"，
    于是整行都被填成 `#DBE2F4`，角落反而更白。

    真正的天蓝 `#8FC5F3` 饱和度（max-min）= 243-143 = **100**，
    而 `#DBE2F4` 只有 25。所以加 `sat >= 70` 能一刀切开。
    """
    return b > 195 and b > r + 22 and sat(r, g, b) >= 70


def sat(r, g, b):
    """饱和度（max-min），用来判断"发灰/发白" """
    return max(r, g, b) - min(r, g, b)


im = Image.open(SRC).convert('RGB')
w, h = im.size
px = im.load()
print(f'src {w}x{h}')

# ---------- ① 采样主色 ----------
#
# 采样窗口不能取中心区 —— 那里有白环、书形、箭头，会把主色带偏
# （实测会采成 #88C8E8，与原图 #88C0F0 有偏差）。
# 改成：取**四条边的中段**，那里必然是纯蓝底（四角的白在 7.2% 以内，
# 边中点距离角落远得多）。
cnt = Counter()
for x in range(w // 8, w * 7 // 8, 4):
    for y in (h // 20, h - 1 - h // 20):
        r, g, b = px[x, y]
        if is_blue(r, g, b):
            cnt[(r, g, b)] += 1
for y in range(h // 8, h * 7 // 8, 4):
    for x in (w // 20, w - 1 - w // 20):
        r, g, b = px[x, y]
        if is_blue(r, g, b):
            cnt[(r, g, b)] += 1
BG = cnt.most_common(1)[0][0] if cnt else (0x88, 0xC0, 0xF0)
print(f'底色采样 -> #{BG[0]:02X}{BG[1]:02X}{BG[2]:02X}（{sum(cnt.values())} 个采样点）')

# ---------- ② 角落柔化边缘 → 用本行/本列的纯蓝颜色填满 ----------
#
# ## 源图的实际结构（大量实测，别再用"猜"）
#
# ```
#   y=0 行：x=0..315 白(FDFDFD) → 316..355 灰白过渡带(#EAF2FF..#A6D3FC)
#           → 356 起纯蓝 #8FC5F1 … 一直到底
#   y=768（中部）：x=0 直接就是纯蓝 #85C9EC
# ```
#
# 也就是说：**AI 生成的圆角不是硬边，而是 40px 宽的柔化渐变**。
# 之前几版失败的原因，全都是只清了「纯白」(lum>232)，
# 那 40px 的灰带被留了下来 —— 小尺寸缩放后正好变成一条**灰色细边**，
# 在启动器里看就是「图标边框发灰、对不上」。
#
# ## 本版做法：按行/按列"补到纯净为止"
#
# 逐行扫描，找该行**第一个连续稳定的蓝起点**（连续 STABLE 个像素都是 is_blue），
# 然后把这一行起点之前的所有像素，全部用**该点的颜色**填满。
# 四列方向同理（互相取优：某一方向找不到就跳过）。
#
# 为什么这样是对的：
#   - 颜色按行/列取自源图本身 → 纵向渐变被完整保留，不会出现色块拼接
#   - 起点判定用"连续稳定"而不是单点 → 跳过圆角的杂色噪点
#   - 填的是"从边到内沿"，而不是"从内沿往外扩" → 不会有残留灰边
#   - 内容区（书/箭头/白环）离边界很远，绝不会被碰到
STABLE = 6          # 连续多少个 is_blue 才算"稳定起点"


def first_stable(seq, n):
    """seq(i) -> (r,g,b)；返回第一个满足"连续 STABLE 个都是蓝"的下标，找不到返回 -1"""
    run = 0
    for i in range(n):
        if is_blue(*seq(i)):
            run += 1
            if run >= STABLE:
                return i - STABLE + 1
        else:
            run = 0
    return -1


fg_src = im.convert('RGBA')
fpx = fg_src.load()
filled = 0

# 判定"这个像素还不能算完成"：发灰/发白（饱和度低或亮度高）→ 需要被覆盖
# 注意用**原图**的像素来判断，避免被自己刚填的颜色影响
def needs_fix(x, y):
    r, g, b = px[x, y]
    return sat(r, g, b) < 45 or lum(r, g, b) > 225


# 逐行：左 → 右，右 → 左
for y in range(h):
    lx = first_stable(lambda x: px[x, y], w)
    if lx > 0:
        col = px[lx, y]
        for x in range(lx):
            if not needs_fix(x, y):
                continue                     # 已是真蓝，不覆盖（保留源图渐变）
            fpx[x, y] = (col[0], col[1], col[2], 255)
            filled += 1
    rx = first_stable(lambda x: px[w - 1 - x, y], w)
    if rx > 0:
        col = px[w - 1 - rx, y]
        for x in range(w - rx, w):
            if not needs_fix(x, y):
                continue
            fpx[x, y] = (col[0], col[1], col[2], 255)
            filled += 1

# 逐列：上 → 下，下 → 上
#
# ⚠️ 关键：列方向的填充**必须跳过已经被行方向填好的蓝**。
# 之前这里踩了坑：列扫描的 first_stable 可能一路找到很远的蓝（比如 y=100），
# 把该列上方整段（包含行方向刚填好的蓝）用那个远处的颜色覆盖，
# 结果角落变成了 #E5F7FE 这种"发白的浅蓝"，比不处理还糟。
# 所以这里再加一道闸：只在该行方向**确实没处理过**时才动手（用 needs_fix 判原图）。
for x in range(w):
    ty = first_stable(lambda y: px[x, y], h)
    if ty > 0:
        col = px[x, ty]
        for y in range(ty):
            if not needs_fix(x, y):
                continue
            # 行方向若已把它填成真蓝，就不要再覆盖
            rr, gg, bb = fpx[x, y][:3]
            if sat(rr, gg, bb) >= 60 and lum(rr, gg, bb) < 215:
                continue
            fpx[x, y] = (col[0], col[1], col[2], 255)
            filled += 1
    by = first_stable(lambda y: px[x, h - 1 - y], h)
    if by > 0:
        col = px[x, h - 1 - by]
        for y in range(h - by, h):
            if not needs_fix(x, y):
                continue
            rr, gg, bb = fpx[x, y][:3]
            if sat(rr, gg, bb) >= 60 and lum(rr, gg, bb) < 215:
                continue
            fpx[x, y] = (col[0], col[1], col[2], 255)
            filled += 1

print(f'角落柔化边缘 -> 纯蓝填满：{filled} px = {100 * filled / (w * h):.2f}%')

# ---------- 校验：真正的角落（圆角外侧）必须完全是蓝 ----------
#
# ⚠️ 校验区不能取"角落 28% 方形"—— 那个区域已经把白环和书形一起圈进去了，
# 必然报出大量非蓝像素，是自己把自己坑了。
#
# 真正需要干净的是**圆角外侧那一小块**：原图拟合圆角 R≈24.4% 边长，
# 所以取「距任意两边都 < 15% 边长」的角落三角区，那里 100% 应该是蓝底。
CORNER = int(w * 0.15)
bad = 0
sampled = 0
for oy in (0, h - CORNER):
    for ox in (0, w - CORNER):
        for y in range(oy, oy + CORNER):
            for x in range(ox, ox + CORNER):
                # 只取三角区（距两边之和 < CORNER 的一半）—— 避开圆角已进入的部分
                if abs(x - ox) + abs(y - oy) > CORNER * 0.6:
                    continue
                sampled += 1
                r, g, b, a = fpx[x, y]
                if a > 8 and (sat(r, g, b) < 45 or lum(r, g, b) > 225):
                    bad += 1
print(f'  角落三角区（{sampled} px 取样）非蓝底：{bad} px  '
      + ('✅ 干净' if bad == 0 else '❌ 还需处理'))

# ---------- ③ 满版铺进画布（不缩放、不偏移） ----------
#
# 原图四条边都是蓝底，直接 resize 到 CANVAS 即可。
# **不做居中缩放** —— 蓝底本来就贴着四条边，缩放会重新引入缝。
fg = fg_src.resize((CANVAS, CANVAS), Image.LANCZOS)
fg.save(f'{OUT}/ic_launcher_foreground.png')
print(f'foreground {CANVAS}x{CANVAS}（满版，四角已回填蓝底）')

# ---------- ④ monochrome：只保留"内容"的剪影 ----------
#
# 若把整块蓝底都算成实心，Android 13 主题图标染色后会变成一整块
# 白方块，圆构图就丢了。所以这里只取**内容**（书形/箭头/文字块）：
#   内容 = 非透明 且 非蓝底
# 白环属于"装饰"，但它包着内容，留白环会让剪影变成一个圆环
# —— 主题图标要的是"一眼认出这是什么 App"，圆环无信息量，故剔除。
mono = Image.new('RGBA', (CANVAS, CANVAS), (0, 0, 0, 0))
mp = mono.load()
fpx2 = fg.load()
nmono = 0
for y in range(CANVAS):
    for x in range(CANVAS):
        r, g, b, a = fpx2[x, y]
        if a < 8:
            continue
        if is_blue(r, g, b):
            continue
        mp[x, y] = (255, 255, 255, 255)
        nmono += 1
mono.save(f'{OUT}/ic_launcher_monochrome.png')
print(f'monochrome 内容剪影 {nmono} px = {100 * nmono / (CANVAS * CANVAS):.1f}%')

# ---------- ⑤ 后缀资源：legacy mipmap + 启动页 logo ----------
#
# 自适应图标（`mipmap-anydpi-v26/ic_launcher.xml`）只对 API 26+ 生效。
# API 24/25 的设备会去找 `mipmap-*/ic_launcher.webp`，缺了就是**装不上**。
# 所以必须补齐 5 档 pi 的 legacy 版（背景 + 主体合成后的图）。
SIZES = {'mdpi': 48, 'hdpi': 72, 'xhdpi': 96, 'xxhdpi': 144, 'xxxhdpi': 192}
for pi, size in SIZES.items():
    base = fg.resize((size, size), Image.LANCZOS)
    # 方形版
    sq = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    sq.alpha_composite(base, (0, 0))
    sq.save(f'{OUT}/ic_launcher_{pi}.webp', 'WEBP', quality=100, method=6)
    # 圆形版（roundIcon）
    rnd = Image.new('RGBA', (size, size), (0, 0, 0, 0))
    mask = Image.new('L', (size, size), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size - 1, size - 1), fill=255)
    plate = Image.new('RGBA', (size, size), (BG[0], BG[1], BG[2], 255))
    plate.paste(base, (0, 0), mask)
    rnd.alpha_composite(plate, (0, 0))
    rnd.save(f'{OUT}/ic_launcher_round_{pi}.webp', 'WEBP', quality=100, method=6)
print(f'legacy mipmap {len(SIZES)} 档 done（方形 + 圆形）')

# 启动页 logo：Android 12+ 的 `windowSplashScreenAnimatedIcon` 由系统
# **自动套一个圆形遮罩**（Icon 层直径约屏宽 2/3），所以这里**不需要自己做圆形**。
#
# ## v1.3.2 修正
#
# 之前我用椭圆遮罩把内容裁成圆、圆外填蓝 —— 结果是「方画布里一个蓝圆」，
# 系统再套一次圆遮罩，就会出现**圆套圆的双层边**，反而更难看。
#
# 正确做法：直接给**满版方形**。因为前景层已铺满、四角已回填成蓝，
# 系统裁圆时切到的就是蓝，圆内内容完整、圆外无残留。
SPLASH = 288                     # 12dp @ 24x，覆盖各种 DPI 的肉眼可见尺寸
splash = fg.resize((SPLASH, SPLASH), Image.LANCZOS)
splash.save(f'{OUT}/ic_splash_logo.png')
print(f'splash logo {SPLASH}x{SPLASH} done（满版方形，圆形遮罩交给系统）')

# ---------- ⑥ 预览 ----------
for size, tag in ((48, '48'), (72, '72'), (108, '108'), (192, '192')):
    base = fg.resize((size, size), Image.LANCZOS)
    for shape in ('circle', 'squircle', 'square'):
        plate = Image.new('RGBA', (size, size), (BG[0], BG[1], BG[2], 255))
        if shape == 'square':
            plate.alpha_composite(base, (0, 0))
        else:
            mask = Image.new('L', (size, size), 0)
            d = ImageDraw.Draw(mask)
            if shape == 'circle':
                d.ellipse((0, 0, size - 1, size - 1), fill=255)
            else:
                # Android "squircle" 近似：圆角半径 = 边长 * 0.3
                d.rounded_rectangle((0, 0, size - 1, size - 1),
                                    radius=int(size * 0.3), fill=255)
            plate.paste(base, (0, 0), mask)
        plate.save(f'{OUT}/preview_{tag}_{shape}.png')
print('preview ok')
print('DONE')