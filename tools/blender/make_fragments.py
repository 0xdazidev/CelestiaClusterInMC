# 碎片生成：天钉碎片 = 完整版 − 破损版（只取冠部缺掉的部分），切块后保存到 blend 的 Fragments 集合
# blender -b assets/models/CelestiaNail.blend -P tools/blender/make_fragments.py -- <out.blend> [n_cup_pieces] [seed]
import bpy, bmesh, sys, math, random
from mathutils import Vector, Matrix

argv = sys.argv[sys.argv.index("--") + 1:]
OUT = argv[0]
N_CUP = int(argv[1]) if len(argv) > 1 else 5
SEED = int(argv[2]) if len(argv) > 2 else 7
Z_BAND_TOP = 26.466
MAT_GOLD, MAT_CRYSTAL, MAT_ROCK, MAT_STONE = 0, 1, 2, 3

def log(*a): print("[frag]", *a, flush=True)
scn = bpy.context.scene
broken = bpy.data.objects["CelestiaNail_Broken"]
complete = bpy.data.objects["CelestiaNail_Complete"]
for o in (broken, complete):
    o.rotation_mode = 'XYZ'; o.location = (0, 0, 0); o.rotation_euler = (0, 0, 0)
col = bpy.data.collections.get("Fragments") or bpy.data.collections.new("Fragments")
if col.name not in scn.collection.children: scn.collection.children.link(col)
for o in list(col.objects): bpy.data.objects.remove(o)

def islands(bm):
    bm.faces.ensure_lookup_table()
    seen = set(); out = []
    for f in bm.faces:
        if f.index in seen: continue
        st = [f]; seen.add(f.index); comp = []
        while st:
            x = st.pop(); comp.append(x)
            for e in x.edges:
                for g in e.link_faces:
                    if g.index not in seen: seen.add(g.index); st.append(g)
        out.append(comp)
    return out

def crown_solid(src, name):
    """取 src 里含冠杯的那个连通块，只留箍环顶以上的面，把底口封上，得到封闭的冠部实体"""
    bm = bmesh.new(); bm.from_mesh(src.data)
    bmesh.ops.remove_doubles(bm, verts=bm.verts[:], dist=5e-4)
    best = max(islands(bm), key=lambda c: sum(1 for f in c if f.calc_center_median().z > 28.0))
    keep = set(best)
    bmesh.ops.delete(bm, geom=[f for f in bm.faces if f not in keep], context='FACES')
    bmesh.ops.delete(bm, geom=[f for f in bm.faces if min(v.co.z for v in f.verts) < Z_BAND_TOP - 1e-3], context='FACES')
    bmesh.ops.delete(bm, geom=[v for v in bm.verts if not v.link_faces], context='VERTS')
    bnd = [e for e in bm.edges if e.is_boundary]
    low = [e for e in bnd if max(v.co.z for v in e.verts) < Z_BAND_TOP + 0.01]
    r = bmesh.ops.holes_fill(bm, edges=low, sides=0)
    for f in r['faces']: f.material_index = MAT_ROCK
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
    nm = sum(1 for e in bm.edges if not e.is_manifold)
    me = bpy.data.meshes.new(name); bm.to_mesh(me); bm.free()
    for m in src.data.materials: me.materials.append(m)
    ob = bpy.data.objects.new(name, me); scn.collection.objects.link(ob)
    log(name, "faces", len(me.polygons), "non-manifold edges", nm, "open bottom edges filled", len(low))
    return ob

C = crown_solid(complete, "tmp_C_crown")
B = crown_solid(broken, "tmp_B_crown")
# 破损版稍微放大一点点，避免完整版和破损版重合的杯壁在布尔里留下薄片
B.scale = (1.004, 1.004, 1.0); B.location.z = 0.0
bpy.context.view_layer.update()

mod = C.modifiers.new("diff", 'BOOLEAN'); mod.operation = 'DIFFERENCE'; mod.solver = 'EXACT'
mod.object = B
try: mod.material_mode = 'TRANSFER'
except Exception: pass
bpy.context.view_layer.objects.active = C
for o in scn.objects: o.select_set(o == C)
bpy.ops.object.modifier_apply(modifier=mod.name)
bpy.data.objects.remove(B)

# 去掉布尔留下的薄片：按连通块体积/最小尺寸筛选
bm = bmesh.new(); bm.from_mesh(C.data)
bmesh.ops.remove_doubles(bm, verts=bm.verts[:], dist=1e-4)
parts = islands(bm)
def vol(comp):
    v = 0.0
    for f in comp:
        for t in range(1, len(f.verts) - 1):
            a, b, c = f.verts[0].co, f.verts[t].co, f.verts[t + 1].co
            v += a.dot(b.cross(c)) / 6.0
    return abs(v)
kept = []
for comp in parts:
    vs = {v for f in comp for v in f.verts}
    dims = [max(v.co[i] for v in vs) - min(v.co[i] for v in vs) for i in range(3)]
    V = vol(comp)
    log("piece faces", len(comp), "vol %.3f" % V, "dims", [round(d, 2) for d in dims])
    if V > 0.5 and min(dims) > 0.25: kept += comp
bmesh.ops.delete(bm, geom=[f for f in bm.faces if f not in set(kept)], context='FACES')
bmesh.ops.delete(bm, geom=[v for v in bm.verts if not v.link_faces], context='VERTS')
bm.to_mesh(C.data); bm.free()

# 切块：围绕冠杯中心做几刀竖直的放射状切面，再加一刀高低不平的水平切面
random.seed(SEED)
uvl_name = C.data.uv_layers[0].name if C.data.uv_layers else None
def rock_uv(bm, faces):
    uvl = bm.loops.layers.uv.active
    if not uvl: return
    for f in faces:
        n = f.normal
        ax = max(range(3), key=lambda i: abs(n[i]))
        for l in f.loops:
            p = l.vert.co
            u, v = ((p.y, p.z) if ax == 0 else (p.x, p.z) if ax == 1 else (p.x, p.y))
            l[uvl].uv = (u * 0.18, v * 0.18)

def cell_fracture(ob, K):
    """Voronoi 碎裂：在表面上用最远点采样取 K 个种子，每个种子保留离它最近的那一格，切口封面用断面碎岩"""
    bm0 = bmesh.new(); bm0.from_mesh(ob.data)
    pts = [f.calc_center_median() for f in bm0.faces]
    seeds = [pts[random.randrange(len(pts))]]
    while len(seeds) < K:
        seeds.append(max(pts, key=lambda p: min((p - s).length for s in seeds)))
    seeds = [s + Vector((random.uniform(-.3, .3), random.uniform(-.3, .3), random.uniform(-.3, .3))) for s in seeds]
    cells = []
    for i, s in enumerate(seeds):
        bm = bm0.copy()
        for j, t in enumerate(seeds):
            if i == j or not bm.faces: continue
            n = (t - s).normalized()
            r = bmesh.ops.bisect_plane(bm, geom=bm.verts[:] + bm.edges[:] + bm.faces[:], dist=1e-5,
                                       plane_co=(s + t) / 2, plane_no=n, clear_outer=True)
            cut = [e for e in r['geom_cut'] if isinstance(e, bmesh.types.BMEdge) and e.is_valid and e.is_boundary]
            if cut:
                fl = bmesh.ops.holes_fill(bm, edges=cut, sides=0)['faces']
                for fc in fl: fc.material_index = MAT_ROCK
                tri = bmesh.ops.triangulate(bm, faces=fl)['faces']
                for x in tri: x.normal_update()
                rock_uv(bm, tri)
        if not bm.faces: bm.free(); continue
        me = bpy.data.meshes.new(f"cell{i}"); bm.to_mesh(me); bm.free()
        for m in ob.data.materials: me.materials.append(m)
        o2 = bpy.data.objects.new(me.name, me); scn.collection.objects.link(o2); cells.append(o2)
    bm0.free()
    return cells

pieces = cell_fracture(C, N_CUP)
bpy.data.objects.remove(C)
log("cells", len(pieces), [len(p.data.polygons) for p in pieces])

# 按连通块再拆一次（放射切面会把弧形杯壁切成多段）
final = []
for p in pieces:
    bm = bmesh.new(); bm.from_mesh(p.data)
    comps = islands(bm)
    for k, comp in enumerate(comps):
        nb = sum(1 for f in comp for e in f.edges if e.is_boundary)
        log("  island faces", len(comp), "vol %.2f" % vol(comp), "open edges", nb)
        if len(comp) < 12 or vol(comp) < 0.02: continue   # 只丢退化的薄片，真实小块要保留，否则拼回会缺块
        b2 = bmesh.new()
        vmap = {}
        uvl = bm.loops.layers.uv.active; uvl2 = b2.loops.layers.uv.new("UVMap") if uvl else None
        cl = bm.loops.layers.color.get("Color"); cl2 = b2.loops.layers.color.new("Color") if cl else None
        for f in comp:
            vs = []
            for v in f.verts:
                if v not in vmap: vmap[v] = b2.verts.new(v.co)
                vs.append(vmap[v])
            try: nf = b2.faces.new(vs)
            except ValueError: continue
            nf.material_index = f.material_index; nf.smooth = f.smooth
            for l_src, l_dst in zip(f.loops, nf.loops):
                if uvl: l_dst[uvl2].uv = l_src[uvl].uv
                if cl: l_dst[cl2] = l_src[cl]
        me = bpy.data.meshes.new("frag"); b2.to_mesh(me); b2.free()
        for m in p.data.materials: me.materials.append(m)
        o = bpy.data.objects.new("frag", me); scn.collection.objects.link(o); final.append(o)
    bm.free(); bpy.data.objects.remove(p)

# 弯角：完整版里 +X 侧那根（3 个连通块：金饰 + 两层石壳）合成一块
bm = bmesh.new(); bm.from_mesh(complete.data)
bmesh.ops.remove_doubles(bm, verts=bm.verts[:], dist=5e-4)
horn = []
for comp in islands(bm):
    cs = [f.calc_center_median() for f in comp]
    cx = sum(c.x for c in cs) / len(cs); cz = sum(c.z for c in cs) / len(cs)
    if cx > 2.0 and cz > 27.0 and len(comp) < 800: horn += comp
bmesh.ops.delete(bm, geom=[f for f in bm.faces if f not in set(horn)], context='FACES')
bmesh.ops.delete(bm, geom=[v for v in bm.verts if not v.link_faces], context='VERTS')
me = bpy.data.meshes.new("frag_horn"); bm.to_mesh(me); bm.free()
for m in complete.data.materials: me.materials.append(m)
ho = bpy.data.objects.new("frag_horn", me); scn.collection.objects.link(ho)
log("horn faces", len(me.polygons))
final.append(ho)

# 命名、移入集合、记录原始位置（枢轴放在各自几何中心，location 就是它在天钉上的原位）
final.sort(key=lambda o: -len(o.data.polygons))
for i, o in enumerate(final):
    me = o.data
    c = sum((v.co for v in me.vertices), Vector()) / len(me.vertices)
    me.transform(Matrix.Translation(-c)); o.location = c
    o.name = me.name = ("CelestiaFrag_Horn" if o is ho else f"CelestiaFrag_{i:02d}")
    for cc in list(o.users_collection): cc.objects.unlink(o)
    col.objects.link(o)
    o["home"] = list(c)
    ca = me.color_attributes.get("Color")
    if ca:
        me.color_attributes.active_color = ca
        me.color_attributes.render_color_index = list(me.color_attributes).index(ca)
    xs = [v.co for v in me.vertices]
    log("FRAG", o.name, "faces", len(me.polygons), "home", [round(x, 2) for x in c],
        "size", [round(max(p[i] for p in xs) - min(p[i] for p in xs), 2) for i in range(3)])
for o in [o for o in scn.objects if o.name.startswith("tmp_")]: bpy.data.objects.remove(o)
bpy.ops.wm.save_as_mainfile(filepath=OUT)
log("saved", OUT, "fragments", len(final))
