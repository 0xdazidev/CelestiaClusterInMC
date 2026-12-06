# 下落尾迹 + 命中冲击帧（照 PV 177.4–177.8 秒）
# python3 -I make_impact_textures.py <assets/celestianail 目录>
import sys, os, math, random
from PIL import Image, ImageDraw, ImageFilter

root = sys.argv[1]
fx = os.path.join(root, "textures", "fx"); os.makedirs(fx, exist_ok=True)
random.seed(177)

# 尾迹光带：横向（u）是宽度，纵向（v）从 0（尖端，最亮）到 1（尾巴，透明）
W, H = 128, 512
tr = Image.new("L", (W, H), 0); p = tr.load()
for y in range(H):
    fv = y / (H - 1)
    for x in range(W):
        fu = abs(x / (W - 1) - 0.5) * 2
        edge = max(0.0, 1 - fu) ** 1.6
        p[x, y] = int(255 * edge * (1 - fv) ** 1.3)
Image.merge("RGBA", (Image.new("L", (W, H), 255),) * 3 + (tr,)).save(os.path.join(fx, "trail.png"))

FW, FH = 1024, 512
cx, cy = FW / 2, FH / 2

def ragged_poly(cx, cy, rays, rmin, rmax, jitter):
    pts = []
    for i in range(rays):
        a = 2 * math.pi * i / rays + random.uniform(-jitter, jitter)
        r = random.uniform(rmin, rmax) if i % 2 == 0 else random.uniform(rmin * 0.35, rmin * 0.8)
        pts.append((cx + math.cos(a) * r, cy + math.sin(a) * r * 0.62))
    return pts

# 帧 1：黑底，从左下划向中心的白色彗星（锯齿边）
f1 = Image.new("RGB", (FW, FH), (0, 0, 0)); d = ImageDraw.Draw(f1)
for k in range(9):
    off = random.uniform(-40, 40)
    x0, y0 = -60 + random.uniform(0, 120), FH + 40 + off
    x1, y1 = cx + random.uniform(-30, 30), cy + random.uniform(-25, 25)
    w = random.uniform(10, 34)
    ang = math.atan2(y1 - y0, x1 - x0); nx, ny = -math.sin(ang), math.cos(ang)
    pts_l, pts_r = [], []
    for i in range(30):
        f = i / 29
        px, py = x0 + (x1 - x0) * f, y0 + (y1 - y0) * f
        ww = w * (0.25 + 0.75 * f) * random.uniform(0.6, 1.3)
        pts_l.append((px + nx * ww, py + ny * ww)); pts_r.append((px - nx * ww, py - ny * ww))
    d.polygon(pts_l + pts_r[::-1], fill=(255, 255, 255))
d.polygon(ragged_poly(cx, cy, 40, 80, 150, 0.06), fill=(255, 255, 255))
f1 = f1.filter(ImageFilter.GaussianBlur(0.8))
f1.save(os.path.join(fx, "impact_streak.png"))

# 帧 2：白底，中间炸开一团黑色锯齿爆裂，往外甩出黑色尖刺
f2 = Image.new("RGB", (FW, FH), (255, 255, 255)); d = ImageDraw.Draw(f2)
d.polygon(ragged_poly(cx, cy, 64, 120, 260, 0.04), fill=(0, 0, 0))
for _ in range(90):
    a = random.uniform(0, 2 * math.pi)
    r0, r1 = random.uniform(150, 260), random.uniform(320, 700)
    w = random.uniform(3, 16)
    nx, ny = -math.sin(a), math.cos(a)
    bx, by = cx + math.cos(a) * r0, cy + math.sin(a) * r0 * 0.62
    tx, ty = cx + math.cos(a) * r1, cy + math.sin(a) * r1 * 0.62
    d.polygon([(bx + nx * w, by + ny * w), (tx, ty), (bx - nx * w, by - ny * w)], fill=(0, 0, 0))
f2 = f2.filter(ImageFilter.GaussianBlur(0.8))
f2.save(os.path.join(fx, "impact_burst.png"))

# 帧 3：黑底白色十字星芒（直接用已有的 cross_star 贴在黑底上，两侧再拉长一点）
star = Image.open(os.path.join(fx, "cross_star.png")).convert("RGBA")
f3 = Image.new("RGB", (FW, FH), (0, 0, 0))
s = star.resize((int(FH * 1.25), int(FH * 1.05)))
f3.paste(s, (int(cx - s.width / 2), int(cy - s.height / 2)), s)
f3.save(os.path.join(fx, "impact_cross.png"))
print("impact textures written")

# 烟尘团：柔和的不规则团块（白色 + alpha，渲染时再染成灰褐色）
import numpy as np
S = 256
yy, xx = np.mgrid[0:S, 0:S] / (S - 1) * 2 - 1
r = np.sqrt(xx ** 2 + yy ** 2)
rs = np.random.default_rng(42)
noise = np.zeros((S, S))
for octave, amp in ((8, 0.5), (16, 0.3), (32, 0.2)):
    g = rs.random((octave + 1, octave + 1))
    gi = np.array(Image.fromarray((g * 255).astype(np.uint8)).resize((S, S), Image.BICUBIC)) / 255.0
    noise += amp * gi
blob = np.clip(1 - r / (0.75 + 0.25 * noise), 0, 1) ** 1.5 * (0.6 + 0.4 * noise)
a = Image.fromarray((np.clip(blob, 0, 1) * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(2))
Image.merge("RGBA", (Image.new("L", (S, S), 255),) * 3 + (a,)).save(os.path.join(fx, "smoke.png"))
print("smoke texture written")
