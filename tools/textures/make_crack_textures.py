# 天钉异象的裂纹 / 墙皮剥落贴图（参考 7.1 过场动画「遗赠」1:04–1:16：地原胚质没入后，天钉表面裂纹越来越多，外面的白色墙皮一块块剥落）
# 用户要求：只让外面的白色墙皮脱落，里面不露出新的青色；而且天钉本身就是白色石头镶蓝色晶体，不是刷了一层白漆——
# 掉了一块之后里面还是白色，只靠断口一圈阴影和更粗糙的颗粒看出"掉了"。裂缝是暗线，没有发光。
# python3 -I make_crack_textures.py <assets/celestianail 目录> [stages=6] [size=1024]
#
# 裂纹在三维空间里生成，再烘进破损版的 UV：贴图接缝两边的裂纹是连续的。
#   1. 在模型表面按面积随机撒 ~170 个种子点，表面上每一点找最近和第二近的种子，两者距离差很小的地方就是"细胞边界"
#      （三维 Voronoi 边）；位置先加一层噪声扰动，边界就成了弯折的裂缝。只保留一部分边界（按种子对的哈希），像裂纹网而不是蜂窝。
#   2. 每段裂纹有一个出现时间：离腰部（模型 y = 13 m，地原胚质没入的高度）越远越晚，加一点随机。按时间分成 N 个阶段，
#      每个阶段一张贴图，只含这一阶段新出现的裂纹（互不重叠），游戏里前面的阶段全画、当前阶段按进度淡入。
#   3. 一部分细胞（约两成）整块剥落：只在白色墙皮上（原贴图里浅色、低饱和的地方），金饰和晶体不剥；剥落区边缘留一圈裂缝。
#   4. 贴图 RGBA：RGB = 要画上去的颜色（裂缝是黑色，剥落区是原来的白色加粗糙颗粒、边缘一圈断口阴影），A = 覆盖度；
#      游戏里用半透明层、按外壳的光照画。
#   晶体部分（发光贴图有亮度的地方）不画裂纹。
import sys, os, math
import numpy as np
from PIL import Image

root = sys.argv[1]
N_ST = int(sys.argv[2]) if len(sys.argv) > 2 else 6
SIZE = int(sys.argv[3]) if len(sys.argv) > 3 else 1024
name = 'celestia_nail_broken'
obj = os.path.join(root, 'models', 'entity', name + '.obj')
glow = np.asarray(Image.open(os.path.join(root, 'textures', 'entity', name + '_glow.png')).convert('RGB').resize((SIZE, SIZE), Image.BILINEAR)).astype(float).max(2) / 255

v, vt, tris = [], [], []
for line in open(obj):
    p = line.split()
    if not p: continue
    if p[0] == 'v': v.append([float(x) for x in p[1:4]])
    elif p[0] == 'vt': vt.append([float(x) for x in p[1:3]])
    elif p[0] == 'f': tris.append([tuple(int(i) - 1 for i in q.split('/')[:2]) for q in p[1:4]])
v = np.array(v); vt = np.array(vt)
print(len(tris), 'tris')

# 1. 每个贴图像素的三维位置（在 UV 空间里光栅化三角形，重心坐标插值）
pos = np.full((SIZE, SIZE, 3), np.nan, np.float32)
for t in tris:
    P = v[[a for a, _ in t]]
    U = vt[[b for _, b in t]] * [SIZE, SIZE]
    U[:, 1] = SIZE - U[:, 1]                         # 贴图的行从上往下（和 ObjMesh 里的 1 - v 一致）
    x0, y0 = np.floor(U.min(0)).astype(int); x1, y1 = np.ceil(U.max(0)).astype(int)
    x0, y0 = max(x0, 0), max(y0, 0); x1, y1 = min(x1, SIZE - 1), min(y1, SIZE - 1)
    if x1 < x0 or y1 < y0: continue
    gx, gy = np.meshgrid(np.arange(x0, x1 + 1) + 0.5, np.arange(y0, y1 + 1) + 0.5)
    a, b, c = U
    den = (b[1] - c[1]) * (a[0] - c[0]) + (c[0] - b[0]) * (a[1] - c[1])
    if abs(den) < 1e-9: continue
    l1 = ((b[1] - c[1]) * (gx - c[0]) + (c[0] - b[0]) * (gy - c[1])) / den
    l2 = ((c[1] - a[1]) * (gx - c[0]) + (a[0] - c[0]) * (gy - c[1])) / den
    l3 = 1 - l1 - l2
    m = (l1 >= -0.02) & (l2 >= -0.02) & (l3 >= -0.02)
    if not m.any(): continue
    q = l1[..., None] * P[0] + l2[..., None] * P[1] + l3[..., None] * P[2]
    sub = pos[y0:y1 + 1, x0:x1 + 1]
    sub[m] = q[m]
valid = ~np.isnan(pos[..., 0])
print('covered texels', valid.sum())

# 2. 种子点：按三角形面积随机撒在表面上
rng = np.random.default_rng(1550)
P3 = v[np.array([[a for a, _ in t] for t in tris])]
area = 0.5 * np.linalg.norm(np.cross(P3[:, 1] - P3[:, 0], P3[:, 2] - P3[:, 0]), axis=1)
NS = 170
idx = rng.choice(len(tris), NS, p=area / area.sum())
r1, r2 = rng.random(NS), rng.random(NS)
s1 = np.sqrt(r1)
seeds = (1 - s1)[:, None] * P3[idx, 0] + (s1 * (1 - r2))[:, None] * P3[idx, 1] + (s1 * r2)[:, None] * P3[idx, 2]

def noise3(p, freq, seed):
    """便宜的三维值噪声：几组随机方向的正弦叠加。"""
    g = np.random.default_rng(seed)
    out = np.zeros(p.shape[:-1], np.float32)
    for _ in range(6):
        d = g.normal(size=3); d /= np.linalg.norm(d)
        out += np.sin((p @ d) * freq * g.uniform(0.7, 1.4) + g.uniform(0, 6.28)).astype(np.float32)
    return out / 6

P = pos[valid]
Pw = P + 0.35 * np.stack([noise3(P, 1.3, 1), noise3(P, 1.3, 2), noise3(P, 1.3, 3)], -1) \
       + 0.10 * np.stack([noise3(P, 5.0, 4), noise3(P, 5.0, 5), noise3(P, 5.0, 6)], -1)
d1 = np.full(len(P), np.inf, np.float32); d2 = np.full(len(P), np.inf, np.float32)
i1 = np.zeros(len(P), int); i2 = np.zeros(len(P), int)
for k, sd in enumerate(seeds):
    d = np.linalg.norm(Pw - sd, axis=1).astype(np.float32)
    closer = d < d1
    second = (~closer) & (d < d2)
    d2 = np.where(closer, d1, np.where(second, d, d2)); i2 = np.where(closer, i1, np.where(second, k, i2))
    d1 = np.where(closer, d, d1); i1 = np.where(closer, k, i1)
edge = (d2 - d1) / 2                                  # 到细胞边界的距离（米）
lo, hi = np.minimum(i1, i2), np.maximum(i1, i2)
h = ((lo * 73856093) ^ (hi * 19349663)) % 1000 / 1000.0
keep = h < 0.62                                       # 只留六成边界
# 出现时间：离腰部越远越晚，加随机；0–1
y0m = 13.0
reveal = np.clip(np.abs(P[:, 1] - y0m) / 20.0 * 0.85 + 0.15 * h, 0, 0.999)
stage = (reveal * N_ST).astype(int)

core_w = 0.04                                         # 裂缝暗芯半宽（米）
width_var = 0.7 + 0.6 * ((lo * 31 + hi * 17) % 7) / 6.0  # 每段裂纹粗细不同
dark = np.clip(1 - edge / (core_w * width_var), 0, 1) ** 0.7 * keep
cryst = glow[valid] > 0.12
dark[cryst] = 0

# 墙皮剥落：选两成细胞，细胞里离边界 6 cm 以外的部分剥掉（边界用噪声扰动过，形状不规则）；只剥白色墙皮
base_img = np.asarray(Image.open(os.path.join(root, 'textures', 'entity', name + '.png')).convert('RGB').resize((SIZE, SIZE), Image.BILINEAR)).astype(float) / 255
bv = base_img[valid]
mx, mn = bv.max(1), bv.min(1)
plaster = (mx > 0.55) & ((mx - mn) / np.maximum(mx, 1e-3) < 0.25) & ~cryst
cell_h = (i1 * 2654435761 % 1000) / 1000.0
peel_cell = cell_h < 0.22
peel = peel_cell & plaster & (edge > 0.06)
# 剥落区的出现时间跟着那个细胞的种子高度走（和裂纹一起往上下扩散）
seed_reveal = np.clip(np.abs(seeds[i1][:, 1] - y0m) / 20.0 * 0.85 + 0.15 * cell_h, 0, 0.999)
peel_stage = (seed_reveal * N_ST).astype(int)
grain = noise3(P, 9.0, 11) * 0.5 + noise3(P, 23.0, 12) * 0.5
fine = noise3(P, 61.0, 13)
# 断面还是白色石头：用原来的颜色（去掉表面的花纹起伏，取局部平均的白），加一点粗糙颗粒，新鲜断面略微更亮
white = np.clip(np.array([0.86, 0.83, 0.78])[None, :] * (0.97 + 0.05 * grain[:, None] + 0.04 * fine[:, None]) + 0.02, 0, 1)
# 断口：靠近剥落区边缘的一圈阴影（墙皮厚度投下的影子），越靠边越暗
rim_w = 0.08
shade = np.clip((edge - 0.06) / rim_w, 0, 1) ** 0.6                                 # 剥落区从离细胞边界 6 cm 处开始：边缘 0 → 里面 1
under = white * (0.72 + 0.28 * shade[:, None])

out_dir = os.path.join(root, 'textures', 'entity')
for st in range(N_ST):
    img = np.zeros((SIZE, SIZE, 4), np.float32)
    mc = (stage == st) & (dark > 0.02)
    mp = peel & (peel_stage == st)
    col = np.zeros((len(P), 4), np.float32)
    col[mc, 3] = dark[mc] * 0.9                                   # 裂缝：黑色
    col[mp, :3] = under[mp]; col[mp, 3] = 1.0                    # 剥落：白色断面 + 断口阴影
    img[valid] = col
    for _ in range(3):
        sh = [np.roll(img, sft, axis) for axis in (0, 1) for sft in (1, -1)]
        img = np.maximum(img, np.max(sh, axis=0) * (~valid)[..., None])
    Image.fromarray(np.round(np.clip(img, 0, 1) * 255).astype(np.uint8), 'RGBA').save(os.path.join(out_dir, f'{name}_crack_{st}.png'))
    print('stage', st, 'crack texels', int(mc.sum()), 'peeled texels', int(mp.sum()))
