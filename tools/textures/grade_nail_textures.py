# 天钉贴图调色：石质外壳提亮，晶体改成 macOS 系统蓝（#007AFF）
# python3 -I grade_nail_textures.py <mod/.../textures/entity> <assets/models/bake_raw> [--refresh]
#
# export_mc.py 烘出来的原始贴图第一次运行时会备份到 bake_raw/，之后总是从备份调色（重复运行结果不变）。
# 重新跑过 export_mc.py 之后加 --refresh，用新烘的贴图覆盖备份。
#
# 晶体分两层画：颜色层受光照影响，发光层全亮叠加。两层相加 = 系统蓝 (0, 122, 255)：
#   颜色层 (0, 6, 14)，发光层 (0, 116, 241)。晶体是光源，颜色几乎全在发光层里，所以白天黑夜都是同一个系统蓝，
#   夜里不会变暗（之前颜色层占一半，夜里只剩一半亮度的暗蓝）。原来的明暗起伏（±15%）也放进发光层。
# 原来的两层都带不少绿色，叠加后蓝色通道先饱和，绿色继续上涨，看起来就成了青色。
import sys, os, glob, shutil, colorsys
import numpy as np
from PIL import Image

TEX, RAW = sys.argv[1], sys.argv[2]
refresh = "--refresh" in sys.argv
os.makedirs(RAW, exist_ok=True)

CRYSTAL_BASE = np.array([0, 6, 14], float)
CRYSTAL_GLOW = np.array([0, 116, 241], float)
STONE_GAIN = 0.25          # 浅色石面最多提亮 25%

def smooth(a, b, x):
    t = np.clip((x - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)

names = sorted(os.path.basename(f)[:-4] for f in glob.glob(os.path.join(TEX, "celestia_*.png")) if not f.endswith("_glow.png"))
for name in names:
    for suffix in ("", "_glow"):
        src = os.path.join(TEX, name + suffix + ".png")
        raw = os.path.join(RAW, name + suffix + ".png")
        if os.path.exists(src) and (refresh or not os.path.exists(raw)):
            shutil.copy2(src, raw)
    c = np.array(Image.open(os.path.join(RAW, name + ".png")).convert("RGB")).astype(float)
    gpath = os.path.join(RAW, name + "_glow.png")
    g = np.array(Image.open(gpath).convert("RGB")).astype(float) if os.path.exists(gpath) else None

    # 晶体区域：发光贴图有亮度的地方（软边，保留烘焙时的过渡）
    m = np.zeros(c.shape[:2]) if g is None else np.clip(g.max(2) / max(1.0, np.percentile(g.max(2)[g.max(2) > 8], 90) if (g.max(2) > 8).any() else 1.0), 0, 1)

    # 石质外壳：低饱和、偏亮的像素按亮度渐进提亮；深色断面碎岩和金饰不动
    mx, mn = c.max(2), c.min(2)
    v = mx / 255.0
    sat = np.where(mx > 0, (mx - mn) / np.maximum(mx, 1), 0)
    gain = 1 + STONE_GAIN * smooth(0.35, 0.55, v) * (1 - smooth(0.18, 0.30, sat))
    out = np.clip(c * gain[..., None] + 4 * (gain[..., None] - 1) / STONE_GAIN, 0, 255)

    # 晶体：换成系统蓝，保留原来的明暗起伏（±15%）
    lum = c.mean(2)
    ref = lum[m > 0.5].mean() if (m > 0.5).any() else 1.0
    shade = np.clip(0.85 + 0.3 * (lum / max(ref, 1) - 1) + 0.15, 0.7, 1.15)
    blue = CRYSTAL_BASE[None, None, :] * shade[..., None]
    out = out * (1 - m[..., None]) + blue * m[..., None]
    Image.fromarray(out.round().astype(np.uint8)).save(os.path.join(TEX, name + ".png"))

    if g is not None:
        glow = np.clip(CRYSTAL_GLOW[None, None, :] * shade[..., None], 0, 255) * m[..., None]
        Image.fromarray(glow.round().astype(np.uint8)).save(os.path.join(TEX, name + "_glow.png"))
    used = c.sum(2) > 0
    stone = used & (m < 0.1) & (sat < 0.2) & (v > 0.5)
    print(f"{name:26} stone {c[stone].mean(0).round(0) if stone.any() else '-'} -> {out[stone].mean(0).round(0) if stone.any() else '-'}"
          f" | crystal base+glow -> {(out[m > 0.9] + (glow[m > 0.9] if g is not None else 0)).mean(0).round(0) if (m > 0.9).any() else '-'}")
