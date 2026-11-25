"""
M0-T1: PP-OCRv6 (small) 纯 ONNX Runtime 管线验证
- 检测: DB (Differentiable Binarization) + 多边形后处理
- 识别: CTCLabelDecode + 动态宽度
- 不依赖 PaddlePaddle 生态，可在 Android 用 ONNX Runtime 复现同一逻辑
"""
import numpy as np
import cv2
import yaml
import onnxruntime as ort
import time, json, sys, os

DET_ONNX = "/root/m0-probe/ocr/det_inference.onnx"
REC_ONNX = "/root/m0-probe/ocr/rec_inference.onnx"
REC_YML  = "/root/m0-probe/ocr/rec_inference.yml"

# ---------- 配置 ----------
with open(REC_YML) as f:
    rec_cfg = yaml.safe_load(f)
CHAR_DICT = rec_cfg["PostProcess"]["character_dict"]
CHARS = ["blank"] + list(CHAR_DICT) + [" "]

DET_THRESH   = 0.2
BOX_THRESH   = 0.45
UNCLIP_RATIO = 1.4
MAX_CAND     = 3000
REC_H, REC_W = 48, 320
REC_MAX_W = 1280   # 动态宽度上限（32 的倍数）

print(f"[cfg] det thresh={DET_THRESH} box={BOX_THRESH} unclip={UNCLIP_RATIO}")
print(f"[cfg] rec {REC_H}x{REC_W}, char dict={len(CHAR_DICT)} -> total {len(CHARS)}")

# ---------- Session ----------
so = ort.SessionOptions()
so.intra_op_num_threads = 4
so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
t0 = time.perf_counter()
det_sess = ort.InferenceSession(DET_ONNX, so, providers=["CPUExecutionProvider"])
rec_sess = ort.InferenceSession(REC_ONNX, so, providers=["CPUExecutionProvider"])
print(f"[load] both sessions {1000*(time.perf_counter()-t0):.0f} ms")
print(f"[io] det in={[i.name for i in det_sess.get_inputs()]} out={[o.name for o in det_sess.get_outputs()]}")
print(f"[io] rec in={[i.name for i in rec_sess.get_inputs()]} out={[o.name for o in rec_sess.get_outputs()]}")


# ---------- DET ----------
def det_preprocess(img, limit_side=960):
    h, w = img.shape[:2]
    ratio = 1.0
    if max(h, w) > limit_side:
        ratio = limit_side / max(h, w)
    rh, rw = int(h * ratio), int(w * ratio)
    rh = max(32, int(round(rh / 32)) * 32)
    rw = max(32, int(round(rw / 32)) * 32)
    resized = cv2.resize(img, (rw, rh))
    scale = np.array([rw / w, rh / h], dtype=np.float32)
    x = resized.astype(np.float32) / 255.0
    mean = np.array([0.485, 0.456, 0.406], dtype=np.float32)
    std = np.array([0.229, 0.224, 0.225], dtype=np.float32)
    x = (x - mean) / std
    x = x.transpose(2, 0, 1)[None, ...]
    return x.astype(np.float32), scale, (rh, rw)


def det_postprocess(pred, scale, orig_hw, thresh, box_thresh, unclip_ratio, max_cand):
    prob = pred[0, 0]
    bitmap = (prob > thresh).astype(np.uint8)
    contours, _ = cv2.findContours(bitmap, cv2.RETR_LIST, cv2.CHAIN_APPROX_SIMPLE)
    ox, oy = scale
    boxes = []
    for cnt in contours[:max_cand]:
        rect = cv2.minAreaRect(cnt)
        box = cv2.boxPoints(rect)
        if min(rect[1]) < 3:
            continue
        score = box_score_fast(prob, box)
        if score < box_thresh:
            continue
        area = cv2.contourArea(box)
        length = cv2.arcLength(box, True)
        if length <= 0:
            continue
        distance = area * unclip_ratio / length
        expanded = unclip(box, distance)
        if expanded is None or len(expanded) < 4:
            continue
        expanded[:, 0] /= ox
        expanded[:, 1] /= oy
        expanded[:, 0] = np.clip(expanded[:, 0], 0, orig_hw[1] - 1)
        expanded[:, 1] = np.clip(expanded[:, 1], 0, orig_hw[0] - 1)
        boxes.append(expanded.astype(np.float32))
    return boxes


def box_score_fast(prob, box):
    h, w = prob.shape
    box = box.copy()
    xmin = int(np.clip(np.floor(box[:, 0].min()), 0, w - 1))
    xmax = int(np.clip(np.ceil(box[:, 0].max()), 0, w - 1))
    ymin = int(np.clip(np.floor(box[:, 1].min()), 0, h - 1))
    ymax = int(np.clip(np.ceil(box[:, 1].max()), 0, h - 1))
    if xmax <= xmin or ymax <= ymin:
        return 0.0
    mask = np.zeros((ymax - ymin + 1, xmax - xmin + 1), dtype=np.uint8)
    box[:, 0] -= xmin
    box[:, 1] -= ymin
    cv2.fillPoly(mask, box.astype(np.int32).reshape(1, -1, 2), 1)
    if mask.sum() == 0:
        return 0.0
    return float(cv2.mean(prob[ymin:ymax + 1, xmin:xmax + 1], mask)[0])


def unclip(box, distance):
    try:
        import pyclipper
        pco = pyclipper.PyclipperOffset()
        pco.AddPath([tuple(p) for p in box], pyclipper.JT_ROUND, pyclipper.ET_CLOSEDPOLYGON)
        sol = pco.Execute(distance)
        if not sol or len(sol[0]) < 4:
            return None
        return np.array(sol[0], dtype=np.float32)
    except ImportError:
        c = box.mean(axis=0)
        v = box - c
        n = np.linalg.norm(v, axis=1, keepdims=True)
        n[n == 0] = 1
        return c + v * (1 + distance / n.mean())


# ---------- REC ----------
def rec_preprocess(crop_img, h=REC_H, w=REC_W):
    """PaddleOCR RecResizeImg 的动态版：按 aspect ratio 决定宽度
    模型输入是动态的 [N,3,48,W]，所以可以放更宽，避免长文本被压缩导致 'Garden'->'Geen'
    """
    ch, cw = crop_img.shape[:2]
    if ch == 0 or cw == 0:
        return None, 0.0
    ratio = cw / float(ch)
    imgW = int(round(h * ratio))
    # 关键：不硬压到 320，按 aspect 放宽，上限 1280（1 个 32 的倍数）
    imgW = max(32, min(imgW, REC_MAX_W))
    imgW = int(round(imgW / 32.0)) * 32
    resized = cv2.resize(crop_img, (imgW, h))
    pad = np.zeros((h, imgW, 3), dtype=np.uint8)
    pad[:, :] = resized
    x = pad.astype(np.float32) / 255.0
    x = (x - 0.5) / 0.5
    x = x.transpose(2, 0, 1)[None, ...]
    # valid_ratio = 1.0（我们直接按需要宽度出图，不补零）
    return x.astype(np.float32), 1.0


def rec_decode(logits, valid_ratio):
    preds = logits[0]
    idx = preds.argmax(axis=1)
    prob = preds.max(axis=1)
    keep = []
    prev = -1
    for i, k in enumerate(idx):
        if k != 0 and k != prev:
            keep.append(i)
        prev = k
    if not keep:
        return "", 0.0
    maxT = int(preds.shape[0] * valid_ratio) + 1
    chars, scores = [], []
    for i in keep:
        if i >= maxT:
            continue
        k = idx[i]
        chars.append(CHARS[k] if k < len(CHARS) else "?")
        scores.append(prob[i])
    return "".join(chars), (float(np.mean(scores)) if scores else 0.0)


def get_mini_boxes(contour):
    """PaddleOCR 的 get_mini_boxes：统一为 4 点并排序（TL,TR,BR,BL）"""
    pts = contour.reshape(-1, 2).astype(np.float32)
    if len(pts) < 4:
        return None, 0, 0
    if len(pts) > 4:
        hull = cv2.convexHull(pts)
        rect = cv2.minAreaRect(hull)
        pts = cv2.boxPoints(rect).astype(np.float32)
    # 排序
    xs = np.argsort(pts[:, 0])
    pts = pts[xs]
    left = pts[:2]
    right = pts[2:]
    l = left[np.argsort(left[:, 1])]
    r = right[np.argsort(right[:, 1])]
    tl, bl = l[0], l[1]
    tr, br = r[0], r[1]
    box = np.array([tl, tr, br, bl], dtype=np.float32)
    side_w = max(np.linalg.norm(box[0] - box[1]), np.linalg.norm(box[2] - box[3]))
    side_h = max(np.linalg.norm(box[1] - box[2]), np.linalg.norm(box[0] - box[3]))
    return box, side_w, side_h


def get_rotate_crop(img, box):
    """按四边形透视裁正（PaddleOCR get_rotate_crop_image）"""
    b, w, h = get_mini_boxes(np.array(box, dtype=np.float32).reshape(-1, 1, 2))
    if b is None:
        return None
    w, h = int(round(w)), int(round(h))
    if w < 2 or h < 2:
        return None
    dst = np.array([[0, 0], [w, 0], [w, h], [0, h]], dtype=np.float32)
    M = cv2.getPerspectiveTransform(b.reshape(4, 2), dst)
    crop = cv2.warpPerspective(img, M, (w, h))
    # 竖排文本（高远大于宽）：旋转 90°
    if crop.shape[0] >= crop.shape[1] * 1.5:
        crop = np.rot90(crop, 3)
    return np.ascontiguousarray(crop)


def sort_boxes(boxes):
    if not boxes:
        return []
    items = []
    for b in boxes:
        ys, xs = b[:, 1], b[:, 0]
        items.append({"box": b, "y": float(ys.mean()), "x": float(xs.mean()),
                      "h": float(ys.max() - ys.min())})
    items.sort(key=lambda t: t["y"])
    lines = []
    for it in items:
        placed = False
        for ln in lines:
            if abs(it["y"] - ln["y"]) < 0.6 * max(it["h"], ln["h"]):
                ln["items"].append(it)
                ln["y"] = float(np.mean([i["y"] for i in ln["items"]]))
                placed = True
                break
        if not placed:
            lines.append({"y": it["y"], "h": it["h"], "items": [it]})
    lines.sort(key=lambda l: l["y"])
    out = []
    for ln in lines:
        ln["items"].sort(key=lambda t: t["x"])
        out.extend(ln["items"])
    return [it["box"] for it in out]


def run_ocr(img_bgr, limit_side=960, verbose=True):
    orig_h, orig_w = img_bgr.shape[:2]
    t_s = time.perf_counter()

    t0 = time.perf_counter()
    x, scale, rsz = det_preprocess(img_bgr, limit_side)
    det_in = det_sess.get_inputs()[0].name
    t_pre = time.perf_counter() - t0

    t0 = time.perf_counter()
    pred = det_sess.run(None, {det_in: x})[0]
    t_det = time.perf_counter() - t0

    t0 = time.perf_counter()
    boxes = det_postprocess(pred, scale, (orig_h, orig_w),
                            DET_THRESH, BOX_THRESH, UNCLIP_RATIO, MAX_CAND)
    t_dpost = time.perf_counter() - t0
    boxes = sort_boxes(boxes)

    t0 = time.perf_counter()
    crops, metas, kept_boxes = [], [], []
    for b in boxes:
        crop = get_rotate_crop(img_bgr, b)
        if crop is None:
            continue
        xr, vr = rec_preprocess(crop)
        if xr is None:
            continue
        crops.append(xr)
        metas.append(vr)
        kept_boxes.append(b)
    t_rpre = time.perf_counter() - t0

    t0 = time.perf_counter()
    results = []
    if crops:
        rec_in = rec_sess.get_inputs()[0].name
        # 按输入宽度分组，同宽的一起 batch 推理（提升吞吐）
        groups = {}
        for i, xr in enumerate(crops):
            w = xr.shape[3]
            groups.setdefault(w, []).append(i)
        for w, idxs in groups.items():
            # 每个 batch 最多 8 条，避免内存尖峰
            for c in range(0, len(idxs), 8):
                chunk = idxs[c:c + 8]
                batch = np.concatenate([crops[i] for i in chunk], axis=0)
                logits = rec_sess.run(None, {rec_in: batch})[0]  # [N,T,C]
                for j, i in enumerate(chunk):
                    txt, sc = rec_decode(logits[j:j + 1], metas[i])
                    if txt.strip():
                        results.append({"text": txt, "score": sc, "box": kept_boxes[i].tolist()})
    t_rec = time.perf_counter() - t0

    total = time.perf_counter() - t_s
    if verbose:
        print(f"[ocr] {orig_w}x{orig_h} -> det_in {rsz} | "
              f"detPre {1000*t_pre:.0f} detInf {1000*t_det:.0f} detPost {1000*t_dpost:.0f} | "
              f"crops {len(crops)} | rec {1000*t_rec:.0f} | total {1000*total:.0f} ms")
    return {"results": results,
            "timing": {"det_pre": t_pre, "det_inf": t_det, "det_post": t_dpost,
                       "rec": t_rec, "total": total},
            "n_boxes": len(boxes), "n_texts": len(results)}


def make_test_image():
    img = np.full((900, 1200, 3), 255, dtype=np.uint8)
    items = [
        ("Welcome to Green Garden Restaurant", 60, 80, 1.4),
        ("Open 09:00 - 22:00  /  Ying Ye 09:00 - 22:00", 60, 250, 1.1),
        ("1. Braised Beef Noodles ......... 38", 60, 320, 1.2),
        ("2. Kung Pao Chicken ............. 42", 60, 440, 1.2),
        ("Call 400-123-4567 for reservation", 60, 660, 1.0),
        ("Please keep your receipt", 60, 730, 1.0),
    ]
    for text, x, y, sc in items:
        cv2.putText(img, text, (x, y), cv2.FONT_HERSHEY_SIMPLEX, sc, (0, 0, 0), 2, cv2.LINE_AA)
    return img


if __name__ == "__main__":
    if len(sys.argv) > 1:
        path = sys.argv[1]
        img = cv2.imread(path)
        if img is None:
            print(f"[err] cannot read {path}")
            sys.exit(1)
        print(f"[img] {path} {img.shape}")
    else:
        img = make_test_image()
        cv2.imwrite("/root/m0-probe/ocr/test_page.png", img)
        print("[img] generated test_page.png 1200x900")

    r = run_ocr(img)
    print(f"\n[detected] {r['n_boxes']} boxes, {r['n_texts']} texts")
    print("=" * 70)
    for i, it in enumerate(r["results"]):
        print(f"{i+1:2d}. [{it['score']:.3f}] {it['text']}")
    print("=" * 70)
    with open("/root/m0-probe/ocr/result.json", "w") as f:
        json.dump(r, f, ensure_ascii=False, indent=2)
    print("[saved] result.json")