# 天钉完整版复原脚本
# blender -b --factory-startup -P build_complete.py -- <src.glb> <out.blend>
#   Broken  集合：原始解包网格（几何不动，只修晶体材质）
#   Complete集合：冠部 D4 对称重建 + 双角 + 晶体冠顶；柱身 D4 对称重建去裂纹；
#   底部（默认 crystal）：按 PV 保留原版晶体尖，石壳按原版底边轮廓收口；（ogive）石质流线尖锥 + 八面晶体尖
# blender -b --factory-startup -P build_complete.py -- <src.glb> <out.blend> [crystal|ogive]
import bpy, bmesh, sys, math
import numpy as np
from mathutils import Vector, Matrix

argv = sys.argv[sys.argv.index("--") + 1:]
SRC, OUT_BLEND = argv[0], argv[1]
TIP_STYLE = argv[2] if len(argv) > 2 else 'crystal'   # crystal：按 PV 的晶体尖 + 锯齿石壳边；ogive：石质流线尖锥

# ---------------- 参数 ----------------
Z_BAND_TOP = 26.466     # 箍环顶环（36 个顶点，每 10°）
OCT = (135.0, 180.0)    # 冠杯最完好的八分之一扇区（大水晶窗中线 → 角根中线）
Z_CUT = 1.2             # 底部切平高度（以上为完好柱身）
TIP_LEN = 7.0           # 尖锥长度（切平处到尖点）
TIP_CRYSTAL = 1.7       # 尖端晶体段长度（ogive 用）
LIP_SCALE = 0.85        # 石壳底边向内收的厚度（crystal 用，内缘贴住晶体尖）
ZB_CAP = 1.0            # 锯齿边最高不超过这个高度
Z_COL_SPLIT = 8.3       # 柱身分段：以上 D4 对称重建，以下按截面重新挤出
MAT_GOLD, MAT_CRYSTAL, MAT_ROCK, MAT_STONE = 0, 1, 2, 3

def log(*a): print("[build]", *a, flush=True)

# ---------------- 导入 ----------------
bpy.ops.wm.read_factory_settings(use_empty=True)
bpy.ops.import_scene.gltf(filepath=SRC)
scn = bpy.context.scene
src = [o for o in scn.objects if o.type == 'MESH'][0]
mw = src.matrix_world.copy(); src.parent = None; src.matrix_world = mw
for ob in [o for o in scn.objects if o.type == 'EMPTY']:
    bpy.data.objects.remove(ob)

col_b = bpy.data.collections.new("Broken"); scn.collection.children.link(col_b)
col_c = bpy.data.collections.new("Complete"); scn.collection.children.link(col_c)
for c in list(src.users_collection): c.objects.unlink(src)
col_b.objects.link(src)
src.name = src.data.name = "CelestiaNail_Broken"

# ---------------- 材质：晶体改成发光蓝 ----------------
def fix_crystal(mat):
    nt = mat.node_tree
    bsdf = next(n for n in nt.nodes if n.type == 'BSDF_PRINCIPLED')
    for l in list(bsdf.inputs['Base Color'].links): nt.links.remove(l)
    bsdf.inputs['Base Color'].default_value = (0.04, 0.30, 0.95, 1.0)
    bsdf.inputs['Emission Color'].default_value = (0.05, 0.42, 1.0, 1.0)
    bsdf.inputs['Emission Strength'].default_value = 0.7
    bsdf.inputs['Roughness'].default_value = 0.35
    mat.name = "CelestiaNail_Crystal"
fix_crystal(src.data.materials[MAT_CRYSTAL])
names = {MAT_GOLD: "CelestiaNail_GoldTrim", MAT_ROCK: "CelestiaNail_BrokenRock", MAT_STONE: "CelestiaNail_Stone"}
for i, n in names.items(): src.data.materials[i].name = n

# ---------------- 拆件 ----------------
work = src.copy(); work.data = src.data.copy(); col_c.objects.link(work)
work.name = "work"
bpy.context.view_layer.objects.active = work
for o in scn.objects: o.select_set(o == work)
bpy.ops.object.mode_set(mode='EDIT'); bpy.ops.mesh.select_all(action='SELECT')
bpy.ops.mesh.remove_doubles(threshold=0.0005)
bpy.ops.mesh.separate(type='LOOSE'); bpy.ops.object.mode_set(mode='OBJECT')
parts = [o for o in col_c.objects]
for ob in parts:
    n = len(ob.data.polygons)
    ob.name = {4768: "Column", 2112: "Upper", 512: "HornGold", 300: "HornStone", 119: "TipCrystal", 28: "Diamond", 16: "SmallOrn"}.get(n, "Part")
log("parts", sorted(o.name for o in col_c.objects))

def ang(co): return math.degrees(math.atan2(co.y, co.x)) % 360.0

# =====================================================================
# 1) 柱身：z≥Z_COL_SPLIT 段取完好的 [0°,45°] 八分之一扇区做 D4 对称重建（顺带去掉上段裂纹）；
#    z<Z_COL_SPLIT 段按柱身截面重新挤出（裂纹/破损全部在这一段），再接切线卵形尖锥 + 晶体尖
# =====================================================================
column = bpy.data.objects["Column"]
bm = bmesh.new(); bm.from_mesh(column.data)
uvl = bm.loops.layers.uv.active
coll = bm.loops.layers.color.get("Color") or bm.loops.layers.float_color.get("Color")

# 0) 记录原版石壳底边轮廓 z_b(θ)：每个角度上朝外石面的最低点（裂缝支线不影响最低点）
NBB = 720
zb = np.full(NBB, np.nan)
for f in bm.faces:
    if f.material_index != MAT_STONE: continue
    c = f.calc_center_median(); rc = math.hypot(c.x, c.y)
    if rc < 1.95 or c.z > 4.0: continue
    if (f.normal.x * c.x + f.normal.y * c.y) / rc < 0.5: continue
    for v in f.verts:
        i = int(ang(v.co) * 2) % NBB
        if np.isnan(zb[i]) or v.co.z < zb[i]: zb[i] = v.co.z
ok = ~np.isnan(zb)
zb = np.interp(np.arange(NBB), np.nonzero(ok)[0], zb[ok], period=NBB)
zb = np.min(np.stack([np.roll(zb, k) for k in range(-5, 6)]), axis=0)   # ±2.5° 滚动最低：填掉晶线凹槽处的空档
zb = np.minimum(zb, ZB_CAP)
def zb_at(th):
    x = th * 2.0; i0 = int(math.floor(x)) % NBB; f_ = x - math.floor(x)
    return zb[i0] * (1 - f_) + zb[(i0 + 1) % NBB] * f_
log("orig stone bottom z_b range", float(zb.min()), float(zb.max()))

# 1a) 横切并删掉下段
bmesh.ops.bisect_plane(bm, geom=bm.verts[:] + bm.edges[:] + bm.faces[:], dist=1e-5,
                       plane_co=(0, 0, Z_COL_SPLIT), plane_no=(0, 0, 1), clear_inner=True)
# 1b) 纵切 0° / 45° 两个面，保留 [0°,45°]
for a in (0.0, 45.0):
    t = math.radians(a)
    bmesh.ops.bisect_plane(bm, geom=bm.verts[:] + bm.edges[:] + bm.faces[:], dist=1e-6,
                           plane_co=(0, 0, 0), plane_no=(-math.sin(t), math.cos(t), 0))
def th_c(f):
    th = ang(f.calc_center_median())
    return th if th < 300 else th - 360
bmesh.ops.delete(bm, geom=[f for f in bm.faces if not (-1e-6 <= th_c(f) <= 45 + 1e-6)], context='FACES')
bmesh.ops.delete(bm, geom=[v for v in bm.verts if not v.link_faces], context='VERTS')
octf = list(bm.faces)
# 1c) 石材 u：0°→45° 精确对应 1/8 圈，便于整圈连续
def u_on_plane(a_deg):
    us = [l[uvl].uv[0] for f in octf if f.material_index == MAT_STONE for l in f.loops
          if abs(((ang(l.vert.co) - a_deg + 180) % 360) - 180) < 0.02 and math.hypot(l.vert.co.x, l.vert.co.y) > 1.9]
    return float(np.median(us))
U0, U45 = u_on_plane(0.0), u_on_plane(45.0)
k_u = 0.125 / (U45 - U0)
for f in octf:
    if f.material_index == MAT_STONE:
        for l in f.loops: l[uvl].uv[0] = U0 + (l[uvl].uv[0] - U0) * k_u
log("column octant faces", len(octf), "u0/u45", U0, U45)
# 1d) 镜像 + 旋转复制
d = bmesh.ops.duplicate(bm, geom=octf)
mf = [g for g in d['geom'] if isinstance(g, bmesh.types.BMFace)]
for v in [g for g in d['geom'] if isinstance(g, bmesh.types.BMVert)]: v.co.y = -v.co.y
bmesh.ops.reverse_faces(bm, faces=mf)
for f in mf:
    if f.material_index == MAT_STONE:
        for l in f.loops: l[uvl].uv[0] = 2 * U0 - l[uvl].uv[0]
quarter = octf + mf
for k in (1, 2, 3):
    d = bmesh.ops.duplicate(bm, geom=quarter)
    bmesh.ops.rotate(bm, verts=[g for g in d['geom'] if isinstance(g, bmesh.types.BMVert)],
                     cent=(0, 0, 0), matrix=Matrix.Rotation(math.radians(90 * k), 3, 'Z'))
    for f in [g for g in d['geom'] if isinstance(g, bmesh.types.BMFace)]:
        if f.material_index == MAT_STONE:
            for l in f.loops: l[uvl].uv[0] += 0.25 * k
bmesh.ops.remove_doubles(bm, verts=bm.verts[:], dist=2e-4)

# 1e) 底边环
bnd = [e for e in bm.edges if e.is_boundary and all(abs(v.co.z - Z_COL_SPLIT) < 1e-3 for v in e.verts)]
if TIP_STYLE == 'crystal':  # 加密底边环，好让锯齿边在平面上也能起伏
    groups = {}
    for e in bnd:
        a, b = e.verts
        n = int(abs(((ang(a.co) - ang(b.co)) + 180) % 360 - 180) / 1.0)
        if n >= 1: groups.setdefault(n, []).append(e)
    for n, es in groups.items():
        bmesh.ops.subdivide_edges(bm, edges=es, cuts=n, use_grid_fill=False)
    bnd = [e for e in bm.edges if e.is_boundary and all(abs(v.co.z - Z_COL_SPLIT) < 1e-3 for v in e.verts)]
adj = {}
for e in bnd:
    a, b = e.verts
    adj.setdefault(a, []).append((b, e)); adj.setdefault(b, []).append((a, e))
log("split boundary edges", len(bnd), "non-2-valent", sum(1 for v in adj if len(adj[v]) != 2))
start = min(adj, key=lambda v: ang(v.co))
loop = [start]; prev = None; cur = start
while True:
    nxts = [w for w, e in adj[cur] if w is not prev]
    if not nxts or nxts[0] is start: break
    loop.append(nxts[0]); prev, cur = cur, nxts[0]
log("loop verts", len(loop), "of", len(adj))
area = sum(loop[i].co.x * loop[(i + 1) % len(loop)].co.y - loop[(i + 1) % len(loop)].co.x * loop[i].co.y for i in range(len(loop)))
if area < 0: loop.reverse()
N = len(loop)
R0 = max(math.hypot(v.co.x, v.co.y) for v in loop)
rho = (R0 ** 2 + TIP_LEN ** 2) / (2 * R0)
def ogive(x):  # x: 到尖点的距离
    return math.sqrt(max(0.0, rho ** 2 - (TIP_LEN - x) ** 2)) + R0 - rho
edge_info = []
for i in range(N):
    a, b = loop[i], loop[(i + 1) % N]
    e = next(e for w, e in adj[a] if w is b)
    f = e.link_faces[0]
    la = next(l for l in f.loops if l.vert is a); lb = next(l for l in f.loops if l.vert is b)
    edge_info.append((f.material_index, la[uvl].uv.copy(), lb[uvl].uv.copy(),
                      tuple(la[coll]) if coll else None, tuple(lb[coll]) if coll else None))
rates = []
for f in bm.faces:
    if f.material_index != MAT_CRYSTAL: continue
    for l in f.loops:
        l2 = l.link_loop_next; dz = l2.vert.co.z - l.vert.co.z
        if abs(dz) > 0.5 and (l2.vert.co.xy - l.vert.co.xy).length < 0.05:
            rates.append((l2[uvl].uv[1] - l[uvl].uv[1]) / dz)
CR_RATE = float(np.median(rates)) if rates else 0.025
ST_RATE = 0.0556
log("uv rates stone/crystal", ST_RATE, CR_RATE, "R0", R0)

# 1f) 往下的各圈：每圈每个顶点的 (scale, z)
if TIP_STYLE == 'crystal':
    zbv = [zb_at(ang(v.co)) for v in loop]
    z_u = max(zbv) + 0.4
    ns = max(1, int(round((Z_COL_SPLIT - z_u) / 1.2)))
    ring_def = [[(1.0, Z_COL_SPLIT - (Z_COL_SPLIT - z_u) * k / ns)] * N for k in range(1, ns + 1)] + [[(1.0, z) for z in zbv]]
else:
    ring_def = []
    nstraight = max(1, int(round((Z_COL_SPLIT - Z_CUT) / 1.2)))
    for k in range(1, nstraight + 1):
        ring_def.append([(1.0, Z_COL_SPLIT - (Z_COL_SPLIT - Z_CUT) * k / nstraight)] * N)
    for x in list(np.linspace(TIP_LEN, TIP_CRYSTAL, 15))[1:]:
        ring_def.append([(ogive(x) / R0, Z_CUT - (TIP_LEN - x))] * N)
rings = [loop]; arcs = [[0.0] * N]; prev_def = [(1.0, Z_COL_SPLIT)] * N
for rd in ring_def:
    arcs.append([arcs[-1][i] + math.hypot((rd[i][0] - prev_def[i][0]) * R0, rd[i][1] - prev_def[i][1]) for i in range(N)])
    rings.append([bm.verts.new((v.co.x * rd[i][0], v.co.y * rd[i][0], rd[i][1])) for i, v in enumerate(loop)])
    prev_def = rd
new_faces = []
for k in range(1, len(rings)):
    A, B = rings[k - 1], rings[k]
    for i in range(N):
        j = (i + 1) % N
        f = bm.faces.new((A[i], B[i], B[j], A[j]))
        mi, uva, uvb, ca, cb = edge_info[i]
        f.material_index = mi; f.smooth = True
        rate = ST_RATE if mi == MAT_STONE else CR_RATE
        a0, a1, b0, b1 = arcs[k - 1][i] * rate, arcs[k][i] * rate, arcs[k - 1][j] * rate, arcs[k][j] * rate
        for l, uv in zip(f.loops, ((uva.x, uva.y - a0), (uva.x, uva.y - a1), (uvb.x, uvb.y - b1), (uvb.x, uvb.y - b0))):
            l[uvl].uv = uv
        if coll:
            for l, c in zip(f.loops, (ca, ca, cb, cb)): l[coll] = c
        new_faces.append(f)
for f in new_faces:
    f.normal_update(); c = f.calc_center_median()
    if f.normal.dot(Vector((c.x, c.y, 0))) < 0: f.normal_flip()
if TIP_STYLE == 'crystal':
    # 石壳底边加一圈向内的厚度面，内缘贴住原版晶体尖
    Bt = rings[-1]
    inner = [bm.verts.new((v.co.x * LIP_SCALE, v.co.y * LIP_SCALE, v.co.z)) for v in Bt]
    for i in range(N):
        j = (i + 1) % N
        f = bm.faces.new((Bt[i], Bt[j], inner[j], inner[i]))
        f.normal_update()
        if f.normal.z > 0: f.normal_flip()
        mi, uva, uvb, ca, cb = edge_info[i]
        f.material_index = mi; f.smooth = False
        rate = ST_RATE if mi == MAT_STONE else CR_RATE
        lip = (1 - LIP_SCALE) * R0 * rate
        ua = (uva.x, uva.y - arcs[-1][i] * rate); ub = (uvb.x, uvb.y - arcs[-1][j] * rate)
        uvmap = {Bt[i]: ua, Bt[j]: ub, inner[j]: (ub[0], ub[1] - lip), inner[i]: (ua[0], ua[1] - lip)}
        for l in f.loops:
            l[uvl].uv = uvmap[l.vert]
            if coll: l[coll] = ca

# 平坦法线贴图区域（晶体刻面用）
def flat_region(img):
    w, h = img.size
    px = np.array(img.pixels[:]).reshape(h, w, 4)
    dev = np.abs(px[:, :, 0] - 0.5) + np.abs(px[:, :, 1] - 0.5)
    B_ = 64; best = None
    for y in range(0, h - B_, B_ // 2):
        for x in range(0, w - B_, B_ // 2):
            dd = dev[y:y + B_, x:x + B_].max()
            if best is None or dd < best[0]: best = (dd, x, y)
    dd, x, y = best
    return ((x + B_ / 2) / w, (y + B_ / 2) / h, B_ / w * 0.45, dd)
nimg = next(n.image for n in src.data.materials[MAT_CRYSTAL].node_tree.nodes if n.type == 'TEX_IMAGE')
FU, FV, FS, FD = flat_region(nimg)
log("flat normal region", FU, FV, FS, "dev", FD)

def facet_fill(bm, loop_verts, M, phi0, ring_r, ring_z, apex_z, up):
    """有序环（俯视逆时针）→ M 边形环 → 尖点。up=True 法线朝上（冠顶），False 朝下（底尖）"""
    ring = [bm.verts.new((ring_r * math.cos(math.radians(phi0 + 360 * j / M)),
                          ring_r * math.sin(math.radians(phi0 + 360 * j / M)), ring_z)) for j in range(M)]
    apex = bm.verts.new((0, 0, apex_z))
    def sec(v): return int(round(((ang(v.co) - phi0) % 360) / (360 / M))) % M
    faces = []; n = len(loop_verts)
    for i in range(n):
        a, b = loop_verts[i], loop_verts[(i + 1) % n]
        ja, jb = sec(a), sec(b)
        faces.append(bm.faces.new((a, b, ring[ja])))
        if ja != jb: faces.append(bm.faces.new((b, ring[jb], ring[ja])))
    for j in range(M):
        faces.append(bm.faces.new((ring[j], ring[(j + 1) % M], apex)))
    zc = min(v.co.z for v in loop_verts) - 50 if up else max(v.co.z for v in loop_verts) + 50
    for f in faces:
        f.normal_update()
        if f.normal.dot(f.calc_center_median() - Vector((0, 0, zc))) < 0: f.normal_flip()
        f.material_index = MAT_CRYSTAL; f.smooth = False
        for l in f.loops:
            l[uvl].uv = (FU + l.vert.co.x / 3.0 * FS, FV + l.vert.co.y / 3.0 * FS)
            if coll: l[coll] = (1, 1, 1, 1)
    return faces

if TIP_STYLE == 'crystal':
    bm.to_mesh(column.data); bm.free()
    log("crystal tip: keep original TipCrystal; stone edge z", min(zbv), max(zbv))
else:
    tip_faces = facet_fill(bm, rings[-1], 8, 22.5, ogive(TIP_CRYSTAL * 0.45), Z_CUT - (TIP_LEN - TIP_CRYSTAL * 0.45), Z_CUT - TIP_LEN, up=False)
    bm.to_mesh(column.data); bm.free()
    log("tip apex z", Z_CUT - TIP_LEN)
    bpy.data.objects.remove(bpy.data.objects["TipCrystal"])
# =====================================================================
# 3) 冠部：去碎岩 → 取 [135°,180°] 扇区 → D4 对称 → 晶体冠顶
# =====================================================================
upper = bpy.data.objects["Upper"]
bm = bmesh.new(); bm.from_mesh(upper.data)
uvl = bm.loops.layers.uv.active
coll = bm.loops.layers.color.get("Color") or bm.loops.layers.float_color.get("Color")
bmesh.ops.delete(bm, geom=[f for f in bm.faces if f.material_index == MAT_ROCK], context='FACES')
for a in (0.0, 45.0, 90.0, 135.0):
    t = math.radians(a)
    bmesh.ops.bisect_plane(bm, geom=bm.verts[:] + bm.edges[:] + bm.faces[:], dist=1e-6,
                           plane_co=(0, 0, 0), plane_no=(-math.sin(t), math.cos(t), 0))
def is_cup(f): return min(v.co.z for v in f.verts) > Z_BAND_TOP - 1e-3
def in_oct(f):
    th = ang(f.calc_center_median())
    return OCT[0] - 1e-6 <= th <= OCT[1] + 1e-6
cup = [f for f in bm.faces if is_cup(f)]
bmesh.ops.delete(bm, geom=[f for f in cup if not in_oct(f)], context='FACES')
loose = [v for v in bm.verts if not v.link_faces]
bmesh.ops.delete(bm, geom=loose, context='VERTS')
octf = [f for f in bm.faces if is_cup(f)]
log("octant faces", len(octf))
# 镜像（y → -y）
d = bmesh.ops.duplicate(bm, geom=octf)
mf = [g for g in d['geom'] if isinstance(g, bmesh.types.BMFace)]
mv = [g for g in d['geom'] if isinstance(g, bmesh.types.BMVert)]
for v in mv: v.co.y = -v.co.y
bmesh.ops.reverse_faces(bm, faces=mf)
quarter = octf + mf
for k in (1, 2, 3):
    d = bmesh.ops.duplicate(bm, geom=quarter)
    vv = [g for g in d['geom'] if isinstance(g, bmesh.types.BMVert)]
    bmesh.ops.rotate(bm, verts=vv, cent=(0, 0, 0), matrix=Matrix.Rotation(math.radians(90 * k), 3, 'Z'))
bmesh.ops.remove_doubles(bm, verts=bm.verts[:], dist=2e-4)
# 冠口边界环
bnd = [e for e in bm.edges if e.is_boundary and min(v.co.z for v in e.verts) > 28.0]
adj = {}
for e in bnd:
    a, b = e.verts
    adj.setdefault(a, []).append(b); adj.setdefault(b, []).append(a)
bad = [v for v in adj if len(adj[v]) != 2]
log("rim boundary edges", len(bnd), "non-2-valent", len(bad))
start = min(adj, key=lambda v: ang(v.co)); rim = [start]; prev = None; cur = start
while True:
    nx = [w for w in adj[cur] if w is not prev]
    if not nx or nx[0] is start: break
    rim.append(nx[0]); prev, cur = cur, nx[0]
area = sum(rim[i].co.x * rim[(i + 1) % len(rim)].co.y - rim[(i + 1) % len(rim)].co.x * rim[i].co.y for i in range(len(rim)))
if area < 0: rim.reverse()
rz = [v.co.z for v in rim]; rr = [math.hypot(v.co.x, v.co.y) for v in rim]
log("rim verts", len(rim), "z", min(rz), max(rz), "r", min(rr), max(rr))
cap = facet_fill(bm, rim, 8, 0.0, 0.55 * min(rr), sum(rz) / len(rz) + 0.4, max(rz) + 0.95, up=True)
bm.to_mesh(upper.data); bm.free()

# 角：旋转 180° 复制到 +X 侧
for nm in ("HornGold", "HornStone", "HornStone.001"):
    o = bpy.data.objects[nm]
    c = o.copy(); c.data = o.data.copy(); col_c.objects.link(c)
    c.data.transform(Matrix.Rotation(math.pi, 4, 'Z'))
    c.name = nm.split('.')[0] + "_R"

# =====================================================================
# 4) 法线：改过的件清自定义法线，按角度平滑
# =====================================================================
for o in (column, upper):
    me = o.data
    if me.has_custom_normals:
        a = me.attributes.get("custom_normal")
        if a: me.attributes.remove(a)
    for p in me.polygons:
        if p.material_index != MAT_CRYSTAL or p.use_smooth: pass
    me.set_sharp_from_angle(angle=math.radians(20))

# 合并成单网格
objs = [o for o in col_c.objects if o.type == 'MESH']
bpy.ops.object.select_all(action='DESELECT')
for o in objs: o.select_set(True)
bpy.context.view_layer.objects.active = column
bpy.ops.object.join()
column.name = column.data.name = "CelestiaNail_Complete"
me = column.data
# 多边形面三角化（多于 4 边的面会让 glTF 导出时算不出切线）
bm = bmesh.new(); bm.from_mesh(me)
ng = [f for f in bm.faces if len(f.verts) > 4]
bmesh.ops.triangulate(bm, faces=ng, quad_method='BEAUTY', ngon_method='BEAUTY')
bm.to_mesh(me); bm.free()
log("triangulated ngons", len(ng))
xs_ = [v.co for v in me.vertices]
log("COMPLETE verts", len(me.vertices), "faces", len(me.polygons),
    "bbox", [round(min(c[i] for c in xs_), 3) for i in range(3)], [round(max(c[i] for c in xs_), 3) for i in range(3)])
xs_ = [v.co for v in src.data.vertices]
log("BROKEN verts", len(src.data.vertices), "bbox", [round(min(c[i] for c in xs_), 3) for i in range(3)], [round(max(c[i] for c in xs_), 3) for i in range(3)])
bpy.ops.wm.save_as_mainfile(filepath=OUT_BLEND)
log("saved", OUT_BLEND)
