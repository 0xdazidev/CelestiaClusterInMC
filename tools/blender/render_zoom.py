# blender -b x.blend -P render_zoom.py -- out.png objname zlo zhi halfwidth angle res [elev_deg] [persp]
import bpy, sys, math, mathutils
argv = sys.argv[sys.argv.index("--") + 1:]
out, name = argv[0], argv[1]; zlo, zhi, hw, a = map(float, argv[2:6]); res = int(argv[6])
elev = float(argv[7]) if len(argv) > 7 else 0.0
scene = bpy.context.scene
for o in scene.objects:
    if o.type == 'MESH': o.hide_render = (o.name != name); o.location = (0, 0, 0); o.rotation_mode = 'XYZ'
ob = bpy.data.objects[name]; ob.rotation_euler = (0, 0, math.radians(-a))
try: scene.render.engine = 'BLENDER_EEVEE'
except TypeError: scene.render.engine = 'BLENDER_EEVEE_NEXT'
scene.eevee.taa_render_samples = 32
w = bpy.data.worlds.new("w"); scene.world = w; w.use_nodes = True
bg = next(n for n in w.node_tree.nodes if n.type == 'BACKGROUND'); bg.inputs[0].default_value = (0.42, 0.55, 0.70, 1); bg.inputs[1].default_value = 0.9
sd = bpy.data.lights.new("sun", 'SUN'); sd.energy = 3.5; sd.angle = math.radians(3)
sun = bpy.data.objects.new("sun", sd); scene.collection.objects.link(sun); sun.rotation_euler = (math.radians(50), 0, math.radians(-35))
scene.view_settings.view_transform = 'Standard'
cd = bpy.data.cameras.new("cam"); cd.type = 'ORTHO'; cd.clip_end = 3000
cam = bpy.data.objects.new("cam", cd); scene.collection.objects.link(cam); scene.camera = cam
H = zhi - zlo; W = 2 * hw; cd.ortho_scale = max(H, W)
if H >= W: scene.render.resolution_y = res; scene.render.resolution_x = int(res * W / H)
else: scene.render.resolution_x = res; scene.render.resolution_y = int(res * H / W)
e = math.radians(elev); zc = (zlo + zhi) / 2
cam.location = (0, -300 * math.cos(e), zc + 300 * math.sin(e)); cam.rotation_euler = (math.radians(90) - e, 0, 0)
scene.render.filepath = out; bpy.ops.render.render(write_still=True); print("RENDERED", out)
