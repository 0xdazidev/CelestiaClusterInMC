# 方块风格的天钉（2026-11-22）：把精细模型体素化成"半格一块"的方块，贴图按 MC 的密度（每格 16 像素）重新采样、压成有限的调色板，
# 看起来像 MC 原版的生物 / 方块，而不是高精度模型。
#
#   blender -b --factory-startup -P tools/blender/voxelize_mc.py -- <mod/src/main/resources/assets/celestianail> [体素边长(格)=0.5] [--preview <目录>]
#
# 输入：models/entity/<name>.obj、textures/entity/<name>.png / _glow.png（export_mc.py 导出的精细版）、破损版的 6 级裂纹贴图
# 输出：models/entity/<name>_blocky.obj（四边形面）、textures/entity/<name>_blocky.png / _glow.png、celestia_nail_broken_blocky_crack_<i>.png
#
# 做法：
#   1. 体素中心离表面近（< 0.62 格体素）→ 实心（表面一层壳）；再从外面往里灌，灌不到的里面填实（柱身是实心的，冠部的杯口是空的）。
#      所有模型（完整版、破损版、碎片）用同一套网格（尖端对齐、轴线在体素中心），碎片放回原位时和破损版严丝合缝。
#   2. 露在外面的面按方向和层切片，贪心合并成大矩形（顶点少），每个矩形在贴图里占 (宽 × 16) × (高 × 16) 像素。
#   3. 每个像素：从面上往里一点的位置找最近的原表面，按原 UV 取颜色（原贴图先缩小 4 倍再取，等于在像素范围内取平均），
#      加一点 MC 式的颗粒噪点，再压到 k-means 调色板（外壳 14 色、晶体发光 5 色）。
import bpy, sys, os, json, math
import numpy as np
from mathutils import Vector
from mathutils.bvhtree import BVHTree
from mathutils.geometry import barycentric_transform

argv = sys.argv[sys.argv.index("--") + 1:]
ROOT = argv[0]
VW = float(argv[1]) if len(argv) > 1 and not argv[1].startswith("--") else 0.5
PREVIEW = argv[argv.index("--preview") + 1] if "--preview" in argv else None
S = 1.3                                  # NailScale.S：模型单位 × S = 格
V = VW / S                               # 体素边长（模型单位）
PX = max(2, round(16 * VW))              # 每个体素面多少像素（半格 = 8）
Y0 = -4.7574                             # 尖端（CelestiaNailRenderer.MODEL_Y_OFFSET），体素网格从这里往上数
MODEL_DIR = os.path.join(ROOT, "models", "entity")
TEX_DIR = os.path.join(ROOT, "textures", "entity")
rng = np.random.default_rng(20261122)

def log(*a): print("[voxel]", *a, flush=True)

# ---- 读 OBJ / 贴图 ----

def load_obj(path, offset=(0, 0, 0)):
    vs, vts, tris, tuvs = [], [], [], []
    for line in open(path):
        p = line.split()
        if not p: continue
        if p[0] == "v": vs.append((float(p[1]) + offset[0], float(p[2]) + offset[1], float(p[3]) + offset[2]))
        elif p[0] == "vt": vts.append((float(p[1]), float(p[2])))
        elif p[0] == "f":
            idx = [q.split("/") for q in p[1:4]]
            tris.append(tuple(int(a[0]) - 1 for a in idx))
            tuvs.append(tuple(int(a[1]) - 1 for a in idx))
    return vs, vts, tris, tuvs

def load_tex(path, down=4):
    img = bpy.data.images.load(path)
    img.colorspace_settings.name = "Non-Color"
    w, h = img.size
    a = np.empty(w * h * 4, np.float32)
    img.pixels.foreach_get(a)
    a = a.reshape(h, w, 4)                # 第 0 行在最下面（和 OBJ 的 vt 一样）
    bpy.data.images.remove(img)
    if down > 1 and w % down == 0 and h % down == 0:
        a = a.reshape(h // down, down, w // down, down, 4).mean(axis=(1, 3))
    return a

def save_png(path, arr):
    h, w = arr.shape[:2]
    img = bpy.data.images.new(os.path.basename(path), w, h, alpha=True)
    img.colorspace_settings.name = "Non-Color"
    img.pixels.foreach_set(np.ascontiguousarray(arr, dtype=np.float32).reshape(-1))
    img.filepath_raw = path
    img.file_format = "PNG"
    img.save()
    bpy.data.images.remove(img)

class Surface:
    def __init__(self, obj_path, offset=(0, 0, 0)):
        self.vs, self.vts, self.tris, self.tuvs = load_obj(obj_path, offset)
        self.bvh = BVHTree.FromPolygons([Vector(v) for v in self.vs], self.tris, epsilon=0.0)
        self.lo = np.min(np.array(self.vs), axis=0); self.hi = np.max(np.array(self.vs), axis=0)

    def nearest(self, p):
        return self.bvh.find_nearest(Vector(p))

    def uv_at(self, loc, fi):
        a, b, c = (Vector(self.vs[i]) for i in self.tris[fi])
        ua, ub, uc = (Vector((self.vts[i][0], self.vts[i][1], 0)) for i in self.tuvs[fi])
        uv = barycentric_transform(loc, a, b, c, ua, ub, uc)
        return uv.x % 1.0, uv.y % 1.0

def sample(tex, u, v):
    h, w = tex.shape[:2]
    return tex[min(h - 1, int(v * h)), min(w - 1, int(u * w))]

# ---- 体素化 ----

def corner(i, j, k):
    return (i * V - V / 2, Y0 + j * V, k * V - V / 2)

def voxelize(surf):
    i0 = int(math.floor(surf.lo[0] / V)) - 2; i1 = int(math.ceil(surf.hi[0] / V)) + 2
    j0 = max(-1, int(math.floor((surf.lo[1] - Y0) / V)) - 2); j1 = int(math.ceil((surf.hi[1] - Y0) / V)) + 2
    k0 = int(math.floor(surf.lo[2] / V)) - 2; k1 = int(math.ceil(surf.hi[2] / V)) + 2
    nx, ny, nz = i1 - i0 + 1, j1 - j0 + 1, k1 - k0 + 1
    occ = np.zeros((nx, ny, nz), bool)
    for a in range(nx):
        for b in range(ny):
            for c in range(nz):
                cx, cy, cz = corner(i0 + a, j0 + b, k0 + c)
                p = Vector((cx + V / 2, cy + V / 2, cz + V / 2))
                hit = surf.bvh.find_nearest(p, V)
                # 只看离表面多近（不看法线朝向：冠部弯角是单面的薄壳，按法线判"里面"会把两角之间整块填实）；
                # 0.62 格体素比"表面穿过这一格"稍宽一点，壳是连续的，下面从外面灌水时漏不进实心部分
                if hit[0] is not None and hit[3] < V * 0.62: occ[a, b, c] = True
    # 从外面灌：碰不到的空格是封在里面的空腔，填实
    outside = np.zeros_like(occ)
    stack = [(0, 0, 0)]
    outside[0, 0, 0] = True
    while stack:
        a, b, c = stack.pop()
        for da, db, dc in ((1, 0, 0), (-1, 0, 0), (0, 1, 0), (0, -1, 0), (0, 0, 1), (0, 0, -1)):
            x, y, z = a + da, b + db, c + dc
            if 0 <= x < nx and 0 <= y < ny and 0 <= z < nz and not occ[x, y, z] and not outside[x, y, z]:
                outside[x, y, z] = True
                stack.append((x, y, z))
    solid = ~outside
    # 去掉孤零零的一格（和谁都不挨着）
    pad = np.pad(solid, 1)
    nb = sum(np.roll(pad, s, ax)[1:-1, 1:-1, 1:-1] for ax in range(3) for s in (1, -1))
    solid &= nb > 0
    return solid, (i0, j0, k0)

# ---- 露在外面的面：按方向、层切片，贪心合并 ----

DIRS = [  # (法线轴, 正负, 面内的 u 轴, v 轴)
    (0, 1, 2, 1), (0, -1, 2, 1), (1, 1, 0, 2), (1, -1, 0, 2), (2, 1, 0, 1), (2, -1, 0, 1)]
MAX_RECT = 12

def greedy(mask):
    mask = mask.copy()
    out = []
    H, W = mask.shape
    for a in range(H):
        b = 0
        while b < W:
            if not mask[a, b]: b += 1; continue
            w = 1
            while b + w < W and mask[a, b + w] and w < MAX_RECT: w += 1
            h = 1
            while a + h < H and h < MAX_RECT and mask[a + h, b:b + w].all(): h += 1
            mask[a:a + h, b:b + w] = False
            out.append((a, b, h, w))
            b += w
    return out

def faces(solid):
    rects = []
    for n, sgn, ua, va in DIRS:
        pad = np.pad(solid, 1)
        nb = np.roll(pad, -sgn, n)[1:-1, 1:-1, 1:-1]
        exposed = solid & ~nb
        for s in range(solid.shape[n]):
            sl = np.take(exposed, s, axis=n)          # 剩下两轴按原顺序
            axes = [x for x in range(3) if x != n]
            # 让 sl 的行 = u 轴、列 = v 轴
            if axes != [ua, va]: sl = sl.T
            for (a, b, h, w) in greedy(sl):
                rects.append((n, sgn, ua, va, s, a, b, h, w))
    return rects

# ---- 贴图打包（按高度排的货架式）----

def pack(sizes, width):
    order = sorted(range(len(sizes)), key=lambda i: -sizes[i][1])
    pos = [None] * len(sizes)
    x = y = shelf = 0
    for i in order:
        w, h = sizes[i]
        if x + w > width: x = 0; y += shelf; shelf = 0
        pos[i] = (x, y)
        x += w; shelf = max(shelf, h)
    height = y + shelf
    return pos, 1 << max(6, int(math.ceil(math.log2(max(1, height)))))

# ---- 材质分类和 MC 式像素画 ----
# 原贴图分成几类：晶体（发光层亮）、金色饰线（R − B > 0.2）、石头（按亮度分亮 / 中 / 暗三档）。
# 分类在原贴图上按 5×5 像素的范围算占比（一个输出像素约等于 4 个原像素），细细的晶体线、金线也能连成至少一像素宽，不会断成虚线。
# 每一类用固定的几档颜色画，带 MC 式的成团颗粒，晶体边缘一圈深蓝、零星几个亮点（像紫水晶、海晶灯那样）。
CRYSTAL, GOLD, LIGHT, MID, DARK, NONE = range(6)
PAL = {
    LIGHT: [(0.87, 0.85, 0.80), (0.91, 0.89, 0.85), (0.82, 0.80, 0.75), (0.78, 0.76, 0.71)],
    MID: [(0.66, 0.64, 0.59), (0.71, 0.69, 0.64), (0.60, 0.58, 0.54), (0.56, 0.54, 0.50)],
    DARK: [(0.40, 0.39, 0.36), (0.45, 0.43, 0.40), (0.35, 0.34, 0.32), (0.31, 0.30, 0.28)],
    GOLD: [(0.80, 0.68, 0.39), (0.87, 0.77, 0.47), (0.72, 0.60, 0.33), (0.64, 0.52, 0.28)],
}
CRYSTAL_BASE = (0.0, 0.024, 0.055)                       # 颜色层（几乎全黑，颜色都在发光层里，和精细版一样）
GLOW_PAL = [(0.0, 0.455, 0.945), (0.18, 0.60, 1.0), (0.0, 0.36, 0.80), (0.0, 0.29, 0.68)]

def box(a, r):
    """r×r 的盒式求和（同尺寸，边缘按 0 补）。"""
    c = np.pad(a, ((r // 2 + 1, r // 2), (r // 2 + 1, r // 2))).cumsum(0).cumsum(1)
    return c[r:, r:] - c[:-r, r:] - c[r:, :-r] + c[:-r, :-r]

def class_maps(col, glow):
    G = glow[..., :3].max(-1) if glow is not None else np.zeros(col.shape[:2], np.float32)
    rgb = col[..., :3]
    cry = (G > 0.1).astype(np.float32)
    valid = ((rgb.max(-1) > 0.04) | (G > 0.1)).astype(np.float32)
    gold = (((rgb[..., 0] - rgb[..., 2]) > 0.2) & (G <= 0.1)).astype(np.float32)
    stone = valid * (1 - cry) * (1 - gold)
    lum = rgb.mean(-1)
    n = np.maximum(box(valid, 5), 1e-6)
    cf, gf = box(cry, 5) / n, box(gold, 5) / n
    lm = box(lum * stone, 5) / np.maximum(box(stone, 5), 1e-6)
    cls = np.full(col.shape[:2], NONE, np.int8)
    cls[lm >= 0.40] = MID
    cls[lm >= 0.64] = LIGHT
    cls[(lm < 0.40) & (box(stone, 5) > 0)] = DARK
    cls[gf >= 0.35] = GOLD
    cls[cf >= 0.25] = CRYSTAL
    cls[n < 0.5] = NONE
    return cls

def pick_shade(noise):
    """成团的颗粒噪点 → 调色板下标：0 底色占多数，1 亮、2 暗，3 更暗零星。"""
    return np.select([noise > 0.80, noise < 0.12, noise < 0.30], [1, 3, 2], 0)

def clumpy(h, w):
    n = rng.random((h + 2, w + 2))
    n = (n[1:-1, 1:-1] * 2 + n[:-2, 1:-1] + n[2:, 1:-1] + n[1:-1, :-2] + n[1:-1, 2:]) / 6     # 和邻居平均一下，颗粒连成小团
    n = (n - n.min()) / max(1e-6, n.max() - n.min())
    return n

def paint(cls_block):
    """一块面的分类 → (颜色, 发光) 两张 RGB。"""
    h, w = cls_block.shape
    color = np.zeros((h, w, 3), np.float32); glow = np.zeros((h, w, 3), np.float32)
    shade = pick_shade(clumpy(h, w))
    for c, pal in PAL.items():
        m = cls_block == c
        if m.any(): color[m] = np.array(pal, np.float32)[shade[m]]
    m = cls_block == CRYSTAL
    if m.any():
        color[m] = CRYSTAL_BASE
        pad = np.pad(m, 1, constant_values=True)
        edge = m & ~(pad[:-2, 1:-1] & pad[2:, 1:-1] & pad[1:-1, :-2] & pad[1:-1, 2:])
        g = np.zeros((h, w), np.int8)
        sp = rng.random((h, w))
        g[sp < 0.10] = 1                      # 零星亮点
        g[edge] = 2                           # 边缘一圈深一点
        g[edge & (sp < 0.25)] = 3
        glow[m] = np.array(GLOW_PAL, np.float32)[g[m]]
    # 没分到类（贴图空白处）就当亮石头
    m = cls_block == NONE
    if m.any(): color[m] = np.array(PAL[LIGHT], np.float32)[shade[m]]
    return color, glow

# ---- 一个模型 ----

def build(name, offset=(0, 0, 0), cracks=0):
    surf = Surface(os.path.join(MODEL_DIR, name + ".obj"), offset)
    col = load_tex(os.path.join(TEX_DIR, name + ".png"), down=1)
    glow_path = os.path.join(TEX_DIR, name + "_glow.png")
    glow = load_tex(glow_path, down=1) if os.path.exists(glow_path) else None
    cls_map = class_maps(col, glow)
    crack_tex = [load_tex(os.path.join(TEX_DIR, f"{name}_crack_{i}.png"), down=1) for i in range(cracks)]
    solid, (i0, j0, k0) = voxelize(surf)
    rects = faces(solid)
    log(name, "voxels", int(solid.sum()), "grid", solid.shape, "quads", len(rects))
    sizes = [(r[8] * PX, r[7] * PX) for r in rects]          # 像素宽 = 列数（v 轴）、高 = 行数（u 轴）
    AW = 1024 if len(rects) > 300 else 256
    pos, AH = pack(sizes, AW)
    atlas = np.zeros((AH, AW, 4), np.float32)
    gatlas = np.zeros((AH, AW, 4), np.float32) if glow is not None else None
    catlas = [np.zeros((AH, AW, 4), np.float32) for _ in range(cracks)]
    quads = []
    origin = np.array([i0, j0, k0])
    H, W = cls_map.shape
    for ri, (n, sgn, ua, va, s, a, b, h, w) in enumerate(rects):
        X0, Y0p = pos[ri]
        base = [0, 0, 0]
        base[n] = s + (1 if sgn > 0 else 0); base[ua] = a; base[va] = b
        def world(du, dv, inset=0.0):
            g = [float(x) for x in base]
            g[ua] += du; g[va] += dv
            g[n] -= sgn * inset
            return corner(origin[0] + g[0], origin[1] + g[1], origin[2] + g[2])
        corners = [(0, 0), (0, w), (h, w), (h, 0)]           # u 轴 = 贴图的 y、v 轴 = 贴图的 x
        uvs = [(X0 + dv * PX, Y0p + du * PX) for du, dv in corners]
        quads.append(([world(du, dv) for du, dv in corners], uvs, (n, sgn)))
        bh, bw = h * PX, w * PX
        cb = np.full((bh, bw), NONE, np.int8)
        crk = [np.zeros((bh, bw, 4), np.float32) for _ in range(cracks)]
        for py in range(bh):
            for pxx in range(bw):
                p = world((py + 0.5) / PX, (pxx + 0.5) / PX, 0.18)
                hit = surf.bvh.find_nearest(Vector(p))
                if hit[0] is None: continue
                u_, v_ = surf.uv_at(hit[0], hit[2])
                yy, xx = min(H - 1, int(v_ * H)), min(W - 1, int(u_ * W))
                cb[py, pxx] = cls_map[yy, xx]
                for ci in range(cracks):
                    ct = crack_tex[ci]
                    crk[ci][py, pxx] = ct[min(ct.shape[0] - 1, int(v_ * ct.shape[0])), min(ct.shape[1] - 1, int(u_ * ct.shape[1]))]
        color, gl = paint(cb)
        atlas[Y0p:Y0p + bh, X0:X0 + bw, :3] = color
        atlas[Y0p:Y0p + bh, X0:X0 + bw, 3] = 1
        if gatlas is not None:
            gatlas[Y0p:Y0p + bh, X0:X0 + bw, :3] = gl
            gatlas[Y0p:Y0p + bh, X0:X0 + bw, 3] = 1
        for ci in range(cracks):
            c = crk[ci]
            on = c[..., 3] > 0.35
            catlas[ci][Y0p:Y0p + bh, X0:X0 + bw, :3] = np.round(np.clip(c[..., :3], 0, 1) * 4) / 4
            catlas[ci][Y0p:Y0p + bh, X0:X0 + bw, 3] = on
    save_png(os.path.join(TEX_DIR, name + "_blocky.png"), atlas)
    if gatlas is not None: save_png(os.path.join(TEX_DIR, name + "_blocky_glow.png"), gatlas)
    for ci in range(cracks): save_png(os.path.join(TEX_DIR, f"{name}_blocky_crack_{ci}.png"), catlas[ci])
    # OBJ：四边形面，坐标减掉 offset（碎片按自己的中心存）
    normals = {(0, 1): (1, 0, 0), (0, -1): (-1, 0, 0), (1, 1): (0, 1, 0), (1, -1): (0, -1, 0), (2, 1): (0, 0, 1), (2, -1): (0, 0, -1)}
    nkeys = list(normals.keys())
    with open(os.path.join(MODEL_DIR, name + "_blocky.obj"), "w") as f:
        f.write(f"# blocky (voxel {VW} blocks, {PX} px per face) generated by tools/blender/voxelize_mc.py from {name}.obj\n")
        for k in nkeys: f.write("vn %d %d %d\n" % normals[k])
        vi = 1
        for cs, uvs, key in quads:
            p0, p1, p3 = (np.array(cs[0]), np.array(cs[1]), np.array(cs[3]))
            order = [0, 1, 2, 3] if np.dot(np.cross(p1 - p0, p3 - p0), normals[key]) > 0 else [0, 3, 2, 1]   # 逆时针朝外
            for o in order:
                x, y, z = cs[o]
                f.write(f"v {x - offset[0]:.5f} {y - offset[1]:.5f} {z - offset[2]:.5f}\n")
                f.write(f"vt {uvs[o][0] / AW:.6f} {uvs[o][1] / AH:.6f}\n")
            ni = nkeys.index(key) + 1
            f.write("f " + " ".join(f"{vi + t}/{vi + t}/{ni}" for t in range(4)) + "\n")
            vi += 4
    log(name, "atlas", AW, "x", AH)

ONLY = argv[argv.index("--only") + 1].split(",") if "--only" in argv else None
frag_info = json.load(open(os.path.join(ROOT, "fragments.json")))["fragments"]
if ONLY is None or "celestia_nail_complete" in ONLY:
    build("celestia_nail_complete")
if ONLY is None or "celestia_nail_broken" in ONLY:
    build("celestia_nail_broken", cracks=6)
if ONLY is not None and "celestia_nail_73" in ONLY:
    build("celestia_nail_73")
for fname, info in frag_info.items():
    if ONLY is None or fname in ONLY:
        h = info["home"]
        build(fname, offset=(h[0], h[1], h[2]))
log("done")
