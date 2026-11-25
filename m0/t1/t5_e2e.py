"""
M0-T5: 端到端串联验证 —— 拍照 -> OCR -> 布局还原 -> 翻译
关键验证点：
  1. LayoutRestorer 是否能把 OCR 的视觉行拼回可读段落
  2. 分块 + 翻译的质量与耗时
  3. 整条链路的延迟与内存
"""
import numpy as np
import cv2
import json
import time
import subprocess
import os
import sys

sys.path.insert(0, "/root/m0-probe/ocr")
from ocr_probe import run_ocr
from t1_eval import render, CASES

# ---------------- LayoutRestorer（纯逻辑，将搬到 Kotlin） ----------------
CJK_END = "。！？；：、）》」』】…—“”’"
LAT_END = ".!?;:"


def is_cjk(s):
    return any('\u4e00' <= c <= '\u9fff' for c in s)


def layout_restore(items):
    """
    OCR 视觉行 -> 可读段落。
    核心：只合并【同一句话被折行】的情况，不合并独立条目。
    规则：
      1. 判断 prev 是否"未完"：中文行末无句末标点；英文行末无 .!?: 且首字母小写或末词是虚词
      2. 只在 prev 未完 且 间距正常 时才合并
      3. 中文无空格拼接，英文空格拼接，'-'去连字符
      4. 间距 > 0.9 x 行高 => 段落分隔（插入 \n）
    """
    if not items:
        return [], []

    heights = []
    for it in items:
        ys = [p[1] for p in it["box"]]
        heights.append(max(ys) - min(ys))
    med_h = float(np.median(heights)) if heights else 20.0

    def ends_sentence(t):
        t = t.rstrip()
        if not t:
            return True
        c = t[-1]
        if c in "。！？；!?;":
            return True
        if c in "，、,：:":
            return False      # 逗号/顿号：句子未完
        # 中文行末（汉字）通常表示被折行 -> 未完
        if '\u4e00' <= c <= '\u9fff':
            return False
        # 英文行末是字母：看是否像是折行（无标点 -> 未完）
        if c.isalpha():
            return False
        return True

    out = []       # 输出段落字符串
    buf = items[0]["text"].rstrip()
    prev_it = items[0]

    for it in items[1:]:
        t = it["text"].rstrip()
        prev_bot = max(p[1] for p in prev_it["box"])
        cur_top = min(p[1] for p in it["box"])
        gap = cur_top - prev_bot
        # 间距明显偏大 -> 一定是新段落
        big_gap = gap > med_h * 0.75

        if big_gap or ends_sentence(buf):
            out.append(buf)
            buf = t
        else:
            # 合并（同一句被折行）
            if buf.endswith("-"):
                buf = buf[:-1] + t
            elif is_cjk(buf[-1:]) and is_cjk(t[:1]):
                buf = buf + t
            elif is_cjk(buf[-1:]) and not is_cjk(t[:1]):
                buf = buf + " " + t
            elif t[:1] and is_cjk(t[:1]):
                buf = buf + t
            else:
                buf = buf + " " + t
        prev_it = it

    out.append(buf)
    return [s.strip() for s in out if s.strip()], [it["text"] for it in items]


def detect_lang(text):
    """按 CJK / 拉丁字符占比判定主语言（用于决定翻译方向）"""
    n_cjk = sum(1 for c in text if '\u4e00' <= c <= '\u9fff')
    n_alpha = sum(1 for c in text if c.isascii() and c.isalpha())
    total = n_cjk + n_alpha
    if total == 0:
        return "zh"
    # 中文占比 >= 40% 判为中文为主
    return "zh" if n_cjk / total >= 0.4 else "en"


def make_prompt(text, src, dst):
    """官方 Hy-MT2 默认模板"""
    tgt = {"zh": "中文", "en": "English"}[dst]
    if src == "zh":
        return (f"将以下文本翻译为 {tgt}，注意只需要输出翻译后的结果，不要额外解释：\n\n{text}")
    return ("Translate the following text into " + tgt +
            ". Note that you should only output the translated result "
            "without any additional explanation:\n\n" + text)


LLAMA_BIN = "/root/m0-probe/llama.cpp/build-android-sim/bin/llama-completion"
MODEL = "/root/m0-probe/Hy-MT2-1.8B-1.25Bit.gguf"
ENV = dict(os.environ, LD_LIBRARY_PATH="/root/m0-probe/llama.cpp/build-android-sim/bin")


def translate(text, src, dst, n_predict=256):
    prompt = make_prompt(text, src, dst)
    cmd = [LLAMA_BIN, "-m", MODEL, "--jinja", "-ngl", "0", "-t", "4",
           "-c", "1024", "-b", "256", "-ub", "128", "-n", str(n_predict),
           "-st", "--no-warmup", "--simple-io", "-p", prompt]
    t0 = time.perf_counter()
    p = subprocess.run(cmd, capture_output=True, text=True, env=ENV, timeout=300)
    dt = time.perf_counter() - t0
    out = p.stdout
    # 去掉 llama.cpp 的日志行
    lines = [l for l in out.splitlines() if not l.startswith(("0.", "warning:", "load:", "llama_"))]
    body = "\n".join(lines).strip()
    # 去掉回显的 prompt
    if body.startswith(prompt):
        body = body[len(prompt):]
    body = body.replace("[end of text]", "").strip()
    return body, dt


if __name__ == "__main__":
    cases = ["A_纯中文菜单", "B_中英混排招牌", "D_倾斜拍摄菜单"]
    report = []
    for name in cases:
        kw = CASES[name]
        img = render(**kw)
        h, w = img.shape[:2]
        print(f"\n{'#'*72}\n# {name}  {w}x{h}\n{'#'*72}")

        t_all = time.perf_counter()
        r = run_ocr(img)
        t_ocr = time.perf_counter() - t_all

        print(f"\n-- OCR 原始 {r['n_texts']} 行 --")
        for it in r["results"]:
            print(f"   |{it['text']}")

        paras, raw_lines = layout_restore(r["results"])
        print(f"\n-- LayoutRestorer -> {len(paras)} 段 --")
        for i, p in enumerate(paras):
            print(f"   [{i+1}] {p}")

        joined = "\n".join(paras)
        src = detect_lang(joined)
        dst = "en" if src == "zh" else "zh"
        print(f"\n-- 翻译 {src} -> {dst} --")
        trans, t_mt = translate(joined, src, dst)
        print(f"   {trans}")

        total = time.perf_counter() - t_all
        print(f"\n-- 耗时: OCR {t_ocr*1000:.0f}ms  MT {t_mt*1000:.0f}ms  合计 {total*1000:.0f}ms")
        report.append({"case": name, "raw_lines": raw_lines, "paras": paras,
                       "src": src, "dst": dst, "translation": trans,
                       "ocr_ms": t_ocr * 1000, "mt_ms": t_mt * 1000,
                       "total_ms": total * 1000})

    with open("/root/m0-probe/ocr/t5_e2e.json", "w") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print("\n[saved] t5_e2e.json")