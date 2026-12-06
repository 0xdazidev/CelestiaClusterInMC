# 导出 MC 资产：每个模型重新展一套独立 UV，把材质颜色烘成一张贴图（晶体发光另烘一张），导出三角化 OBJ
# blender -b assets/models/CelestiaNail.blend -P tools/blender/export_mc.py -- <mod/src/main/resources/assets/celestianail>
# 输出：models/entity/<name>.obj、textures/entity/<name>.png、textures/entity/<name>_glow.png、fragments.json
# 坐标：OBJ 为 Y 向上（MC 坐标），1 格 = 1 m；Blender (x, y, z) → MC (x, z, -y)
import bpy, bmesh, sys, os, json, math

argv = sys.argv[sys.argv.index("--") + 1:]
ROOT = argv[0]
ONLY = set(argv[1].split(",")) if len(argv) > 1 else None
MODEL_DIR = os.path.join(ROOT, "models", "entity"); TEX_DIR = os.path.join(ROOT, "textures", "entity")
os.makedirs(MODEL_DIR, exist_ok=True); os.makedirs(TEX_DIR, exist_ok=True)
scn = bpy.context.scene
scn.render.engine = 'CYCLES'
scn.cycles.device = 'CPU'
scn.cycles.samples = 4
scn.render.bake.margin = 6
scn.render.bake.use_clear = True

def log(*a): print("[mc]", *a, flush=True)

targets = [("celestia_nail_complete", "CelestiaNail_Complete", 2048),
           ("celestia_nail_broken", "CelestiaNail_Broken", 2048)]
for o in sorted(bpy.data.collections["Fragments"].objects, key=lambda o: o.name):
    nm = "celestia_frag_" + o.name.split("_", 1)[1].lower()
    targets.append((nm, o.name, 1024 if "Horn" in o.name else 512))

def to_mc(v): return [round(v[0], 4), round(v[2], 4), round(-v[1], 4)]

frag_info = {}
for name, objname, res in targets:
    if ONLY and name not in ONLY: continue
    src = bpy.data.objects[objname]
    ob = src.copy(); ob.data = src.data.copy(); scn.collection.objects.link(ob)
    ob.parent = None; ob.location = (0, 0, 0); ob.rotation_mode = 'XYZ'; ob.rotation_euler = (0, 0, 0); ob.scale = (1, 1, 1)
    me = ob.data
    # 独立 UV
    src_uv = me.uv_layers[0]; src_uv.active_render = True
    bake_uv = me.uv_layers.new(name="bake"); me.uv_layers.active = bake_uv
    for o in scn.objects: o.select_set(o == ob)
    bpy.context.view_layer.objects.active = ob
    bpy.ops.object.mode_set(mode='EDIT'); bpy.ops.mesh.select_all(action='SELECT')
    bpy.ops.uv.smart_project(angle_limit=math.radians(55), island_margin=0.004, area_weight=0.0, scale_to_bounds=True)
    bpy.ops.object.mode_set(mode='OBJECT')
    has_glow = any(me.materials[p.material_index].name == "CelestiaNail_Crystal" for p in me.polygons)
    imgs = {}
    for kind in (["color", "glow"] if has_glow else ["color"]):
        img = bpy.data.images.new(f"{name}_{kind}", res, res, alpha=False)
        img.colorspace_settings.name = 'sRGB'
        nodes_added = []
        for m in me.materials:
            nt = m.node_tree
            n = nt.nodes.new('ShaderNodeTexImage'); n.image = img
            nt.nodes.active = n; nodes_added.append((nt, n))
        if kind == "color":
            bpy.ops.object.bake(type='DIFFUSE', pass_filter={'COLOR'}, uv_layer="bake", margin=6)
        else:
            bpy.ops.object.bake(type='EMIT', uv_layer="bake", margin=6)
        for nt, n in nodes_added: nt.nodes.remove(n)
        fn = os.path.join(TEX_DIR, name + (".png" if kind == "color" else "_glow.png"))
        img.filepath_raw = fn; img.file_format = 'PNG'; img.save()
        imgs[kind] = fn
        log(name, kind, "baked", res, "->", os.path.relpath(fn, ROOT))
    # 只留烘焙 UV，三角化，导出 OBJ
    for uv in list(me.uv_layers):
        if uv.name != "bake": me.uv_layers.remove(uv)
    bm = bmesh.new(); bm.from_mesh(me)
    bmesh.ops.triangulate(bm, faces=bm.faces[:])
    bm.to_mesh(me); bm.free()
    for o in scn.objects: o.select_set(o == ob)
    fn = os.path.join(MODEL_DIR, name + ".obj")
    bpy.ops.wm.obj_export(filepath=fn, export_selected_objects=True, apply_modifiers=True,
                          export_uv=True, export_normals=True, export_materials=False, export_colors=False,
                          export_triangulated_mesh=True, forward_axis='NEGATIVE_Z', up_axis='Y')
    xs = [v.co for v in me.vertices]
    lo = [min(c[i] for c in xs) for i in range(3)]; hi = [max(c[i] for c in xs) for i in range(3)]
    log(name, "tris", len(me.polygons), "obj", os.path.getsize(fn) // 1024, "KB", "bbox(mc)", to_mc(lo), to_mc(hi))
    if src.name.startswith("CelestiaFrag"):
        frag_info[name] = {"home": to_mc(src["home"]), "glow": has_glow}
    bpy.data.objects.remove(ob)

if frag_info and not ONLY:
    with open(os.path.join(ROOT, "fragments.json"), "w") as f:
        json.dump({"fragments": frag_info, "note": "home = fragment centre on the broken nail, MC coords relative to the nail origin"}, f, indent=2)
    log("fragments.json", len(frag_info))
