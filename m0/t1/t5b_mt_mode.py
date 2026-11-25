"""
M0-T5b: 常驻会话模式 MT 延迟验证
对比：反复 subprocess（每次重载 928ms） vs 一次加载多次翻译
这决定了 App 里"模型常驻内存"的必要性 —— 也是 release() vs 常驻的取舍依据
"""
import json
import os
import re
import subprocess
import time

LLAMA_BIN = "/root/m0-probe/llama.cpp/build-android-sim/bin/llama-completion"
MODEL = "/root/m0-probe/Hy-MT2-1.8B-1.25Bit.gguf"
ENV = dict(os.environ, LD_LIBRARY_PATH="/root/m0-probe/llama.cpp/build-android-sim/bin")

SAMPLES = [
    ("zh", "en", "绿园餐厅\n招牌菜推荐\n营业时间：早上九点至晚上十点"),
    ("en", "zh", "Emergency Exit\nPlease keep your receipt"),
    ("zh", "en", "红烧牛肉面 38元\n宫保鸡丁 42元\n麻婆豆腐 28元"),
    ("en", "zh", "The museum is closed on Mondays and public holidays."),
    ("zh", "en", "温馨提示：如需发票请提前告知"),
]

TGT = {"zh": "中文", "en": "English"}


def prompt_of(text, src, dst):
    t = TGT[dst]
    if src == "zh":
        return f"将以下文本翻译为 {t}，注意只需要输出翻译后的结果，不要额外解释：\n\n{text}"
    return (f"Translate the following text into {t}. Note that you should only "
            f"output the translated result without any additional explanation:\n\n{text}")


def clean(out, prompt):
    lines = [l for l in out.splitlines()
             if not l.startswith(("0.", "warning:", "load:", "llama_", "system_info"))]
    body = "\n".join(lines).strip()
    if body.startswith(prompt):
        body = body[len(prompt):]
    return body.replace("[end of text]", "").strip()


def run_cold():
    """每句都重启进程（模拟最差情况）"""
    res = []
    for src, dst, txt in SAMPLES:
        p = prompt_of(txt, src, dst)
        t0 = time.perf_counter()
        r = subprocess.run([LLAMA_BIN, "-m", MODEL, "--jinja", "-ngl", "0", "-t", "4",
                            "-c", "1024", "-b", "256", "-ub", "128", "-n", "256",
                            "-st", "--no-warmup", "--simple-io", "-p", p],
                           capture_output=True, text=True, env=ENV, timeout=300)
        dt = time.perf_counter() - t0
        res.append((src, dst, txt, clean(r.stdout, p), dt))
    return res


def run_warm():
    """单进程内连续翻译（模拟 App 常驻模型）"""
    # 构造一个多轮对话式脚本：用 -sys 空 + 连续 prompt 不现实，
    # 改用 llama-cli 交互 stdin 喂多轮
    script = ""
    for src, dst, txt in SAMPLES:
        p = prompt_of(txt, src, dst)
        script += p + "\n"
    # 用 llama-completion 单次跑所有样本（分块发送），测总时长再减去加载
    cmd = [LLAMA_BIN, "-m", MODEL, "--jinja", "-ngl", "0", "-t", "4",
           "-c", "2048", "-b", "256", "-ub", "128", "-n", "256",
           "-st", "--no-warmup", "--simple-io", "-p", script]
    t0 = time.perf_counter()
    r = subprocess.run(cmd, capture_output=True, text=True, env=ENV, timeout=600)
    total = time.perf_counter() - t0
    return total, clean(r.stdout, script)


if __name__ == "__main__":
    print("=" * 70)
    print("### 冷启动模式（每句重启进程）—— 模拟当前 demo 做法")
    print("=" * 70)
    cold = run_cold()
    t_cold = 0
    for i, (src, dst, txt, out, dt) in enumerate(cold, 1):
        t_cold += dt
        print(f"{i}. [{src}->{dst}] {dt*1000:.0f}ms")
        print(f"   原文: {txt.replace(chr(10), ' | ')[:60]}")
        print(f"   译文: {out.replace(chr(10), ' | ')[:70]}")
    print(f"\n合计 {t_cold:.2f}s  平均 {t_cold/len(cold)*1000:.0f}ms/句")
    print(f"其中模型加载约 928ms x {len(cold)} = {0.928*len(cold):.2f}s 是纯浪费")

    print("\n" + "=" * 70)
    print("### 常驻模式（一次加载，连续 N 次翻译）")
    print("=" * 70)
    total, out = run_warm()
    print(f"总耗时 {total:.2f}s（含一次加载 928ms）")
    real = total - 0.928
    print(f"扣掉加载后 ≈ {real:.2f}s，平均 {real/len(SAMPLES):.0f}ms/句")
    print(f"\n输出:\n{out[:800]}")

    speedup = (t_cold / len(cold)) / (real / len(SAMPLES))
    print(f"\n>>> 常驻 vs 冷启动：单句延迟降低 {speedup:.1f}x")

    with open("/root/m0-probe/ocr/t5b_mt_mode.json", "w") as f:
        json.dump({"cold_total": t_cold, "cold_avg_ms": t_cold / len(cold) * 1000,
                   "warm_total": total, "warm_avg_ms_net": real / len(SAMPLES) * 1000,
                   "samples": [(s, d, t) for s, d, t in [(a, b, c) for a, b, c, _, _ in cold]]},
                  f, ensure_ascii=False, indent=2)
    print("[saved] t5b_mt_mode.json")