#!/usr/bin/env python3
"""
构建离线中文手写识别二进制笔画模板库 (SRHW v1)：
- 来源：MakeMeAHanzi (graphics.txt) 标准汉字笔顺中轴轨迹 + 常用高频字词频表 (pinyin_chars.tsv)
- 输出：
  - app/src/main/assets/dict/handwriting_strokes.bin
  - ime-engine/src/test/resources/dict/handwriting_strokes.bin
- 特性：
  - 等比例归一化（严格保留横/竖/撇/捺/扁/长形体比例，避免“一”被拉成折线）
  - 每笔按弧长均匀重采样 K=6 点，量化至 uint8 (0..255)
  - 覆盖前 4,200 个最高频常用汉字 + 0~9 阿拉伯数字，总文件约 ~500KB（APK 内压缩后 ~260KB）
"""
import json
import math
import os
import shutil
import struct

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
GRAPHICS_PATH = os.path.join(ROOT, "tools", "raw_dicts", "graphics.txt")
CHARS_TSV_PATH = os.path.join(ROOT, "app", "src", "main", "assets", "dict", "pinyin_chars.tsv")
WORDS_TSV_PATH = os.path.join(ROOT, "app", "src", "main", "assets", "dict", "pinyin_words.tsv")
OUT_APP = os.path.join(ROOT, "app", "src", "main", "assets", "dict", "handwriting_strokes.bin")
OUT_TEST = os.path.join(ROOT, "ime-engine", "src", "test", "resources", "dict", "handwriting_strokes.bin")

POINTS_PER_STROKE = 6
MAX_HANZI = 4500


def load_char_frequencies():
    freqs = {}
    with open(CHARS_TSV_PATH, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) < 3:
                continue
            ch = parts[1]
            if len(ch) != 1:
                continue
            try:
                val = float(parts[2])
            except ValueError:
                continue
            if val > freqs.get(ch, 0.0):
                freqs[ch] = val

    # Enrich with real-world character usage frequency across 35,000+ words
    if os.path.exists(WORDS_TSV_PATH):
        with open(WORDS_TSV_PATH, "r", encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line or line.startswith("#"):
                    continue
                parts = line.split("\t")
                if len(parts) < 3:
                    continue
                word = parts[0]
                try:
                    wfreq = float(parts[2])
                except ValueError:
                    continue
                for ch in word:
                    if "\u4e00" <= ch <= "\u9fff":
                        freqs[ch] = freqs.get(ch, 0.0) + wfreq * 0.25
    return freqs


def resample_polyline(pts, k):
    if not pts:
        return [(0.5, 0.5)] * k
    if len(pts) == 1:
        return [pts[0]] * k

    cum = [0.0]
    for i in range(1, len(pts)):
        dx = pts[i][0] - pts[i - 1][0]
        dy = pts[i][1] - pts[i - 1][1]
        cum.append(cum[-1] + math.hypot(dx, dy))

    total = cum[-1]
    if total < 1e-6:
        return [pts[0]] * k

    out = []
    seg_idx = 0
    for j in range(k):
        target = (j / (k - 1)) * total
        while seg_idx < len(cum) - 2 and cum[seg_idx + 1] < target:
            seg_idx += 1
        seg_len = cum[seg_idx + 1] - cum[seg_idx]
        if seg_len < 1e-6:
            out.append(pts[seg_idx])
        else:
            t = (target - cum[seg_idx]) / seg_len
            x = pts[seg_idx][0] + (pts[seg_idx + 1][0] - pts[seg_idx][0]) * t
            y = pts[seg_idx][1] + (pts[seg_idx + 1][1] - pts[seg_idx][1]) * t
            out.append((x, y))
    return out


def normalize_strokes(raw_strokes):
    """Aspect-preserving normalization into [0.05, 0.95] centered at (0.5, 0.5)."""
    xs = [p[0] for st in raw_strokes for p in st]
    ys = [p[1] for st in raw_strokes for p in st]
    if not xs:
        return []
    min_x, max_x = min(xs), max(xs)
    min_y, max_y = min(ys), max(ys)
    w = max_x - min_x
    h = max_y - min_y
    span = max(w, h, 1e-3)
    cx = (min_x + max_x) * 0.5
    cy = (min_y + max_y) * 0.5
    scale = 0.90 / span

    norm = []
    for st in raw_strokes:
        pts = [((x - cx) * scale + 0.5, (y - cy) * scale + 0.5) for (x, y) in st]
        resampled = resample_polyline(pts, POINTS_PER_STROKE)
        norm.append(resampled)
    return norm


def build_digit_templates():
    """Standard handwritten 0..9 templates in screen coordinates (top-left origin)."""
    digits = {
        "0": [[(0.5, 0.08), (0.2, 0.25), (0.16, 0.55), (0.3, 0.88), (0.55, 0.92), (0.82, 0.72), (0.82, 0.3), (0.5, 0.08)]],
        "1": [[(0.45, 0.12), (0.5, 0.1), (0.5, 0.92)]],
        "2": [[(0.22, 0.26), (0.48, 0.1), (0.76, 0.22), (0.68, 0.5), (0.22, 0.88), (0.82, 0.88)]],
        "3": [[(0.24, 0.18), (0.68, 0.14), (0.72, 0.36), (0.45, 0.48), (0.76, 0.62), (0.68, 0.88), (0.24, 0.84)]],
        "4": [[(0.62, 0.12), (0.2, 0.62), (0.84, 0.62)], [(0.66, 0.14), (0.66, 0.9)]],
        "5": [[(0.76, 0.14), (0.28, 0.14), (0.24, 0.46), (0.66, 0.46), (0.78, 0.68), (0.58, 0.9), (0.22, 0.84)]],
        "6": [[(0.68, 0.12), (0.34, 0.36), (0.22, 0.72), (0.46, 0.9), (0.78, 0.74), (0.68, 0.5), (0.28, 0.56)]],
        "7": [[(0.2, 0.16), (0.8, 0.16), (0.42, 0.9)]],
        "8": [[(0.52, 0.12), (0.24, 0.28), (0.76, 0.68), (0.5, 0.9), (0.24, 0.7), (0.76, 0.28), (0.52, 0.12)]],
        "9": [[(0.76, 0.32), (0.54, 0.12), (0.24, 0.26), (0.32, 0.5), (0.74, 0.44), (0.74, 0.18), (0.58, 0.9)]],
    }
    res = []
    for ch, raw in digits.items():
        res.append((ch, 160, normalize_strokes(raw)))
    return res


def main():
    freqs = load_char_frequencies()
    print(f"Loaded {len(freqs)} character frequencies from pinyin_chars.tsv")

    candidates = []
    with open(GRAPHICS_PATH, "r", encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if not line:
                continue
            obj = json.loads(line)
            ch = obj.get("character", "")
            medians = obj.get("medians", [])
            if len(ch) != 1 or not medians or len(medians) > 28:
                continue
            cp = ord(ch)
            if cp > 0xFFFF:
                continue
            freq = freqs.get(ch, 0.0)
            if freq <= 0.0:
                continue
            # Flip Y from font coordinates (upward Y) to screen coordinates (downward Y)
            screen_strokes = []
            for st in medians:
                if not st:
                    continue
                pts = [(float(p[0]), 900.0 - float(p[1])) for p in st]
                screen_strokes.append(pts)
            if not screen_strokes:
                continue
            candidates.append((freq, ch, screen_strokes))

    candidates.sort(key=lambda x: x[0], reverse=True)
    selected = candidates[:MAX_HANZI]
    print(f"Selected {len(selected)} highest-frequency Hanzi templates (top freq={selected[0][0]:.1f}, tail={selected[-1][0]:.1f})")

    max_log = math.log1p(selected[0][0]) if selected else 1.0
    entries = []
    for freq, ch, screen_strokes in selected:
        norm = normalize_strokes(screen_strokes)
        score = int(round((math.log1p(freq) / max_log) * 250.0))
        score = max(1, min(255, score))
        entries.append((ch, score, norm))

    entries.extend(build_digit_templates())

    # Sort by stroke count then descending frequency for cache-friendly loading
    entries.sort(key=lambda x: (len(x[2]), -x[1]))

    buf = bytearray()
    buf.extend(b"SRHW")
    buf.extend(struct.pack(">HBI", 1, POINTS_PER_STROKE, len(entries)))

    for ch, freq_score, norm_strokes in entries:
        buf.extend(struct.pack(">HBB", ord(ch), freq_score, len(norm_strokes)))
        for st in norm_strokes:
            for (x, y) in st:
                qx = max(0, min(255, int(round(x * 255.0))))
                qy = max(0, min(255, int(round(y * 255.0))))
                buf.append(qx)
                buf.append(qy)

    os.makedirs(os.path.dirname(OUT_APP), exist_ok=True)
    with open(OUT_APP, "wb") as f:
        f.write(buf)
    os.makedirs(os.path.dirname(OUT_TEST), exist_ok=True)
    shutil.copy2(OUT_APP, OUT_TEST)

    print(f"Wrote {len(entries)} handwriting templates ({len(buf):,} bytes / {len(buf)/1024:.1f} KB)")
    print(f"  -> {OUT_APP}")
    print(f"  -> {OUT_TEST}")


if __name__ == "__main__":
    main()
