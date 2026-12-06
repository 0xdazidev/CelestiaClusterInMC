# 天钉异象（十字光柱）贴图 + 地原胚质道具图标
# python3 -I make_anomaly_textures.py <assets/celestianail 目录>
#
# 特效贴图都是"亮度预乘进灰度、alpha 恒为 255"（原版 position_tex_color 着色器丢弃 alpha < 0.1 的像素，
# 淡的部分放在 alpha 里会被切出硬边），颜色和强度由顶点颜色给。
#   anomaly_star.png：空心四角星（只有轮廓亮，中心暗），竖向尖刺比横向长；anomaly_spark.png：横臂上的小 ✦ 星点
#   anomaly_beam.png：光带横截面（中间亮、两边高斯衰减），竖着拉长就是光柱，横着就是横臂 / 镜头光痕
# 地原胚质：道具图标 eitr.png（16×16），世界里的光球外壳 eitr_shell.png、紫色封印 eitr_seal.png。
import sys, os, math
import numpy as np
from PIL import Image

root = sys.argv[1]
fx = os.path.join(root, 'textures', 'fx'); item = os.path.join(root, 'textures', 'item')

def save_gray(a, path):
    a = np.clip(a, 0, 1)
    img = np.zeros(a.shape + (4,), np.uint8)
    img[..., :3] = np.round(a * 255).astype(np.uint8)[..., None]
    img[..., 3] = 255
    Image.fromarray(img, 'RGBA').save(path)

# 四角星（空心）：参考 7.1 夜间异象截图——只有星形的轮廓亮，中心是暗的（透出夜空），
# 尖刺内凹、越往尖端越细，轮廓外有一圈柔光，左上角多一团暖白的眩光。下尖刺最长（往下接光柱）。
N = 512
y, x = np.mgrid[0:N, 0:N]
u = (x - (N - 1) / 2) / (N / 2); v = (y - (N - 1) / 2) / (N / 2)
def spike(across, along, length, width, power):
    t = np.clip(np.abs(along) / length, 0, 1)
    hw = width * (1 - t) ** power + 1e-4
    return np.abs(across) - hw, t            # < 0 在尖刺里面
dv, tv = spike(u, v, 1.0, 0.20, 2.4)          # 竖向
dh, th = spike(v, u, 0.72, 0.17, 2.4)         # 横向
d = np.minimum(dv, dh)                        # 到星形边界的近似有向距离（里面为负）
t = np.where(dv < dh, tv, th)
rw = 0.011 + 0.018 * (1 - t) ** 1.3           # 轮廓线宽：靠近中心粗、尖端细
rim = np.exp(-(d / rw) ** 2) * (1 - t) ** 0.2
outside = np.where(d > 0, 0.30 * np.exp(-d / 0.07) * (1 - 0.6 * t), 0)
r = np.hypot(u, v)
flare = np.where(d > 0, 0.45 * np.exp(-(np.hypot(u + 0.12, v + 0.10) / 0.16) ** 2), 0)   # 左上角的眩光（只在星形外面）
inner = np.where(d < 0, 0.06 * np.exp(-(r / 0.25) ** 2), 0)                                 # 里面只留一点点
bloom = np.where(d > 0, 0.55 * np.exp(-(r / 0.20) ** 2) + 0.18 * np.exp(-(r / 0.45) ** 2), 0)  # 星形外面一圈白色泛光（里面不加，保持暗）
win = np.clip((1 - np.abs(u)) / 0.12, 0, 1) * np.clip((1 - np.abs(v)) / 0.12, 0, 1)            # 贴片边缘淡出到 0，不露方框
save_gray((rim + outside + flare + inner + bloom) * win, os.path.join(fx, 'anomaly_star.png'))

# 小星点（✦，实心）
M = 128
y2, x2 = np.mgrid[0:M, 0:M]
u2 = (x2 - (M - 1) / 2) / (M / 2); v2 = (y2 - (M - 1) / 2) / (M / 2)
a1, _ = spike(u2, v2, 1.0, 0.22, 2.0); a2, _ = spike(v2, u2, 0.8, 0.2, 2.0)
dd = np.minimum(a1, a2)
spark = np.clip(1 - dd / 0.03, 0, 1) * (dd < 0.03) + 0.35 * np.exp(-(np.hypot(u2, v2) / 0.25) ** 2)
save_gray(spark, os.path.join(fx, 'anomaly_spark.png'))

# 光带横截面
W, H = 64, 8
xx = (np.arange(W) - (W - 1) / 2) / (W / 2)
prof = np.exp(-(xx / 0.32) ** 2)
prof = np.clip((prof - prof.min()) / (1 - prof.min()), 0, 1)
save_gray(np.tile(prof, (H, 1)), os.path.join(fx, 'anomaly_beam.png'))

# 地原胚质（参考 7.1 过场动画「遗赠」0:51–0:58）：金白色光核，外面一层淡紫色半透明光球，缠着紫色 / 蓝色丝带（封印）；
# 封印散去后是一颗带透明外壳的金色光球。
# 世界里用的两张：eitr_shell（光球外壳：亮边 + 很淡的内部 + 放射状细纹）、eitr_seal（三条缠绕的旋涡丝带，中心空）。
K = 256
y3, x3 = np.mgrid[0:K, 0:K]
u3 = (x3 - (K - 1) / 2) / (K / 2); v3 = (y3 - (K - 1) / 2) / (K / 2)
r3 = np.hypot(u3, v3); ang = np.arctan2(v3, u3)
rays = 0.5 + 0.5 * np.cos(ang * 23 + 3 * np.sin(ang * 5))
shell = np.exp(-((r3 - 0.78) / 0.05) ** 2) * (0.75 + 0.25 * np.cos(ang - 2.3)) + np.where(r3 < 0.78, 0.10 + 0.10 * rays * r3, 0)
shell *= np.clip((0.95 - r3) / 0.1, 0, 1)
save_gray(shell, os.path.join(fx, 'eitr_shell.png'))
seal = np.zeros_like(r3)
rng2 = np.random.default_rng(712)
# 贴着球边缠绕的丝带：7 段弧线，半径 0.62–0.95，跨 80°–170°，两头渐细；沿弧线逐点画高斯点（没有 arctan 接缝）
for arc in range(7):
    a0 = rng2.uniform(0, 2 * np.pi); span = rng2.uniform(1.4, 3.0)
    rr0 = rng2.uniform(0.62, 0.92); drift = rng2.uniform(-0.12, 0.12)
    wmax = rng2.uniform(0.022, 0.045)
    for th in np.linspace(0, span, 500):
        f = th / span
        rr = rr0 + drift * f
        w = wmax * np.sin(np.pi * f) ** 0.6 + 0.006
        k = np.sin(np.pi * f) ** 0.5
        px, py = rr * np.cos(a0 + th), rr * np.sin(a0 + th)
        x0, x1 = int(max(0, (px - 4 * w + 1) * K / 2)), int(min(K, (px + 4 * w + 1) * K / 2 + 1))
        y0, y1 = int(max(0, (py - 4 * w + 1) * K / 2)), int(min(K, (py + 4 * w + 1) * K / 2 + 1))
        if x0 >= x1 or y0 >= y1: continue
        sub = np.exp(-((u3[y0:y1, x0:x1] - px) ** 2 + (v3[y0:y1, x0:x1] - py) ** 2) / (w * w))
        seal[y0:y1, x0:x1] = np.maximum(seal[y0:y1, x0:x1], sub * k)
seal += 0.22 * np.exp(-((r3 - 0.70) / 0.22) ** 2)          # 淡紫色的雾状球体
seal *= np.clip((0.98 - r3) / 0.08, 0, 1)
save_gray(seal, os.path.join(fx, 'eitr_seal.png'))

# 道具图标（16×16 像素画）：金色光球为主体，外面一层淡紫半透明壳，两道斜着的紫色丝带绕在球外（前半段亮、后半段被球挡住）
S = 16
icon = np.zeros((S, S, 4), float)
c = (S - 1) / 2
for j in range(S):
    for i in range(S):
        dd = math.hypot(i - c, j - c)
        if dd <= 1.6: icon[j, i] = (255, 255, 240, 255)
        elif dd <= 3.2: icon[j, i] = (255, 232, 150, 255)
        elif dd <= 4.7: icon[j, i] = (236, 178, 74, 255)
        elif dd <= 5.6: icon[j, i] = (214, 182, 240, 210)
        elif dd <= 6.4: icon[j, i] = (176, 140, 236, 130)
for tilt, col in ((0.55, (150, 76, 236)), (-0.75, (104, 96, 250))):
    for k in range(240):
        th = 2 * math.pi * k / 240
        ex, ey = 7.0 * math.cos(th), 2.6 * math.sin(th)          # 扁椭圆轨道，再转 tilt
        x = c + ex * math.cos(tilt) - ey * math.sin(tilt)
        y = c + ex * math.sin(tilt) + ey * math.cos(tilt)
        i, j = int(round(x)), int(round(y))
        if not (0 <= i < S and 0 <= j < S): continue
        front = math.sin(th) > -0.15
        if front: icon[j, i] = (*col, 255)
        elif icon[j, i, 3] < 200: icon[j, i] = (*col, 150)
for (i, j, col) in [(2, 2, (250, 240, 200, 230)), (13, 3, (210, 180, 255, 220)), (14, 13, (250, 230, 170, 220)), (1, 12, (200, 170, 255, 200))]:
    icon[j, i] = col
Image.fromarray(icon.astype(np.uint8), 'RGBA').save(os.path.join(item, 'eitr.png'))
Image.fromarray(icon.astype(np.uint8), 'RGBA').resize((256, 256), Image.NEAREST).save(os.path.join(os.path.dirname(os.path.abspath(__file__)), 'eitr_preview.png'))
print('ok')
