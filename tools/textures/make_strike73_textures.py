# 7.3 新打击模式专属特效贴图与 6 帧高反差冲击帧（修正加色贴图纯高亮 RGB + 升级积云涡质感）
# /opt/homebrew/bin/python3.14 tools/textures/make_strike73_textures.py mod/src/main/resources/assets/celestianail
import sys
import os
import math
import random
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

root = sys.argv[1]
fx = os.path.join(root, "textures", "fx")
os.makedirs(fx, exist_ok=True)
random.seed(73073)


def save_rgba(arr, name):
    arr = np.clip(arr, 0, 255).astype(np.uint8)
    Image.fromarray(arr, "RGBA").save(os.path.join(fx, name))


def fbm_grid(H, W, octaves=(4, 8, 16, 32), seed_base=100):
    acc = np.zeros((H, W), dtype=np.float32)
    amp_sum = 0.0
    for idx, freq in enumerate(octaves):
        amp = 0.5 ** idx
        g = np.random.default_rng(seed_base + idx).random((freq + 1, freq + 1), dtype=np.float32)
        gi = np.array(Image.fromarray((g * 255).astype(np.uint8)).resize((W, H), Image.BICUBIC), dtype=np.float32) / 255.0
        acc += amp * gi
        amp_sum += amp
    return acc / amp_sum


def hsv_to_rgb_vec(h, s, v):
    h = np.mod(h, 1.0) * 6.0
    i = np.floor(h).astype(np.int32)
    f = h - i
    p = v * (1.0 - s)
    q = v * (1.0 - f * s)
    t = v * (1.0 - (1.0 - f) * s)
    r = np.choose(i % 6, [v, q, p, p, t, v])
    g = np.choose(i % 6, [t, v, v, q, p, p])
    b = np.choose(i % 6, [p, p, t, v, v, q])
    return np.stack([r, g, b], axis=-1)


# 1. s73_corona.png (1024x1024 RGBA, 加色) - RGB 保持纯白金高亮，透明交由 Alpha 控制
N = 1024
C = N / 2.0
corona = Image.new("L", (N, N), 0)
dc = ImageDraw.Draw(corona)
for k in range(48):
    ang = 2 * math.pi * k / 48.0 + random.uniform(-0.012, 0.012)
    ca, sa = math.cos(ang), math.sin(ang)
    px, py = -sa, ca
    r0 = C * random.uniform(0.14, 0.19)
    r1 = C * (random.uniform(0.72, 0.96) if k % 2 == 0 else random.uniform(0.48, 0.72))
    bw = C * (0.015 if k % 2 == 0 else 0.009)
    pts = [
        (C + ca * r0 + px * bw, C + sa * r0 + py * bw),
        (C + ca * r1, C + sa * r1),
        (C + ca * r0 - px * bw, C + sa * r0 - py * bw),
    ]
    dc.polygon(pts, fill=240 if k % 2 == 0 else 175)
dc.polygon([(0, C), (C, C - 16), (N, C), (C, C + 16)], fill=215)
# 内环金色星环 + 三尖星环纹饰（还原 s_1128.jpg）
dc.ellipse([C - C * 0.25, C - C * 0.25, C + C * 0.25, C + C * 0.25], outline=235, width=10)
for tri_k in range(3):
    ta = -math.pi / 2 + 2 * math.pi * tri_k / 3.0
    tcx, tcy = C + math.cos(ta) * C * 0.28, C + math.sin(ta) * C * 0.28
    t_out = (C + math.cos(ta) * C * 0.44, C + math.sin(ta) * C * 0.44)
    p1 = (tcx + math.cos(ta + 1.9) * C * 0.11, tcy + math.sin(ta + 1.9) * C * 0.11)
    p2 = (tcx + math.cos(ta - 1.9) * C * 0.11, tcy + math.sin(ta - 1.9) * C * 0.11)
    dc.polygon([t_out, p1, (tcx, tcy), p2], outline=220, width=7)
corona = corona.filter(ImageFilter.GaussianBlur(1.4))
yy, xx = np.mgrid[0:N, 0:N]
rr = np.hypot(xx - C, yy - C) / C
core_a = np.clip(1.0 - rr / 0.34, 0, 1) ** 2.2
ring_a = np.exp(-((rr - 0.23) / 0.035) ** 2) * 0.80
alpha_c = np.clip(np.maximum(np.array(corona, dtype=np.float32) / 255.0, np.clip(core_a + ring_a, 0, 1)), 0, 1)
c_arr = np.zeros((N, N, 4), dtype=np.float32)
c_arr[..., 0] = 255.0
c_arr[..., 1] = 242.0 + 13.0 * core_a
c_arr[..., 2] = 185.0 + 70.0 * core_a
c_arr[..., 3] = 255.0 * alpha_c
save_rgba(c_arr, "s73_corona.png")

# 2. s73_spear.png (256x1024 RGBA, 加色) - RGB 保持满高亮白金+虹彩细边，alpha 平滑淡出
SW, SH = 256, 1024
sy, sx = np.mgrid[0:SH, 0:SW]
fv = sy / (SH - 1.0)
fu = (sx / (SW - 1.0) - 0.5) * 2.0
half_w = np.clip(0.06 + 0.72 * (fv ** 0.55), 0.04, 0.80)
norm_u = np.abs(fu) / half_w
core_v = np.clip(1.0 - norm_u / 0.30, 0, 1) ** 1.5
body_v = np.clip(1.0 - norm_u / 0.76, 0, 1) ** 1.7
edge_band = np.exp(-((norm_u - 0.80) / 0.13) ** 2)
fade_v = (1.0 - np.clip((fv - 0.62) / 0.38, 0, 1) ** 1.5) * np.clip(fv / 0.02, 0, 1)
spear = np.zeros((SH, SW, 4), dtype=np.float32)
# 亮色混合比例（不用 alpha 压暗 RGB）
w_edge = edge_band * (1.0 - core_v)
left_m = w_edge * (fu < 0)
right_m = w_edge * (fu >= 0)
spear[..., 0] = 255.0 * (1.0 - 0.25 * right_m)
spear[..., 1] = 245.0 - 110.0 * left_m - 25.0 * right_m
spear[..., 2] = 175.0 + 80.0 * core_v + 65.0 * right_m + 35.0 * left_m
spear[..., 3] = 255.0 * np.clip((core_v + body_v * 0.85 + edge_band * 0.55) * fade_v, 0, 1)
save_rgba(spear, "s73_spear.png")

# 3. s73_flare_h.png (1024x128 RGBA, 加色) - 纯高亮 RGB 分光横线 + 平滑 alpha
FW, FH = 1024, 128
fy, fx_ = np.mgrid[0:FH, 0:FW]
ux = (fx_ / (FW - 1.0) - 0.5) * 2.0
vy = (fy / (FH - 1.0) - 0.5) * 2.0
horiz_env = np.clip(1.0 - np.abs(ux), 0, 1) ** 1.3
line_core = np.exp(-((vy / 0.08) ** 2)) * horiz_env
line_soft = np.exp(-((vy / 0.34) ** 2)) * (np.clip(1.0 - np.abs(ux), 0, 1) ** 1.8)
center_spot = np.exp(-(ux ** 2 / 0.016 + vy ** 2 / 0.16))
r_disp = np.exp(-(((vy - 0.16) / 0.13) ** 2)) * horiz_env
b_disp = np.exp(-(((vy + 0.16) / 0.13) ** 2)) * horiz_env
flare = np.zeros((FH, FW, 4), dtype=np.float32)
# 纯净高亮 RGB：中心白金，上下沿分别偏红橙与青紫
flare[..., 0] = 255.0 * np.clip(0.55 + 0.45 * (line_core + center_spot + r_disp), 0, 1)
flare[..., 1] = 255.0 * np.clip(0.60 + 0.40 * (line_core + center_spot), 0, 1)
flare[..., 2] = 255.0 * np.clip(0.55 + 0.45 * (line_core + center_spot + b_disp), 0, 1)
flare[..., 3] = 255.0 * np.clip(line_core + center_spot + line_soft * 0.45 + (r_disp + b_disp) * 0.35, 0, 1)
save_rgba(flare, "s73_flare_h.png")

# 4. s73_cloud_vortex.png - 把遮光的立体云团烘焙成游戏里使用的纹理。
V = 1024
SIDE = 512
STEPS = 52
cloud_rng = np.random.default_rng(73074)

def cloud_noise_volume(horizontal, vertical):
    grids = cloud_rng.integers(0, 256, (vertical + 1, horizontal + 1, horizontal + 1), dtype=np.uint8)
    planes = np.stack([np.asarray(Image.fromarray(grid).resize((SIDE, SIDE), Image.Resampling.BICUBIC)) for grid in grids])
    z = np.linspace(0, vertical - 1e-4, STEPS, dtype=np.float32)
    zi = z.astype(np.int32)
    w = z - zi
    return (planes[zi] * (1.0 - w[:, None, None]) + planes[zi + 1] * w[:, None, None]).astype(np.float32) / 255.0

ys, xs = np.mgrid[0:SIDE, 0:SIDE].astype(np.float32)
x = 2 * xs / (SIDE - 1) - 1
y = 2 * ys / (SIDE - 1) - 1
r = np.hypot(x, y)
a = np.arctan2(y, x)
z = np.linspace(0.0, 1.0, STEPS, dtype=np.float32)
coarse = cloud_noise_volume(6, 4)
detail = cloud_noise_volume(16, 9)
fine = cloud_noise_volume(38, 18)
cloud_field = 0.64 * coarse + 0.25 * detail + 0.11 * fine
# The sky opening bends around irregular banks of clouds across the depth.
cavity = np.exp(-((r / (0.153 + 0.028 * np.sin(a * 3 + 0.8))) ** 3))
slab = (np.abs(z - 0.5) * 2.0) ** 3
threshold = 0.45 + 0.43 * cavity[None, :, :] + 0.26 * slab[:, None, None]
density = np.clip((cloud_field - threshold) * 7.5, 0.0, 1.0)

rgb = np.zeros((SIDE, SIDE, 3), dtype=np.float32)
transmission = np.ones_like(r)
# Sample towards the light across the cloud volume to shade the edges facing the opening.
light_steps = []
for fraction in (0.07, 0.15, 0.25, 0.36, 0.49, 0.63, 0.78):
    indices = (np.arange(SIDE) * (1.0 - fraction) + (SIDE - 1) * fraction / 2.0).astype(np.int32)
    light_steps.append((fraction, indices))
for i in range(STEPS):
    d = density[i]
    if not np.any(d > 0.01):
        continue
    shadow = np.zeros_like(r)
    for fraction, indices in light_steps:
        zi = int(i + fraction * (STEPS * 1.30 - i))
        if zi >= STEPS:
            break
        shadow += density[zi, indices[:, None], indices]
    diffuse = np.exp(-shadow * 0.66)
    light = diffuse * (0.06 + 0.94 * np.exp(-r * 2.45))
    wisps = 0.42 + 0.58 * detail[i]
    color = np.array([0.047, 0.044, 0.061], dtype=np.float32)
    color = color + (0.22 * wisps * (1.0 - d * 0.75))[..., None] * np.array([0.23, 0.20, 0.23], dtype=np.float32)
    color = color + (light * wisps)[..., None] * np.array([1.16, 0.92, 0.60], dtype=np.float32)
    opacity = 1.0 - np.exp(-d * 0.61)
    contribution = transmission * opacity
    rgb += contribution[..., None] * color
    transmission *= 1.0 - opacity
glow = np.exp(-((r / 0.245) ** 2))
background = np.array([0.032, 0.029, 0.047], dtype=np.float32) + glow[..., None] * np.array([0.42, 0.31, 0.17], dtype=np.float32)
rgb += background * transmission[..., None]
fringe = np.clip((1.0 - r) / 0.24, 0.0, 1.0)
texture = np.empty((SIDE,SIDE,4), dtype=np.uint8)
texture[..., :3] = np.clip(rgb * 255, 0, 255)
texture[..., 3] = 255.0 * fringe * fringe * (3 - 2 * fringe)
Image.fromarray(texture).resize((V, V), Image.Resampling.BICUBIC).save(os.path.join(fx, "s73_cloud_vortex.png"))

# Common coordinates for the other 1024×1024 textures.
vy, vx = np.mgrid[0:V, 0:V]
dx = (vx - V / 2.0) / (V / 2.0)
dy = (vy - V / 2.0) / (V / 2.0)
vr = np.hypot(dx, dy)
va = np.arctan2(dy, dx)

# 5. s73_rainbow_ring.png (1024x1024 RGBA, 加色)
n_ring = fbm_grid(V, V, (6, 12, 24, 48), seed_base=300)
rr_wob = vr + 0.055 * (n_ring - 0.5)
inner_white = np.exp(-((rr_wob - 0.74) / 0.045) ** 2)
mid_prism = np.exp(-((rr_wob - 0.66) / 0.11) ** 2)
hue_map = np.mod((va / (2 * math.pi)) * 2.0 + rr_wob * 2.2 + n_ring * 0.5, 1.0)
prism_rgb = hsv_to_rgb_vec(hue_map, np.full_like(hue_map, 0.82), np.ones_like(hue_map)) * 255.0
rb = np.zeros((V, V, 4), dtype=np.float32)
mix_w = np.clip(inner_white / np.maximum(inner_white + mid_prism, 1e-4), 0, 1)[..., None]
rb[..., :3] = prism_rgb * (1.0 - mix_w) + np.array([255, 246, 215], dtype=np.float32) * mix_w
rb[..., 3] = 255.0 * np.clip(inner_white + mid_prism * 0.80 * (0.45 + 0.7 * n_ring), 0, 1) * (vr < 0.98)
save_rgba(rb, "s73_rainbow_ring.png")

# 6. s73_astro_ring.png (1024x1024 RGBA, 加色) - 加粗亮芯 (10-14px) + 柔和金晕 + 更大四角星
ar_glow = Image.new("L", (V, V), 0)
dag = ImageDraw.Draw(ar_glow)
for rad, w, a in [(V * 0.43, 28, 125), (V * 0.39, 18, 95), (V * 0.46, 12, 75)]:
    dag.ellipse([V/2 - rad, V/2 - rad, V/2 + rad, V/2 + rad], outline=a, width=w)
ar_glow = ar_glow.filter(ImageFilter.GaussianBlur(5.0))
ar_core = Image.new("L", (V, V), 0)
dac = ImageDraw.Draw(ar_core)
for rad, w, a in [(V * 0.43, 12, 255), (V * 0.39, 7, 210), (V * 0.46, 4, 150)]:
    dac.ellipse([V/2 - rad, V/2 - rad, V/2 + rad, V/2 + rad], outline=a, width=w)
for k in range(16):
    ang = 2 * math.pi * k / 16.0
    rad = V * (0.43 if k % 2 == 0 else 0.39)
    sx0, sy0 = V/2 + math.cos(ang) * rad, V/2 + math.sin(ang) * rad
    sz = 26 if k % 4 == 0 else 12
    dac.polygon([(sx0, sy0 - sz), (sx0 + sz*0.26, sy0), (sx0, sy0 + sz), (sx0 - sz*0.26, sy0)], fill=255)
    dac.polygon([(sx0 - sz, sy0), (sx0, sy0 - sz*0.26), (sx0 + sz, sy0), (sx0, sy0 + sz*0.26)], fill=255)
ar_core = ar_core.filter(ImageFilter.GaussianBlur(0.8))
a_ring = np.maximum(np.array(ar_glow, dtype=np.float32), np.array(ar_core, dtype=np.float32))
ar_arr = np.zeros((V, V, 4), dtype=np.float32)
ar_arr[..., 0] = 255.0
ar_arr[..., 1] = 244.0
ar_arr[..., 2] = 200.0
ar_arr[..., 3] = a_ring
save_rgba(ar_arr, "s73_astro_ring.png")

# 7. s73_cracks.png (1024x1024 RGBA, 加色)
cr = Image.new("L", (V, V), 0)
dcr = ImageDraw.Draw(cr)
for branch in range(18):
    ang = 2 * math.pi * branch / 18.0 + random.uniform(-0.14, 0.14)
    x, y = V / 2.0, V / 2.0
    step = V * 0.045
    for seg in range(10):
        ang += random.uniform(-0.28, 0.28)
        nx, ny = x + math.cos(ang) * step, y + math.sin(ang) * step
        w = max(2, int(10 * (1.0 - seg / 11.0)))
        a = int(245 * (1.0 - seg / 10.5))
        dcr.line([(x, y), (nx, ny)], fill=a, width=w)
        if seg in (2, 4, 6) and random.random() < 0.7:
            bang = ang + random.choice([-1, 1]) * random.uniform(0.35, 0.75)
            bx, by = nx + math.cos(bang) * step * 1.4, ny + math.sin(bang) * step * 1.4
            dcr.line([(nx, ny), (bx, by)], fill=int(a * 0.75), width=max(1, w // 2))
        x, y = nx, ny
cr = cr.filter(ImageFilter.GaussianBlur(1.2))
cr_arr = np.zeros((V, V, 4), dtype=np.float32)
cr_arr[..., 0] = 255.0
cr_arr[..., 1] = 230.0
cr_arr[..., 2] = 140.0
cr_arr[..., 3] = np.array(cr, dtype=np.float32) * (np.clip(1.0 - vr / 0.96, 0, 1) ** 0.7)
save_rgba(cr_arr, "s73_cracks.png")

# 8. s73_pillar.png (128x512 RGBA, 加色) - 极锐利纤细核心光轴 + 轻薄柔光边，避免多柱叠加糊成死白块
PW, PH = 128, 512
py_, px_ = np.mgrid[0:PH, 0:PW]
pu = (px_ / (PW - 1.0) - 0.5) * 2.0
pv = py_ / (PH - 1.0)
p_core = np.exp(-(pu / 0.11) ** 2)
p_glow = np.exp(-(pu / 0.46) ** 2)
p_vert = (1.0 - pv ** 1.35) * np.clip(pv / 0.025, 0, 1) * (0.75 + 0.35 * np.exp(-((pv - 0.10) / 0.12) ** 2))
pil = np.zeros((PH, PW, 4), dtype=np.float32)
pil[..., 0] = 255.0
pil[..., 1] = 236.0 + 19.0 * p_core
pil[..., 2] = 175.0 + 80.0 * p_core
pil[..., 3] = 255.0 * np.clip((p_core * 0.92 + p_glow * 0.36) * p_vert, 0, 1)
save_rgba(pil, "s73_pillar.png")

# 主光柱保持宽亮芯，边缘收成暖金，末端逐渐淡出。
edge = np.clip((1.0 - np.abs(pu)) / 0.30, 0, 1)
edge = edge * edge * (3.0 - 2.0 * edge)
white = np.exp(-((pu / 0.66) ** 4))
core = np.empty_like(pil)
core[..., 0] = 255.0
core[..., 1] = 224.0 + 31.0 * white
core[..., 2] = 155.0 + 95.0 * white
core[..., 3] = 255.0 * np.clip(edge * p_vert, 0, 1)
save_rgba(core, "s73_pillar_core.png")

# 9. s73_aurora.png (512x512 RGBA, 加色) - 锐利竖向丝缕状焰带（金白为主 + 青紫红虹彩边缘，上尖下聚）
AW, AH = 512, 512
ay, ax = np.mgrid[0:AH, 0:AW]
au = (ax / (AW - 1.0) - 0.5) * 2.0
av = ay / (AH - 1.0)
# 下聚上尖火焰包络：顶部收窄，底部聚束
taper = 0.25 + 0.75 * np.sin(math.pi * np.clip(av, 0, 1)) ** 0.7
u_scaled = au / np.maximum(0.20, taper)
n_aur = fbm_grid(AH, AW, (4, 10, 20), seed_base=400)
# 纵向高频流丝（y 方向拉伸，做出竖向丝缕）
n_fibers = fbm_grid(AH, AW, (16, 32, 64), seed_base=460)
fibers = np.sin((u_scaled * 18.0 + n_aur * 3.5 + n_fibers * 2.2) * math.pi) * 0.5 + 0.5
fibers = fibers ** 1.6
core_band = np.exp(-((u_scaled / 0.34) ** 2))
edge_band = np.exp(-((np.abs(u_scaled) - 0.42) / 0.24) ** 2)
aur_hue = np.mod(0.08 + 0.65 * (au * 0.5 + 0.5) + 0.25 * n_aur + 0.15 * av, 1.0)
prism_rgb = hsv_to_rgb_vec(aur_hue, np.full_like(aur_hue, 0.85), np.ones_like(aur_hue)) * 255.0
aur_env = np.clip(1.0 - np.abs(u_scaled), 0, 1) ** 1.35 * (np.sin(math.pi * av) ** 0.9) * (1.0 - av * 0.35)
aur = np.zeros((AH, AW, 4), dtype=np.float32)
mix_gold = np.clip(core_band * 1.15, 0, 1)[..., None]
gold_rgb = np.array([255.0, 245.0, 205.0], dtype=np.float32)
aur[..., :3] = prism_rgb * (1.0 - mix_gold) + gold_rgb * mix_gold
aur[..., 3] = 255.0 * np.clip(aur_env * (0.28 + 0.85 * fibers + 0.45 * edge_band), 0, 1)
save_rgba(aur, "s73_aurora.png")

# 10. s73_blast_blade.png (256x512 RGBA) - 带手绘飞白/毛刺边缘的尖锐楔形冲击刃（RGB 纯白，渲染时着色）
BW, BH = 256, 512
by_, bx_ = np.mgrid[0:BH, 0:BW]
bu = (bx_ / (BW - 1.0) - 0.5) * 2.0
bv = by_ / (BH - 1.0)          # 0 = 底座根部（宽），1 = 尖端（锐）
wedge_w = 0.04 + 0.72 * ((1.0 - bv) ** 1.25)
n_brush = fbm_grid(BH, BW, (8, 20, 48), seed_base=520)
# 纵向拉伸毛刺，模拟动漫飞白笔触
streak_noise = fbm_grid(BH, BW, (4, 16, 40), seed_base=580)
dist_edge = np.abs(bu) / np.maximum(0.03, wedge_w)
feather = (n_brush - 0.5) * 0.34 + (streak_noise - 0.5) * 0.22
blade_mask = np.clip((1.05 - dist_edge + feather) / 0.16, 0, 1)
blade_mask *= np.clip(bv / 0.04, 0, 1) * np.clip((1.0 - bv) / 0.08, 0, 1)
blade = np.zeros((BH, BW, 4), dtype=np.float32)
blade[..., :3] = 255.0
blade[..., 3] = 255.0 * blade_mask
save_rgba(blade, "s73_blast_blade.png")

# 11. s73_triquetra.png - 单一外圆、三道相扣细弧与疏落光点。
TV = 1024
TC = TV / 2.0
tri_core = Image.new("L", (TV, TV), 0)
dtc = ImageDraw.Draw(tri_core)
radius = TV * 0.43
dtc.ellipse([TC - radius, TC - radius, TC + radius, TC + radius], outline=220, width=7)

offset = TV * 0.142
arc_radius = TV * 0.283
for k in range(3):
    angle = -math.pi / 2.0 + 2.0 * math.pi * k / 3.0
    cx = TC + math.cos(angle) * offset
    cy = TC + math.sin(angle) * offset
    box = [cx - arc_radius, cy - arc_radius, cx + arc_radius, cy + arc_radius]
    dtc.ellipse(box, outline=142, width=6)
    degrees = math.degrees(angle)
    dtc.arc(box, degrees - 72, degrees + 30, fill=245, width=8)

for _ in range(15):
    angle = random.uniform(0.0, 2.0 * math.pi)
    dot_radius = random.uniform(radius * 0.83, radius * 1.06)
    x = TC + math.cos(angle) * dot_radius
    y = TC + math.sin(angle) * dot_radius
    size = random.uniform(1.8, 4.6)
    dtc.ellipse([x - size, y - size, x + size, y + size], fill=225)

sharp = np.array(tri_core.filter(ImageFilter.GaussianBlur(0.7)), dtype=np.float32)
glow = np.array(tri_core.filter(ImageFilter.GaussianBlur(6.0)), dtype=np.float32)
tri_out = np.empty((TV, TV, 4), dtype=np.float32)
tri_out[..., :3] = [255.0, 245.0, 217.0]
tri_out[..., 3] = sharp + glow * 0.75
save_rgba(tri_out, "s73_triquetra.png")

print("7.3 FX textures written to", fx)
