# 《日月前事》石板：道具图标 + 阅读界面底图
# python3 -I make_slate_textures.py <assets/celestianail 目录> [预览输出目录]
#
# 参考：原神渊下宫的书都是石板（官方图标 Item_Enkanomiya_Book_Slate）——
#   灰蓝色的厚石板，斜着放，左下能看到厚度（更暗）；边角有崩口；正面一圈发淡金光的刻线，围成不规则的多边形，里面还有几道折线。
# 图标是 16×16 像素画（逐像素算，不缩图，免得糊）；界面底图 256×256，石板占左上 192×192（和原版书的位置、文字区一样：文字区 x 36..150，y 32..158）。
import sys, os, math, random
import numpy as np
from PIL import Image, ImageFilter

root = sys.argv[1]
preview = sys.argv[2] if len(sys.argv) > 2 else None
os.makedirs(os.path.join(root, 'textures', 'item'), exist_ok=True)
os.makedirs(os.path.join(root, 'textures', 'gui'), exist_ok=True)


def hexc(s):
    s = s.lstrip('#')
    return np.array([int(s[i:i + 2], 16) for i in (0, 2, 4)], float)


def in_poly(px, py, poly):
    """射线法：点是否在多边形里（poly 是 [(x, y), ...]）。"""
    inside = False
    n = len(poly)
    for i in range(n):
        x1, y1 = poly[i]; x2, y2 = poly[(i + 1) % n]
        if (y1 > py) != (y2 > py):
            xi = x1 + (py - y1) * (x2 - x1) / (y2 - y1)
            if px < xi: inside = not inside
    return inside


# ---------------- 道具图标 16×16 ----------------
CHIPS = ((10, 0), (11, 0), (4, 15), (14, 11), (3, 2), (12, 12))
def make_icon():
    N = 16
    # 正面：顺时针转约 18° 的矩形（左上高、右下低），厚度往左下露出来
    cx, cy, hw, hh, ang = 8.4, 7.3, 4.9, 6.0, math.radians(-16)
    ca, sa = math.cos(ang), math.sin(ang)

    def rect(ox=0.0, oy=0.0):
        pts = []
        for ux, uy in ((-hw, -hh), (hw, -hh), (hw, hh), (-hw, hh)):
            pts.append((cx + ux * ca - uy * sa + ox, cy + ux * sa + uy * ca + oy))
        return pts
    face = rect()
    side = rect(-1.1, 1.3)
    img = np.zeros((N, N, 4), np.uint8)
    kind = np.zeros((N, N), int)          # 0 空，1 侧面，2 正面
    for y in range(N):
        for x in range(N):
            p = (x + 0.5, y + 0.5)
            if in_poly(*p, face): kind[y, x] = 2
            elif in_poly(*p, side): kind[y, x] = 1
    # 崩口：几个角各啃掉一点
    for (x, y) in CHIPS:
        if 0 <= x < N and 0 <= y < N: kind[y, x] = 0
    # 去掉孤立的像素（只连着 0~1 个邻居的）
    for _ in range(2):
        for y in range(N):
            for x in range(N):
                if kind[y, x] and sum(1 for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1))
                                      if 0 <= x + dx < N and 0 <= y + dy < N and kind[y + dy, x + dx]) <= 1:
                    kind[y, x] = 0
    face_hi, face_mid, face_lo = hexc('c8cfdc'), hexc('a9b2c4'), hexc('8c95a9')
    side_c, side_lo = hexc('6c7488'), hexc('515869')
    outline = hexc('2e333f')
    rng = random.Random(7)
    for y in range(N):
        for x in range(N):
            k = kind[y, x]
            if k == 0: continue
            edge = any(not (0 <= x + dx < N and 0 <= y + dy < N) or kind[y + dy, x + dx] == 0 for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)))
            if edge:
                c = outline
            elif k == 1:
                c = side_lo if (y > 11 or x < 3) else side_c
            else:
                t = ((x - 3) + (y - 1)) / 22.0          # 左上亮、右下暗
                c = face_hi * (1 - t) + face_lo * t if t < 0.5 else face_mid * (1.5 - t) + face_lo * (t - 0.5)
                c = c + rng.uniform(-6, 6)
            img[y, x, :3] = np.clip(c, 0, 255); img[y, x, 3] = 255
    # 正面和侧面交界画一道暗线（看得出厚度）
    for y in range(N):
        for x in range(N):
            if kind[y, x] == 2 and img[y, x, 0] > 60 and any(0 <= x + dx < N and 0 <= y + dy < N and kind[y + dy, x + dx] == 1 for dx, dy in ((-1, 0), (0, 1), (-1, 1))):
                img[y, x, :3] = np.clip(hexc('7a8296'), 0, 255)
    # 金色刻线：不规则多边形 + 两道折线（参考图标里那一圈发光的线）
    gold, gold_hi = hexc('e8c96a'), hexc('fff1b5')
    loop = [(7, 4), (9, 3), (11, 5), (10, 7), (11, 9), (8, 11), (6, 9), (6, 6)]
    inner = [(7, 7), (8, 7), (9, 9)]

    def line(a, b):
        (x0, y0), (x1, y1) = a, b
        n = max(abs(x1 - x0), abs(y1 - y0))
        return [(round(x0 + (x1 - x0) * i / n), round(y0 + (y1 - y0) * i / n)) for i in range(n + 1)]
    pts = set()
    for i in range(len(loop)): pts.update(line(loop[i], loop[(i + 1) % len(loop)]))
    for i in range(len(inner) - 1): pts.update(line(inner[i], inner[i + 1]))
    for (x, y) in pts:
        if kind[y, x] == 2: img[y, x, :3] = gold
    for (x, y) in ((9, 3), (11, 9), (6, 9)):
        if kind[y, x] == 2: img[y, x, :3] = gold_hi
    return Image.fromarray(img, 'RGBA')


# ---------------- 阅读界面底图 256×256（石板在左上 192×192） ----------------
def value_noise(w, h, cell, seed):
    rs = np.random.RandomState(seed)
    gw, gh = w // cell + 2, h // cell + 2
    g = rs.rand(gh, gw)
    ys, xs = np.mgrid[0:h, 0:w]
    fx, fy = xs / cell, ys / cell
    x0, y0 = fx.astype(int), fy.astype(int)
    tx, ty = fx - x0, fy - y0
    tx, ty = tx * tx * (3 - 2 * tx), ty * ty * (3 - 2 * ty)
    a = g[y0, x0] * (1 - tx) + g[y0, x0 + 1] * tx
    b = g[y0 + 1, x0] * (1 - tx) + g[y0 + 1, x0 + 1] * tx
    return a * (1 - ty) + b * ty


def chipped_outline(x0, y0, x1, y1, seed):
    """石板外轮廓：矩形边上每隔几像素往里随机缩 0~2.5 像素，四角各一个大崩口。"""
    rng = random.Random(seed)
    pts = []
    def edge(ax, ay, bx, by, nx, ny):
        L = math.hypot(bx - ax, by - ay); n = int(L // 5)
        for i in range(n):
            t = i / n
            d = rng.uniform(0, 2.5)
            if rng.random() < 0.07: d += rng.uniform(2, 5)          # 偶尔一个小崩口
            pts.append((ax + (bx - ax) * t + nx * d, ay + (by - ay) * t + ny * d))
    edge(x0 + 9, y0, x1 - 6, y0, 0, 1)
    pts.append((x1 - 1, y0 + 7))                                   # 右上角崩口
    edge(x1, y0 + 9, x1, y1 - 12, -1, 0)
    pts.append((x1 - 9, y1 - 2)); pts.append((x1 - 14, y1))        # 右下角斜着崩掉一块
    edge(x1 - 16, y1, x0 + 5, y1, 0, -1)
    pts.append((x0 + 1, y1 - 5))
    edge(x0, y1 - 7, x0, y0 + 11, 1, 0)
    pts.append((x0 + 3, y0 + 4))                                   # 左上角崩口
    return pts


def make_gui():
    W = 256
    S = 192
    img = np.zeros((W, W, 4), float)
    face = chipped_outline(20, 5, 170, 180, 11)
    side = [(x + 4, y + 6) for (x, y) in face]                     # 厚度：往右下错开
    ys, xs = np.mgrid[0:S, 0:S]
    face_m = np.zeros((S, S), bool); side_m = np.zeros((S, S), bool)
    for y in range(S):
        for x in range(S):
            p = (x + 0.5, y + 0.5)
            face_m[y, x] = in_poly(*p, face)
            side_m[y, x] = in_poly(*p, side)
    side_m &= ~face_m
    n1 = value_noise(S, S, 24, 1); n2 = value_noise(S, S, 7, 2); n3 = np.random.RandomState(3).rand(S, S)
    # 正面：左上偏亮的灰蓝，右下偏暗；大块明暗 + 细纹 + 小麻点
    t = np.clip((xs + ys - 25) / 330.0, 0, 1)
    base = hexc('737c8f')[None, None, :] * (1 - t[..., None]) + hexc('5a6275')[None, None, :] * t[..., None]
    base += ((n1 - 0.5) * 14 + (n2 - 0.5) * 7)[..., None]
    base += np.where(n3 > 0.985, 10, 0)[..., None] - np.where(n3 < 0.012, 12, 0)[..., None]
    # 边缘倒角：离边缘 3 像素内，左上亮、右下暗
    fm = face_m.astype(float)
    def shift(a, dx, dy):
        out = np.zeros_like(a)
        out[max(dy, 0):S + min(dy, 0), max(dx, 0):S + min(dx, 0)] = a[max(-dy, 0):S + min(-dy, 0), max(-dx, 0):S + min(-dx, 0)]
        return out
    lit = np.zeros((S, S)); dark = np.zeros((S, S))
    for k in (1, 2, 3):
        w = 1.0 / k
        lit += w * (fm - shift(fm, k, k)).clip(0, 1)               # 左上边
        dark += w * (fm - shift(fm, -k, -k)).clip(0, 1)            # 右下边
    base += (lit * 26 - dark * 22)[..., None]
    # 几道细裂纹（随机游走）
    rng = random.Random(5)
    crack = np.zeros((S, S))
    for _ in range(5):
        x, y = rng.uniform(25, 165), rng.uniform(10, 175)
        a = rng.uniform(0, math.tau)
        for _ in range(rng.randint(12, 30)):
            a += rng.uniform(-0.6, 0.6); x += math.cos(a); y += math.sin(a)
            xi, yi = int(x), int(y)
            if 0 <= xi < S and 0 <= yi < S: crack[yi, xi] = 1
    base -= (crack * 16)[..., None]
    # 刻出来的边框：内缩 9 像素一圈暗槽，右下再贴一道亮边
    gx0, gy0, gx1, gy1 = 29, 13, 161, 172
    groove = np.zeros((S, S)); hl = np.zeros((S, S))
    for x in range(gx0, gx1 + 1):
        groove[gy0, x] = groove[gy1, x] = 1; hl[gy0 + 1, x] = hl[gy1 + 1, x] = 1
    for y in range(gy0, gy1 + 1):
        groove[y, gx0] = groove[y, gx1] = 1; hl[y, gx0 + 1] = hl[y, gx1 + 1] = 1
    hl *= (1 - groove)
    base = base * (1 - groove[..., None] * 0.38) + (hl * 18)[..., None]
    rgb = np.where(face_m[..., None], base, 0)
    # 侧面（厚度）
    sd = hexc('474e5e')[None, None, :] + ((n2 - 0.5) * 8)[..., None]
    rgb = np.where(side_m[..., None], sd, rgb)
    # 外轮廓描一圈深色
    shape = face_m | side_m
    sh = shape.astype(float)
    border = shape & ((shift(sh, 1, 0) == 0) | (shift(sh, -1, 0) == 0) | (shift(sh, 0, 1) == 0) | (shift(sh, 0, -1) == 0))
    rgb = np.where(border[..., None], hexc('262a34')[None, None, :], rgb)
    # 金色刻线：四角的折角 + 底部两个翻页按钮中间一个小的不规则多边形（参考图标），带一点柔光
    gold = np.zeros((S, S))
    def gl(a, b):
        (x0, y0), (x1, y1) = a, b
        n = int(max(abs(x1 - x0), abs(y1 - y0))) + 1
        for i in range(n + 1):
            x = round(x0 + (x1 - x0) * i / n); y = round(y0 + (y1 - y0) * i / n)
            if 0 <= x < S and 0 <= y < S: gold[y, x] = 1
    for (cx, cy, sx, sy) in ((gx0 + 3, gy0 + 3, 1, 1), (gx1 - 3, gy0 + 3, -1, 1), (gx0 + 3, gy1 - 3, 1, -1), (gx1 - 3, gy1 - 3, -1, -1)):
        gl((cx, cy), (cx + 10 * sx, cy)); gl((cx, cy), (cx, cy + 10 * sy)); gl((cx + 3 * sx, cy + 3 * sy), (cx + 6 * sx, cy + 3 * sy))
    mx, my = 95, 166
    motif = [(mx - 4, my - 6), (mx + 3, my - 6), (mx + 7, my - 2), (mx + 6, my + 3), (mx + 1, my + 6), (mx - 5, my + 5), (mx - 8, my)]
    for i in range(len(motif)): gl(motif[i], motif[(i + 1) % len(motif)])
    gl((mx - 3, my - 2), (mx + 2, my + 1)); gl((mx + 2, my + 1), (mx + 1, my + 4))
    glow = np.array(Image.fromarray((gold * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(2.2)), float) / 255
    gc = hexc('f0d27a')
    rgb = rgb + (glow * 0.55)[..., None] * (gc - rgb) * face_m[..., None]
    rgb = np.where((gold > 0)[..., None] & face_m[..., None], hexc('ffe9a6')[None, None, :], rgb)
    img[:S, :S, :3] = rgb
    img[:S, :S, 3] = np.where(shape, 255, 0)
    return Image.fromarray(np.clip(img, 0, 255).astype(np.uint8), 'RGBA')


icon = make_icon()
icon.save(os.path.join(root, 'textures', 'item', 'before_sun_and_moon.png'))
gui = make_gui()
gui.save(os.path.join(root, 'textures', 'gui', 'sun_moon_slate.png'))
if preview:
    icon.resize((256, 256), Image.NEAREST).save(os.path.join(preview, 'slate_icon_x16.png'))
    gui.crop((0, 0, 192, 192)).resize((576, 576), Image.NEAREST).save(os.path.join(preview, 'slate_gui_x3.png'))
print('ok')
