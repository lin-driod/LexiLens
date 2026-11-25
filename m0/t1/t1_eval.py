"""
M0-T1 增强测试：中英混排真实场景 + 端到端串联（OCR -> 翻译）
用 PIL + Noto CJK 渲染，覆盖：
  1. 纯中文菜单
  2. 中英混排
  3. 小字号密集文本
  4. 轻微倾斜（模拟手持拍摄）
"""
import numpy as np
import cv2
import json
import time
import subprocess
import os
from PIL import Image, ImageDraw, ImageFont

FONT_PATHS = [
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/opentype/noto/NotoSerifCJK-Regular.ttc",
]
FONT = next((p for p in FONT_PATHS if os.path.exists(p)), None)
print(f"[font] {FONT}")


def render(lines, W=1400, line_gap=52, top=60, left=60,
           font_size=34, tilt=0.0, bg=245):
    """用 PIL 渲染文本块，返回 BGR ndarray"""
    H = top * 2 + line_gap * len(lines)
    img = Image.new("RGB", (W, H), (bg, bg, bg))
    d = ImageDraw.Draw(img)
    f = ImageFont.truetype(FONT, font_size)
    y = top
    for ln in lines:
        d.text((left, y), ln, font=f, fill=(20, 20, 20))
        y += line_gap
    arr = np.array(img)[:, :, ::-1].copy()  # RGB->BGR
    if tilt != 0.0:
        h, w = arr.shape[:2]
        M = cv2.getRotationMatrix2D((w / 2, h / 2), tilt, 1.0)
        arr = cv2.warpAffine(arr, M, (w, h), flags=cv2.INTER_CUBIC,
                             borderValue=(bg, bg, bg))
    return arr


CASES = {
    "A_纯中文菜单": dict(lines=[
        "绿园餐厅",
        "营业时间：早上九点至晚上十点",
        "招牌菜推荐",
        "红烧牛肉面 ........ 38元",
        "宫保鸡丁 .......... 42元",
        "麻婆豆腐 .......... 28元",
        "温馨提示：如需发票请提前告知",
    ], font_size=36, line_gap=58),

    "B_中英混排招牌": dict(lines=[
        "WELCOME  欢迎光临",
        "Free Wi-Fi  免费无线网络",
        "营业时间 OPEN  09:00 - 22:00",
        "禁止吸烟 NO SMOKING",
        "紧急出口 EMERGENCY EXIT",
    ], font_size=38, line_gap=62),

    "C_小字密集说明": dict(lines=[
        "产品名称：智能温控电热水壶  型号：KT-2026A",
        "额定电压：220V  额定功率：1800W  容量：1.7L",
        "Material: 304 stainless steel  Net weight: 1.2 kg",
        "使用前请仔细阅读说明书。请勿将壶体浸入水中。",
        "警告：儿童请在成人监护下使用。",
    ], font_size=24, line_gap=40),

    "D_倾斜拍摄菜单": dict(lines=[
        "Menu 菜单",
        "Black Pepper Beef  黑椒牛柳  ￥48",
        "Sweet and Sour Pork  糖醋里脊  ￥42",
        "Steamed Fish  清蒸鱼  ￥68",
    ], font_size=34, line_gap=56, tilt=-4.0),

    "E_长句说明牌": dict(lines=[
        "Please do not feed the animals in the park.",
        "请勿在公园内投喂动物。",
        "The museum is closed on Mondays and public holidays.",
        "博物馆周一及法定节假日闭馆。",
    ], font_size=30, line_gap=54),
}


def ocr_one(name, kwargs):
    from ocr_probe import run_ocr
    img = render(**kwargs)
    path = f"/root/m0-probe/ocr/case_{name}.png"
    cv2.imwrite(path, img)
    print(f"\n{'='*70}\n### {name}  ({img.shape[1]}x{img.shape[0]})  期望 {len(kwargs['lines'])} 行")
    r = run_ocr(img)
    print(f"识别 {r['n_texts']}/{len(kwargs['lines'])} 行")
    for i, it in enumerate(r["results"]):
        print(f"  {i+1}. [{it['score']:.3f}] {it['text']}")
    return {"name": name, "expected": kwargs["lines"], "got": r["results"],
            "timing": r["timing"], "n_expected": len(kwargs["lines"]),
            "n_got": len(r["results"])}


if __name__ == "__main__":
    import sys
    sys.path.insert(0, "/root/m0-probe/ocr")
    summary = []
    for name, kw in CASES.items():
        try:
            summary.append(ocr_one(name, kw))
        except Exception as e:
            print(f"[FAIL] {name}: {e}")
            import traceback
            traceback.print_exc()

    print("\n" + "=" * 70)
    print("### 汇总")
    print("=" * 70)
    tot_exp = tot_got = 0
    tot_ms = 0.0
    for s in summary:
        tot_exp += s["n_expected"]
        tot_got += s["n_got"]
        tot_ms += s["timing"]["total"]
        print(f"{s['name']:<20} 行 {s['n_got']}/{s['n_expected']}  "
              f"耗时 {s['timing']['total']*1000:.0f}ms "
              f"(det {s['timing']['det_inf']*1000:.0f} + rec {s['timing']['rec']*1000:.0f})")
    print(f"\n总计 行召回 {tot_got}/{tot_exp} = {100*tot_got/max(1,tot_exp):.1f}%")
    print(f"平均耗时 {tot_ms/max(1,len(summary))*1000:.0f} ms/图")

    with open("/root/m0-probe/ocr/t1_summary.json", "w") as f:
        json.dump(summary, f, ensure_ascii=False, indent=2)
    print("[saved] t1_summary.json")