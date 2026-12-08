# 7.3 新打击模式专属天钉模型：在 CelestiaNail_Complete 基础上替换冠顶为真正优雅的「内凹四角星 ✦」星芒尖顶
# 含双色折光晶体（天青下尖 + 仙紫蓝星翼/上针）与白金镶边，烘焙贴图、精细版 OBJ、远景 LOD OBJ 与预览图
# /Applications/Blender.app/Contents/MacOS/Blender -b assets/models/CelestiaNail.blend -P tools/blender/build_73_nail.py -- mod/src/main/resources/assets/celestianail docs/renders/CelestiaNail_73_preview.png
import bpy
import bmesh
import sys
import os
import math
from mathutils import Vector

argv = sys.argv[sys.argv.index("--") + 1:]
ROOT = argv[0]
PREVIEW = argv[1] if len(argv) > 1 else None
MODEL_DIR = os.path.join(ROOT, "models", "entity")
LOD_DIR = os.path.join(MODEL_DIR, "lod")
TEX_DIR = os.path.join(ROOT, "textures", "entity")
os.makedirs(MODEL_DIR, exist_ok=True)
os.makedirs(LOD_DIR, exist_ok=True)
os.makedirs(TEX_DIR, exist_ok=True)


def log(*a):
    print("[nail73]", *a, flush=True)


scn = bpy.context.scene
src = bpy.data.objects["CelestiaNail_Complete"]

ob = src.copy()
ob.data = src.data.copy()
ob.name = ob.data.name = "CelestiaNail_73"
scn.collection.objects.link(ob)
ob.parent = None
ob.location = (0, 0, 0)
ob.rotation_mode = 'XYZ'
ob.rotation_euler = (0, 0, 0)
ob.scale = (1, 1, 1)

for idx, mat in enumerate(list(ob.data.materials)):
    mcopy = mat.copy()
    mcopy.name = mat.name + "_73"
    ob.data.materials[idx] = mcopy

MAT_GOLD, MAT_CRYSTAL, MAT_ROCK, MAT_STONE = 0, 1, 2, 3

# 新增材质槽：4 = 天青冰蓝晶体（下尖角），5 = 仙紫蓝晶体（星翼与上针），6 = 高亮白金镶边
m_gold_orig = ob.data.materials[MAT_GOLD]
m_cryst_orig = ob.data.materials[MAT_CRYSTAL]
m_stone_orig = ob.data.materials[MAT_STONE]

# 石质外壳：偏暖象牙白金
nt_s = m_stone_orig.node_tree
bsdf_s = next(n for n in nt_s.nodes if n.type == 'BSDF_PRINCIPLED')
bc = bsdf_s.inputs['Base Color']
if bc.is_linked:
    old_link = bc.links[0].from_socket
    nt_s.links.remove(bc.links[0])
    hs = nt_s.nodes.new('ShaderNodeHueSaturation')
    hs.inputs['Saturation'].default_value = 0.78
    hs.inputs['Value'].default_value = 1.18
    nt_s.links.new(old_link, hs.inputs['Color'])
    nt_s.links.new(hs.outputs['Color'], bc)
bsdf_s.inputs['Roughness'].default_value = 0.40

# 金饰：暖金
nt_g = m_gold_orig.node_tree
bsdf_g = next(n for n in nt_g.nodes if n.type == 'BSDF_PRINCIPLED')
for l in list(bsdf_g.inputs['Base Color'].links):
    nt_g.links.remove(l)
bsdf_g.inputs['Base Color'].default_value = (0.98, 0.80, 0.36, 1.0)
bsdf_g.inputs['Metallic'].default_value = 0.55
bsdf_g.inputs['Roughness'].default_value = 0.25
bsdf_g.inputs['Emission Color'].default_value = (1.0, 0.84, 0.42, 1.0)
bsdf_g.inputs['Emission Strength'].default_value = 0.25

# 柱身晶体：淡银紫蓝
nt_c = m_cryst_orig.node_tree
bsdf_c = next(n for n in nt_c.nodes if n.type == 'BSDF_PRINCIPLED')
for l in list(bsdf_c.inputs['Base Color'].links):
    nt_c.links.remove(l)
bsdf_c.inputs['Base Color'].default_value = (0.44, 0.56, 0.94, 1.0)
bsdf_c.inputs['Emission Color'].default_value = (0.38, 0.52, 0.96, 1.0)
bsdf_c.inputs['Emission Strength'].default_value = 0.65
bsdf_c.inputs['Roughness'].default_value = 0.22


def make_simple_mat(name, base_rgba, emit_rgba, emit_str, rough=0.22):
    m = bpy.data.materials.new(name=name)
    m.use_nodes = True
    nt = m.node_tree
    bsdf = next(n for n in nt.nodes if n.type == 'BSDF_PRINCIPLED')
    bsdf.inputs['Base Color'].default_value = base_rgba
    bsdf.inputs['Emission Color'].default_value = emit_rgba
    bsdf.inputs['Emission Strength'].default_value = emit_str
    bsdf.inputs['Roughness'].default_value = rough
    return m


MAT_AZURE = 4
MAT_VIOLET = 5
MAT_PLATINUM = 6
ob.data.materials.append(make_simple_mat("CelestiaNail_73_Azure", (0.32, 0.72, 0.98, 1.0), (0.26, 0.62, 0.96, 1.0), 0.75))
ob.data.materials.append(make_simple_mat("CelestiaNail_73_Violet", (0.44, 0.38, 0.84, 1.0), (0.40, 0.36, 0.86, 1.0), 0.72))
ob.data.materials.append(make_simple_mat("CelestiaNail_73_Platinum", (1.0, 0.92, 0.62, 1.0), (1.0, 0.90, 0.55, 1.0), 0.55, rough=0.18))

bm = bmesh.new()
bm.from_mesh(ob.data)
uvl = bm.loops.layers.uv.active
coll = bm.loops.layers.color.get("Color") or bm.loops.layers.float_color.get("Color")

# 删除原冠杯内侧顶部圆钝蓝顶面
to_del = []
for f in bm.faces:
    if f.material_index == MAT_CRYSTAL:
        c = f.calc_center_median()
        if c.z > 29.8 and math.hypot(c.x, c.y) < 3.4:
            to_del.append(f)
bmesh.ops.delete(bm, geom=to_del, context='FACES')
bmesh.ops.delete(bm, geom=[v for v in bm.verts if not v.link_faces], context='VERTS')
log("deleted old rounded crown cap faces:", len(to_del))


def add_tri(cos, mat_idx):
    vs = [bm.verts.new(v) for v in cos]
    f = bm.faces.new(vs)
    f.material_index = mat_idx
    f.smooth = False
    for l in f.loops:
        l[uvl].uv = (0.5, 0.5)
        if coll:
            l[coll] = (1, 1, 1, 1)
    return f


def add_quad(cos, mat_idx):
    vs = [bm.verts.new(v) for v in cos]
    f = bm.faces.new(vs)
    f.material_index = mat_idx
    f.smooth = False
    for l in f.loops:
        l[uvl].uv = (0.5, 0.5)
        if coll:
            l[coll] = (1, 1, 1, 1)
    return f


def build_concave_4star(zc, r_wing, z_wing_lift, z_top, z_bot, r_web, thick_core, mat_top, mat_bot, rim_w=0.055):
    """
    构建真正内凹弧边（✦）的 3D 立体四角星：
    - 4 个水平星翼朝向 0°, 90°, 180°, 270°
    - 翼尖与上下尖角之间用 4 段内凹弧线过渡（呈现优雅的原石/四角星剪影）
    - 四向十字棱脊与外缘镶嵌白金细边
    """
    # 沿 45° 对角线（内凹腰）点
    web_pts = []
    for k in range(4):
        a = math.radians(45.0 + k * 90.0)
        web_pts.append(Vector((r_web * math.cos(a), r_web * math.sin(a), zc)))

    p_top = Vector((0, 0, z_top))
    p_bot = Vector((0, 0, z_bot))

    # 对 4 个主方向（0, 90, 180, 270）构建两半对称内凹星臂
    N_SEG = 5
    for k in range(4):
        ang = math.radians(k * 90.0)
        dir_v = Vector((math.cos(ang), math.sin(ang), 0))
        perp = Vector((-math.sin(ang), math.cos(ang), 0))
        w_left = web_pts[k]         # +45° 侧内凹腰
        w_right = web_pts[(k - 1) % 4]  # -45° 侧内凹腰

        wing_tip = dir_v * r_wing + Vector((0, 0, zc + z_wing_lift))

        # 构造从中心脊柱(zc) -> wing_tip 的上弧与下弧内凹轮廓点
        # 脊柱前面与侧面：在中心 zc 处有厚度 thick_core，往翼尖收尖
        top_spine = []
        bot_spine = []
        arm_edge = []
        for s in range(N_SEG + 1):
            u = s / N_SEG
            # 内凹星形曲线：r(u) = r_wing * u^1.35，同时 z 上弧内凹下坠、下弧内凹上收
            r_arm = r_wing * (u ** 1.0)
            z_lift = z_wing_lift * (u ** 1.3)
            # 十字中心向外厚度逐渐收为 0
            t_arm = thick_core * ((1.0 - u) ** 1.45)

            # 上星尖 -> 翼尖的内凹连接线
            z_u = z_top * ((1.0 - u) ** 1.65) + (zc + z_lift) * (1.0 - (1.0 - u) ** 1.65)
            z_d = z_bot * ((1.0 - u) ** 1.65) + (zc + z_lift) * (1.0 - (1.0 - u) ** 1.65)

            arm_edge.append(dir_v * r_arm + Vector((0, 0, zc + z_lift)))
            top_spine.append(dir_v * (r_arm * 0.22) + Vector((0, 0, z_u)) + perp * 0.0)
            bot_spine.append(dir_v * (r_arm * 0.22) + Vector((0, 0, z_d)) + perp * 0.0)

        # 用内凹中间弧线连出立体折面：每个象限的中心脊 -> 内凹腰 w_left / w_right -> 翼尖
        c_front = Vector((0, 0, zc)) + dir_v * thick_core
        c_top = p_top
        c_bot = p_bot

        # 构造 4 段内凹轮廓边：从上尖角 -> 翼尖（经过内凹点）
        upper_curve = []
        lower_curve = []
        for s in range(N_SEG + 1):
            u = s / N_SEG
            # 贝塞尔内凹：P0 = p_top, P1 = dir_v * (r_wing*0.18) + (0,0,zc+0.4), P2 = wing_tip
            p1_u = dir_v * (r_wing * 0.20) + Vector((0, 0, zc + 0.35))
            pu = p_top * ((1 - u) ** 2) + p1_u * (2 * (1 - u) * u) + wing_tip * (u ** 2)
            upper_curve.append(pu)

            p1_d = dir_v * (r_wing * 0.20) + Vector((0, 0, zc - 0.35))
            pd = p_bot * ((1 - u) ** 2) + p1_d * (2 * (1 - u) * u) + wing_tip * (u ** 2)
            lower_curve.append(pd)

        # 立体化：用 w_left 和 w_right 作为内凹谷底棱线，连接上曲线与下曲线
        for s in range(N_SEG):
            # 上半部分：左谷底连线
            add_tri([w_left, upper_curve[s], upper_curve[s + 1]], mat_top)
            # 上半部分：右谷底连线
            add_tri([w_right, upper_curve[s + 1], upper_curve[s]], mat_top)
            # 下半部分：左谷底连线
            add_tri([w_left, lower_curve[s + 1], lower_curve[s]], mat_bot)
            # 下半部分：右谷底连线
            add_tri([w_right, lower_curve[s], lower_curve[s + 1]], mat_bot)

            # 外缘白金镶边（沿 upper_curve 和 lower_curve 贴细条）
            o = perp * rim_w
            add_quad([upper_curve[s] - o, upper_curve[s] + o, upper_curve[s + 1] + o, upper_curve[s + 1] - o], MAT_PLATINUM)
            add_quad([lower_curve[s] + o, lower_curve[s] - o, lower_curve[s + 1] - o, lower_curve[s + 1] + o], MAT_PLATINUM)

    # 在中心 zc 处加一颗精致的白金十字菱心
    c_r = r_web * 0.65
    for k in range(4):
        a0 = math.radians(k * 90.0)
        a1 = math.radians((k + 1) * 90.0)
        p0 = Vector((c_r * math.cos(a0), c_r * math.sin(a0), zc))
        p1 = Vector((c_r * math.cos(a1), c_r * math.sin(a1), zc))
        add_tri([Vector((0, 0, zc + 0.55)), p0, p1], MAT_PLATINUM)
        add_tri([Vector((0, 0, zc - 0.55)), p1, p0], MAT_PLATINUM)


# 1) 主四角星（✦）：中心 zc=32.0，下尖角深扎入冠杯 V 槽 (z=27.9) 呈天青蓝，四向星翼 r=2.60 + 上主针 z=38.6 呈仙紫蓝
build_concave_4star(
    zc=32.0, r_wing=2.60, z_wing_lift=0.45,
    z_top=38.6, z_bot=27.9, r_web=0.52, thick_core=0.35,
    mat_top=MAT_VIOLET, mat_bot=MAT_AZURE, rim_w=0.052
)

# 2) 上针中下段点缀唯一的小巧内凹四角星（zc=34.5, r=0.95）
build_concave_4star(
    zc=34.5, r_wing=0.95, z_wing_lift=0.15,
    z_top=36.5, z_bot=33.1, r_web=0.22, thick_core=0.14,
    mat_top=MAT_VIOLET, mat_bot=MAT_AZURE, rim_w=0.032
)

bmesh.ops.remove_doubles(bm, verts=bm.verts[:], dist=2e-4)
bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
bm.to_mesh(ob.data)
bm.free()

# 展 bake UV 并烘焙 2048x2048 color + glow 贴图
me = ob.data
if len(me.uv_layers) > 0:
    me.uv_layers[0].active_render = True
bake_uv = me.uv_layers.new(name="bake")
me.uv_layers.active = bake_uv

for o in scn.objects:
    o.select_set(o == ob)
bpy.context.view_layer.objects.active = ob
bpy.ops.object.mode_set(mode='EDIT')
bpy.ops.mesh.select_all(action='SELECT')
bpy.ops.uv.smart_project(angle_limit=math.radians(55), island_margin=0.004, area_weight=0.0, scale_to_bounds=True)
bpy.ops.object.mode_set(mode='OBJECT')

scn.render.engine = 'CYCLES'
scn.cycles.device = 'CPU'
scn.cycles.samples = 4
scn.render.bake.margin = 6
scn.render.bake.use_clear = True

res = 2048
for kind in ("color", "glow"):
    img = bpy.data.images.new(f"celestia_nail_73_{kind}", res, res, alpha=False)
    img.colorspace_settings.name = 'sRGB'
    nodes_added = []
    for m in me.materials:
        nt = m.node_tree
        n = nt.nodes.new('ShaderNodeTexImage')
        n.image = img
        nt.nodes.active = n
        nodes_added.append((nt, n))
    if kind == "color":
        bpy.ops.object.bake(type='DIFFUSE', pass_filter={'COLOR'}, uv_layer="bake", margin=6)
    else:
        bpy.ops.object.bake(type='EMIT', uv_layer="bake", margin=6)
    for nt, n in nodes_added:
        nt.nodes.remove(n)
    fn = os.path.join(TEX_DIR, "celestia_nail_73" + (".png" if kind == "color" else "_glow.png"))
    img.filepath_raw = fn
    img.file_format = 'PNG'
    img.save()
    log("baked", kind, "->", os.path.relpath(fn, ROOT))

for uv in list(me.uv_layers):
    if uv.name != "bake":
        me.uv_layers.remove(uv)
bm = bmesh.new()
bm.from_mesh(me)
bmesh.ops.triangulate(bm, faces=bm.faces[:])
bm.to_mesh(me)
bm.free()

for o in scn.objects:
    o.select_set(o == ob)
obj_path = os.path.join(MODEL_DIR, "celestia_nail_73.obj")
bpy.ops.wm.obj_export(
    filepath=obj_path, export_selected_objects=True, apply_modifiers=True,
    export_uv=True, export_normals=True, export_materials=False, export_colors=False,
    export_triangulated_mesh=True, forward_axis='NEGATIVE_Z', up_axis='Y'
)
log("exported high-detail OBJ:", obj_path, os.path.getsize(obj_path) // 1024, "KB, tris:", len(me.polygons))

lod_ob = ob.copy()
lod_ob.data = ob.data.copy()
lod_ob.name = "CelestiaNail_73_LOD"
scn.collection.objects.link(lod_ob)
mod = lod_ob.modifiers.new(name="Decimate", type='DECIMATE')
mod.ratio = 0.08
for o in scn.objects:
    o.select_set(o == lod_ob)
bpy.context.view_layer.objects.active = lod_ob
lod_path = os.path.join(LOD_DIR, "celestia_nail_73.obj")
bpy.ops.wm.obj_export(
    filepath=lod_path, export_selected_objects=True, apply_modifiers=True,
    export_uv=True, export_normals=True, export_materials=False, export_colors=False,
    export_triangulated_mesh=True, forward_axis='NEGATIVE_Z', up_axis='Y'
)
log("exported LOD OBJ:", lod_path, os.path.getsize(lod_path) // 1024, "KB")
bpy.data.objects.remove(lod_ob)

if PREVIEW:
    os.makedirs(os.path.dirname(PREVIEW), exist_ok=True)
    for o in list(scn.objects):
        if o != ob:
            o.hide_render = True
    cam_data = bpy.data.cameras.new("PreviewCam")
    cam = bpy.data.objects.new("PreviewCam", cam_data)
    scn.collection.objects.link(cam)
    scn.camera = cam
    cam_data.type = 'ORTHO'
    cam_data.ortho_scale = 22.0
    cam.location = (0, -45, 29.5)
    cam.rotation_euler = (math.radians(90), 0, 0)

    sun_data = bpy.data.lights.new("PreviewSun", type='SUN')
    sun_data.energy = 3.2
    sun = bpy.data.objects.new("PreviewSun", sun_data)
    scn.collection.objects.link(sun)
    sun.rotation_euler = (math.radians(45), math.radians(15), math.radians(35))

    scn.world = bpy.data.worlds.new("PreviewWorld")
    scn.world.use_nodes = True
    bg = scn.world.node_tree.nodes.get("Background")
    if bg:
        bg.inputs[0].default_value = (0.06, 0.08, 0.14, 1.0)
        bg.inputs[1].default_value = 0.8

    scn.render.engine = 'CYCLES'
    scn.cycles.samples = 16
    scn.render.resolution_x = 960
    scn.render.resolution_y = 960
    scn.render.filepath = PREVIEW
    bpy.ops.render.render(write_still=True)
    log("rendered preview:", PREVIEW)
