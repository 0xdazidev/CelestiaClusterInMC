# 灾变（龙卷风 / 沙尘暴 / 暴风雪 / 大雾）用的噪声贴图：256×256，四边无缝。
#   R = 大块的云状噪声，G = 细一些的云状噪声，B = 横向拉长的条纹噪声（漏斗云上的螺旋条纹）
# 着色器（shaders/core/storm.fsh）把几个通道按不同速度滚动后相乘，得到不断翻涌的烟尘。
# /usr/local/bin/python3 -I make_storm_textures.py <textures/fx 目录>
import sys, os
import numpy as np
from PIL import Image

out = sys.argv[1]
N = 256
rng = np.random.default_rng(20261111)


def tile_noise(period_x, period_y):
    """周期性的值噪声（平滑插值），返回 N×N、0–1。"""
    g = rng.random((period_y, period_x))
    ys = np.arange(N) / N * period_y
    xs = np.arange(N) / N * period_x
    y0 = np.floor(ys).astype(int); x0 = np.floor(xs).astype(int)
    fy = ys - y0; fx = xs - x0
    fy = fy * fy * (3 - 2 * fy); fx = fx * fx * (3 - 2 * fx)
    y1 = (y0 + 1) % period_y; x1 = (x0 + 1) % period_x
    a = g[np.ix_(y0, x0)]; b = g[np.ix_(y0, x1)]; c = g[np.ix_(y1, x0)]; d = g[np.ix_(y1, x1)]
    fx = fx[None, :]; fy = fy[:, None]
    return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy


def fbm(px, py, octaves):
    v = np.zeros((N, N)); amp = 1.0; tot = 0.0
    for o in range(octaves):
        v += amp * tile_noise(px * 2 ** o, py * 2 ** o); tot += amp; amp *= 0.5
    v /= tot
    v = (v - v.min()) / (v.max() - v.min())
    return v


r = fbm(3, 3, 5)
g = fbm(6, 6, 4)
b = fbm(2, 14, 4)                      # 横向拉长：x 方向 2 个周期、y 方向 14 个
r = np.clip((r - 0.5) * 1.35 + 0.5, 0, 1)
g = np.clip((g - 0.5) * 1.25 + 0.5, 0, 1)
b = np.clip((b - 0.5) * 1.5 + 0.5, 0, 1)
img = np.stack([r, g, b, np.ones_like(r)], -1)
Image.fromarray((img * 255).astype(np.uint8), 'RGBA').save(os.path.join(out, 'storm_noise.png'))
open(os.path.join(out, 'storm_noise.png.mcmeta'), 'w').write('{"texture": {"blur": true, "clamp": false}}\n')
print('ok')


# ---- 云团贴片（storm_puff.png）----
# 龙卷风的漏斗、云盖、尘土，暴风雪的云和雪幕，大雾的雾团，都是用几千张这种柔边云团贴片叠出来的
# （画法参考 Weather2 / Weather, Storms & Tornadoes：一圈圈贴片绕着轴转，每片明暗随机，叠起来边缘是毛茸茸的颗粒感）。
# 一张图里 2×2 四种形状，每种 128×128：不规则的轮廓 + 云状的浓淡 + 细颗粒，四边透明（相邻的格子不会互相渗色）。
def puff(seed):
    r = np.random.default_rng(seed)
    n = 128
    ys, xs = np.mgrid[0:n, 0:n]
    cx = (xs + 0.5) / n * 2 - 1; cy = (ys + 0.5) / n * 2 - 1
    ang = np.arctan2(cy, cx); d = np.hypot(cx, cy)
    # 不规则的轮廓：半径随方向起伏（几个低频正弦叠加）
    # （半径 + 起伏最大 0.955 < 1：轮廓不会碰到格子的边，否则贴片会露出一条直边；云团要尽量占满格子——
    #  空白多的话同样的浓度要叠更多张，白白多画很多透明像素）
    rad = 0.76 + sum(a * np.sin(k * ang + r.uniform(0, 6.28)) for k, a in ((2, 0.07), (3, 0.06), (5, 0.04), (7, 0.025)))
    edge = np.clip((rad - d) / 0.34, 0, 1)
    edge = edge * edge * (3 - 2 * edge)

    def vnoise(cells):
        g = r.random((cells + 1, cells + 1))
        gx = xs / n * cells; gy = ys / n * cells
        x0 = np.floor(gx).astype(int); y0 = np.floor(gy).astype(int)
        fx = gx - x0; fy = gy - y0
        fx = fx * fx * (3 - 2 * fx); fy = fy * fy * (3 - 2 * fy)
        return (g[y0, x0] * (1 - fx) + g[y0, x0 + 1] * fx) * (1 - fy) + (g[y0 + 1, x0] * (1 - fx) + g[y0 + 1, x0 + 1] * fx) * fy

    billow = 0.5 * vnoise(4) + 0.3 * vnoise(8) + 0.2 * vnoise(16)
    billow = (billow - billow.min()) / (billow.max() - billow.min())
    grain = np.clip(0.50 + 0.80 * vnoise(40), 0, 1)        # 细颗粒（约 3 像素一粒），叠起来有沙沙的颗粒感
    alpha = edge * np.clip(0.35 + 1.0 * billow, 0, 1) * grain
    alpha = np.clip(alpha * 0.95, 0, 1)
    shade = np.clip(0.80 + 0.26 * (0.6 * vnoise(6) + 0.4 * vnoise(20)), 0, 1)
    return np.stack([shade, shade, shade, alpha], -1)


atlas = np.zeros((256, 256, 4))
for i in range(4):
    atlas[(i // 2) * 128:(i // 2) * 128 + 128, (i % 2) * 128:(i % 2) * 128 + 128] = puff(100 + i)
Image.fromarray((atlas * 255).astype(np.uint8), 'RGBA').save(os.path.join(out, 'storm_puff.png'))
open(os.path.join(out, 'storm_puff.png.mcmeta'), 'w').write('{"texture": {"blur": true, "clamp": true}}\n')
print('puff ok')
