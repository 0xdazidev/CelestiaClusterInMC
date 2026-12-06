# 生成特效贴图（加色混合用：白色 + alpha）和道具图标
# python3 -I make_fx_textures.py <assets/celestianail 目录>
import sys, os, math, random
from PIL import Image, ImageDraw, ImageFilter

root = sys.argv[1]
fx = os.path.join(root, "textures", "fx"); os.makedirs(fx, exist_ok=True)
item = os.path.join(root, "textures", "item"); os.makedirs(item, exist_ok=True)
random.seed(1550)
N = 1024
C = N / 2

def to_rgba(alpha_img, tint=(255, 255, 255)):
    out = Image.new("RGBA", alpha_img.size, tint + (0,))
    out.putalpha(alpha_img)
    return out

def jag_spike(draw, ang, length, base_w, teeth, jag):
    """一根带锯齿边的长刺：从中心往 ang 方向，两侧边缘随机锯齿"""
    ca, sa = math.cos(ang), math.sin(ang)
    px, py = -sa, ca
    left, right = [], []
    for i in range(teeth + 1):
        f = i / teeth
        w = base_w * (1 - f) ** 1.15
        d = length * f
        for side, lst in ((1, left), (-1, right)):
            o = w * (1 - random.uniform(0, jag) * (i % 2))
            lst.append((C + ca * d + side * px * o, C + sa * d + side * py * o))
    tip = (C + ca * length, C + sa * length)
    draw.polygon(left + [tip] + right[::-1], fill=255)

# 十字星芒：四根主刺（上下更长）+ 一圈细碎的放射小刺 + 中心光团
a = Image.new("L", (N, N), 0); d = ImageDraw.Draw(a)
for k, ang in enumerate((-math.pi / 2, math.pi / 2, 0, math.pi)):
    L = C * (0.98 if k < 2 else 0.9)
    jag_spike(d, ang + random.uniform(-0.015, 0.015), L, C * 0.075, 46, 0.55)
for _ in range(70):
    ang = random.uniform(0, 2 * math.pi)
    jag_spike(d, ang, C * random.uniform(0.12, 0.34), C * random.uniform(0.012, 0.03), 10, 0.6)
a = a.filter(ImageFilter.GaussianBlur(1.2))
glow = Image.new("L", (N, N), 0); g = glow.load()
for y in range(N):
    for x in range(N):
        r = math.hypot(x - C, y - C) / C
        g[x, y] = int(255 * max(0.0, 1 - r / 0.28) ** 1.6)
a = Image.composite(Image.new("L", (N, N), 255), a, glow)
to_rgba(a).save(os.path.join(fx, "cross_star.png"))

# 柔光团
M = 256; cm = M / 2
gl = Image.new("L", (M, M), 0); p = gl.load()
for y in range(M):
    for x in range(M):
        r = math.hypot(x - cm, y - cm) / cm
        p[x, y] = int(255 * max(0.0, 1 - r) ** 2.2)
to_rgba(gl).save(os.path.join(fx, "glow.png"))

# 光环：细亮环 + 柔和外晕
h = Image.new("L", (N, N), 0); q = h.load()
for y in range(N):
    for x in range(N):
        r = math.hypot(x - C, y - C) / C
        core = math.exp(-((r - 0.86) / 0.012) ** 2)
        soft = 0.35 * math.exp(-((r - 0.86) / 0.06) ** 2)
        q[x, y] = int(255 * min(1.0, core + soft))
to_rgba(h).save(os.path.join(fx, "halo.png"))

# 放射光芒：很多根细线，长短不一
ry = Image.new("L", (N, N), 0); dr = ImageDraw.Draw(ry)
for _ in range(160):
    ang = random.uniform(0, 2 * math.pi)
    L = C * random.uniform(0.35, 0.98)
    w = random.choice((1, 1, 2, 2, 3))
    v = random.randint(70, 200)
    dr.line([(C, C), (C + math.cos(ang) * L, C + math.sin(ang) * L)], fill=v, width=w)
ry = ry.filter(ImageFilter.GaussianBlur(1.5))
mask = Image.new("L", (N, N), 0); mp = mask.load()
for y in range(N):
    for x in range(N):
        r = math.hypot(x - C, y - C) / C
        mp[x, y] = int(255 * max(0.0, 1 - r) ** 0.8)
ry = Image.composite(ry, Image.new("L", (N, N), 0), mask)
to_rgba(ry).save(os.path.join(fx, "rays.png"))

# 道具图标 16x16：金色冠、石质柱身、蓝色晶体尖，斜放
ic = Image.new("RGBA", (16, 16), (0, 0, 0, 0)); ip = ic.load()
GOLD, GOLD_D, STONE, STONE_D, CRY, CRY_L = (226, 190, 92), (150, 112, 40), (196, 190, 178), (128, 122, 112), (40, 150, 255), (150, 220, 255)
pts = [(12, 2, GOLD), (13, 2, GOLD), (11, 3, GOLD_D), (12, 3, GOLD), (13, 3, GOLD), (14, 3, GOLD_D), (11, 4, GOLD), (12, 4, CRY_L), (13, 4, GOLD)]
for i in range(8):
    x, y = 11 - i, 5 + i
    pts += [(x, y, STONE), (x + 1, y, STONE_D if i % 3 else CRY)]
pts += [(3, 13, CRY), (2, 14, CRY_L), (3, 14, CRY), (2, 15, CRY_L)]
for x, y, c in pts:
    if 0 <= x < 16 and 0 <= y < 16: ip[x, y] = c + (255,)
ic.save(os.path.join(item, "nail_caller.png"))
print("textures written to", fx, "and", item)
