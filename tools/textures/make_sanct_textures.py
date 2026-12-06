# 圣土化（天钉异象之后天钉周围地面出现的圣土区域）的贴图
# /usr/local/bin/python3 -I make_sanct_textures.py <assets/celestianail 目录> [vanilla icons.png]
#
# 参考：玩家录的 7.x 圣土化区域视频（地面上一片片半透明白色竖直长方体光柱 + 像素化碎块 + 星点 + 上升的细光线；
# 走进去以后屏幕四周泛起白色雾光，像隔着一颗玻璃球：边缘一圈旋转的白色光弧、彩虹色的折射圈、四角星闪烁，越来越浓，最后白闪）。
#
# 屏幕特效（GUI 里画，position_tex 着色器只丢弃 alpha == 0 的像素，所以雾可以把浓度直接放在 alpha 里）：
#   （折射、重影、色散、发白：着色器 shaders/core/sanct_lens.fsh）
#   sanct_glint.png       边缘的小光点（亮芯 + 细十字光芒），加色
#   sanct_sparkle.png     四角星 ✦（屏幕上和世界里都用），加色
#   sanct_streak.png      竖直细光线（世界里从地面往上流的光），加色
# 世界里：
#   sanct_face.png        光柱侧面：半透明白色，左右和顶边一圈更亮（光柱棱边清楚）
# 界面：
#   sanct_hearts.png      白色爱心（满 / 半 / 闪烁满 / 闪烁半，144×36），中间凯尔特三角（triquetra）。按原版爱心的像素轮廓 ×4 画，
#                         只覆盖原版的红心填充部分，原版的黑色外框照常画（覆盖绘制见 SanctifiedOverlay）
#   ../mob_effect/sanctified.png  状态图标（18×18）
import sys, os, math
import numpy as np
from PIL import Image

root = sys.argv[1]
fx = os.path.join(root, 'textures', 'fx')
gui = os.path.join(root, 'textures', 'gui')
eff = os.path.join(root, 'textures', 'mob_effect')
for d in (fx, gui, eff):
    os.makedirs(d, exist_ok=True)
rng = np.random.default_rng(20261110)


def save_rgba(rgb, a, path):
    img = np.zeros(a.shape + (4,), np.uint8)
    img[..., :3] = np.round(np.clip(rgb, 0, 1) * 255).astype(np.uint8)
    img[..., 3] = np.round(np.clip(a, 0, 1) * 255).astype(np.uint8)
    Image.fromarray(img, 'RGBA').save(path)


def save_add(rgb, path):
    """加色贴图：亮度预乘进 RGB，alpha 恒为 255。"""
    save_rgba(rgb, np.ones(rgb.shape[:2]), path)


def mcmeta(path, blur=True, clamp=True):
    with open(path + '.mcmeta', 'w') as f:
        f.write('{"texture": {"blur": %s, "clamp": %s}}\n' % ('true' if blur else 'false', 'true' if clamp else 'false'))


def smoothstep(e0, e1, x):
    t = np.clip((x - e0) / (e1 - e0), 0, 1)
    return t * t * (3 - 2 * t)


def fbm(h, w, octaves=5, base=4, seed=0):
    """平铺无关的分形值噪声（双线性放大的随机格子叠加），范围约 0–1。"""
    r = np.random.default_rng(seed)
    out = np.zeros((h, w))
    amp, tot = 1.0, 0.0
    for o in range(octaves):
        n = base * 2 ** o
        g = r.random((n + 1, int(n * w / h) + 2))
        ys = np.linspace(0, n, h, endpoint=False)
        xs = np.linspace(0, n * w / h, w, endpoint=False)
        y0 = ys.astype(int); x0 = xs.astype(int)
        fy = (ys - y0)[:, None]; fx_ = (xs - x0)[None, :]
        fy = fy * fy * (3 - 2 * fy); fx_ = fx_ * fx_ * (3 - 2 * fx_)
        a = g[y0][:, x0]; b = g[y0][:, x0 + 1]; c = g[y0 + 1][:, x0]; d = g[y0 + 1][:, x0 + 1]
        out += amp * ((a * (1 - fx_) + b * fx_) * (1 - fy) + (c * (1 - fx_) + d * fx_) * fy)
        tot += amp
        amp *= 0.55
    return out / tot


def hsv(h, s, val):
    h = h % 1.0
    i = np.floor(h * 6).astype(int); f = h * 6 - i
    p = val * (1 - s); q = val * (1 - f * s); t = val * (1 - (1 - f) * s)
    i = i % 6
    r_ = np.choose(i, [val, q, p, p, t, val]); g_ = np.choose(i, [t, val, val, q, p, p]); b_ = np.choose(i, [p, p, t, val, val, q])
    return np.stack([r_, g_, b_], -1)


# 屏幕的水波纹折射、焦散亮线、彩虹弧、发白都由着色器 shaders/core/sanct_lens.fsh 直接对画面做，这里不再做屏幕贴图
W, H = 1024, 576
# ---------------- 四角星 ✦ ----------------
M = 128
y2, x2 = np.mgrid[0:M, 0:M]
u2 = (x2 - (M - 1) / 2) / (M / 2); v2 = (y2 - (M - 1) / 2) / (M / 2)


def spike(across, along, length, width, power):
    t = np.clip(np.abs(along) / length, 0, 1)
    hw = width * (1 - t) ** power + 1e-4
    return np.abs(across) - hw


d1 = spike(u2, v2, 1.0, 0.16, 2.2); d2 = spike(v2, u2, 1.0, 0.16, 2.2)
dd = np.minimum(d1, d2)
core = np.clip(1 - dd / 0.025, 0, 1) * (dd < 0.025)
glow = 0.45 * np.exp(-(np.hypot(u2, v2) / 0.22) ** 2) + 0.12 * np.exp(-(np.hypot(u2, v2) / 0.5) ** 2)
win = np.clip((1 - np.hypot(u2, v2)) / 0.15, 0, 1)
spark = np.clip(core + glow, 0, 1) * win
p = os.path.join(fx, 'sanct_sparkle.png'); save_add(spark[..., None] * np.array([0.95, 0.98, 1.0]), p)

# ---------------- 边缘的小闪光：亮芯 + 一圈彩虹色散边 ----------------
G = 64
yg, xg = np.mgrid[0:G, 0:G]
rg = np.hypot((xg - (G - 1) / 2) / (G / 2), (yg - (G - 1) / 2) / (G / 2))
core = np.exp(-(rg / 0.18) ** 2) + 0.35 * np.exp(-(rg / 0.45) ** 2)
cx2 = (xg - (G - 1) / 2) / (G / 2); cy2 = (yg - (G - 1) / 2) / (G / 2)
flare = np.exp(-(cy2 / 0.035) ** 2) * np.exp(-np.abs(cx2) / 0.35) + np.exp(-(cx2 / 0.035) ** 2) * np.exp(-np.abs(cy2) / 0.35)
glint = (core + 0.6 * flare)[..., None] * np.array([1.0, 0.98, 0.94])
glint *= np.clip((1 - rg) / 0.2, 0, 1)[..., None]
p = os.path.join(fx, 'sanct_glint.png'); save_add(np.clip(glint, 0, 1), p)

# ---------------- 竖直细光线 ----------------
SW, SH = 16, 128
xs = (np.arange(SW) - (SW - 1) / 2) / (SW / 2)
ys = np.arange(SH) / (SH - 1)
across = np.exp(-(xs / 0.28) ** 2)
along = np.sin(np.pi * ys) ** 0.8
streak = along[:, None] * across[None, :]
p = os.path.join(fx, 'sanct_streak.png'); save_add(streak[..., None] * np.ones(3), p)

# ---------------- 光柱侧面 ----------------
FW, FH = 32, 64
a = np.full((FH, FW), 0.50)
nz = rng.normal(0, 1, FW)
nz = np.convolve(nz, np.ones(5) / 5, mode='same')
a += 0.06 * nz[None, :]                          # 竖向的细纹
a[:, :2] = 0.92; a[:, -2:] = 0.92                # 左右棱边
a[:2, :] = 1.0                                   # 顶边（v=0 在贴图上方 = 光柱顶端）
a[:, 2:3] = np.maximum(a[:, 2:3], 0.68); a[:, -3:-2] = np.maximum(a[:, -3:-2], 0.68)
rgb = np.ones((FH, FW, 3))
p = os.path.join(fx, 'sanct_face.png'); save_rgba(rgb, a, p)

# ---------------- 白色爱心（凯尔特三角） ----------------
# 原版 9×9 满心的红色填充像素（icons.png u=52 v=0），外框由原版照常画
HEART = [".........",
         "..RR.RR..",
         ".RRRRRRR.",
         ".RRRRRRR.",
         ".RRRRRRR.",
         "..RRRRR..",
         "...RRR...",
         "....R....",
         "........."]
K = 4
mask = np.zeros((9 * K, 9 * K), bool)
for j, row in enumerate(HEART):
    for i, ch in enumerate(row):
        if ch == 'R':
            mask[j * K:(j + 1) * K, i * K:(i + 1) * K] = True


def triquetra(n, cx, cy, R, w, ss=6, lobe_down=True):
    """凯尔特三角：三个半径 R 的圆心在边长 R 的正三角形顶点上，两两相交成三个尖叶（vesica），取叶片的轮廓线。
    返回每个像素被线条覆盖的比例（ss×ss 超采样）。"""
    g = (np.arange(n * ss) + 0.5) / ss
    Y, X = np.meshgrid(g, g, indexing='ij')
    c = R / math.sqrt(3)
    rot = math.pi / 2 if lobe_down else -math.pi / 2       # 叶尖朝下：顶点圆心在上方
    cen = [(cx + c * math.cos(rot + k * 2 * math.pi / 3 + math.pi), cy + c * math.sin(rot + k * 2 * math.pi / 3 + math.pi)) for k in range(3)]
    line = np.zeros_like(X, bool)
    for a_ in range(3):
        b_ = (a_ + 1) % 3
        da = R - np.hypot(X - cen[a_][0], Y - cen[a_][1])
        db = R - np.hypot(X - cen[b_][0], Y - cen[b_][1])
        inside = np.minimum(da, db)                       # 叶片内部为正，值 = 到叶片边界的距离
        line |= (inside >= -w / 2) & (inside <= w / 2)
    cov = line.reshape(n, ss, n, ss).mean(axis=(1, 3))
    return cov


n = 9 * K
yy, xx = np.mgrid[0:n, 0:n]
shade = np.clip((xx + yy) / (2 * n), 0, 1)
base = (1 - shade[..., None]) * np.array([0.98, 0.99, 1.0]) + shade[..., None] * np.array([0.76, 0.82, 0.93])
tri = triquetra(n, 18.0, 15.5, 9.0, 2.0)
tri_on = tri > 0.42
heart = base.copy()
heart[tri_on] = np.array([0.36, 0.50, 0.78])
hl = np.zeros((n, n), bool); hl[2 * K:3 * K, 2 * K:3 * K] = True     # 原版左上角那颗高光像素
heart[hl & ~tri_on] = np.array([1.0, 1.0, 1.0])
full_a = mask.astype(float)
half_mask = mask.copy(); half_mask[:, 5 * K:] = False
half_a = half_mask.astype(float)
# 闪烁版（刚掉的那几颗心闪的时候用，对应原版闪白的红心）：整体更亮，三角线条淡一些
blink = base * 0.35 + 0.65
blink[tri_on] = np.array([0.66, 0.76, 0.93])
sheet_rgb = np.concatenate([heart, heart, blink, blink], 1)
sheet_a = np.concatenate([full_a, half_a, full_a, half_a], 1)
p = os.path.join(gui, 'sanct_hearts.png'); save_rgba(sheet_rgb, sheet_a, p)
# 线性过滤：GUI 缩放 2 时一颗心只有 18 像素，36 像素的贴图缩小时取平均，三角的细线不会断成锯齿
mcmeta(p, blur=True, clamp=True)

# ---------------- 状态图标 18×18 ----------------
E = 18
cov = triquetra(E, 9.0, 7.1, 7.6, 1.1, ss=10)
icon_line = cov > 0.33
# 白色细线 + 右下方一像素的深蓝投影：在背包界面的浅灰底和 HUD 上都看得清，又不会像整圈描边那样糊成一团
shadow = np.roll(np.roll(icon_line, 1, 0), 1, 1) & ~icon_line
rgb = np.zeros((E, E, 3)); a = np.zeros((E, E))
rgb[shadow] = np.array([0.16, 0.24, 0.46]); a[shadow] = 0.85
rgb[icon_line] = np.array([0.97, 0.98, 1.0]); a[icon_line] = 1.0
save_rgba(rgb, a, os.path.join(eff, 'sanctified.png'))

# ---------------- 圣土沙（白色荒漠的方块）16×16 ----------------
blk = os.path.join(root, 'textures', 'block'); os.makedirs(blk, exist_ok=True)
r2 = np.random.default_rng(7)
base_c = np.array([0.925, 0.937, 0.957])
n16 = r2.random((16, 16))
tex = np.ones((16, 16, 3)) * base_c
tex[n16 < 0.22] = np.array([0.855, 0.874, 0.905])          # 浅灰蓝的颗粒
tex[n16 < 0.07] = np.array([0.800, 0.824, 0.862])
tex[n16 > 0.86] = np.array([0.975, 0.982, 0.995])          # 更白的颗粒
tex[n16 > 0.975] = np.array([0.86, 0.92, 1.0])             # 少量淡蓝的晶粒
save_rgba(tex, np.ones((16, 16)), os.path.join(blk, 'sanctified_sand.png'))

# ---------------- 圣土化后期的方块 16×16 ----------------
r3 = np.random.default_rng(11)
def speckle(base, lo, hi, n=None, seed=0):
    rr = np.random.default_rng(seed)
    nn = rr.random((16, 16)) if n is None else n
    t = np.ones((16, 16, 3)) * np.array(base)
    t[nn < 0.18] = np.array(lo); t[nn > 0.88] = np.array(hi)
    return t

# 圣土石：白色，淡蓝色的方格纹（每 4 格一条），偶尔缺一两个像素露出浅蓝（像被"数字化"的岩石）
st = speckle([0.905, 0.920, 0.945], [0.860, 0.880, 0.915], [0.950, 0.960, 0.980], seed=12)
for k in range(0, 16, 4):
    st[k, :] = st[k, :] * 0.6 + np.array([0.80, 0.86, 0.96]) * 0.4
    st[:, k] = st[:, k] * 0.6 + np.array([0.80, 0.86, 0.96]) * 0.4
for (yy, xx) in [(6, 9), (13, 2), (2, 13)]:
    st[yy, xx] = np.array([0.55, 0.72, 1.0])
save_rgba(st, np.ones((16, 16)), os.path.join(blk, 'sanctified_stone.png'))

# 白骨木（树干被圣土化成白色石质）：侧面是竖向的木纹，顶面是一圈圈年轮
lg = np.ones((16, 16, 3)) * np.array([0.86, 0.865, 0.875])
grain = np.convolve(r3.random(16), np.ones(2) / 2, mode='same')
for xx in range(16):
    lg[:, xx] *= 0.93 + 0.12 * grain[xx]
for xx in [3, 8, 12]:
    lg[r3.integers(0, 16, 6), xx] *= 0.86
save_rgba(np.clip(lg, 0, 1), np.ones((16, 16)), os.path.join(blk, 'sanctified_log.png'))
yy3, xx3 = np.mgrid[0:16, 0:16]
rr3 = np.maximum(np.abs(xx3 - 7.5), np.abs(yy3 - 7.5))
top = np.ones((16, 16, 3)) * np.array([0.90, 0.905, 0.915])
top[(rr3.astype(int) % 3) == 0] = np.array([0.80, 0.81, 0.83])
top[rr3 >= 7] = np.array([0.84, 0.845, 0.855])
save_rgba(top, np.ones((16, 16)), os.path.join(blk, 'sanctified_log_top.png'))

# 盐壳（干涸的湖床）：白色，灰色的龟裂纹
sl = speckle([0.940, 0.938, 0.925], [0.900, 0.898, 0.885], [0.970, 0.968, 0.960], seed=14)
pts3 = r3.uniform(0, 16, (5, 2))
best = np.full((16, 16), 99.0); second = np.full((16, 16), 99.0)
for (px3, py3) in pts3:
    for ox in (-16, 0, 16):
        for oy in (-16, 0, 16):
            d3 = np.hypot(xx3 + 0.5 - px3 - ox, yy3 + 0.5 - py3 - oy)
            second = np.where(d3 < best, best, np.minimum(second, d3)); best = np.minimum(best, d3)
crack3 = (second - best) < 0.9
sl[crack3] = np.array([0.79, 0.80, 0.82])
save_rgba(sl, np.ones((16, 16)), os.path.join(blk, 'sanctified_salt.png'))

print('ok')
