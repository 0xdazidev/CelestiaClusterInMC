# blender -b x.blend -P render_compare.py -- outprefix zlo zhi angles(csv) res [samples]
import bpy, sys, math, mathutils
argv = sys.argv[sys.argv.index("--") + 1:]
outp=argv[0]; zlo=float(argv[1]); zhi=float(argv[2]); angs=[float(a) for a in argv[3].split(',')]; res=int(argv[4])
scene=bpy.context.scene
B=bpy.data.objects["CelestiaNail_Broken"]; C=bpy.data.objects["CelestiaNail_Complete"]
GAP=9.5
B.location=(-GAP,0,0); C.location=(GAP,0,0)
for o in (B,C): o.rotation_mode="XYZ"
try: scene.render.engine='BLENDER_EEVEE'
except TypeError as e: print(e); scene.render.engine='BLENDER_EEVEE_NEXT'
scene.eevee.taa_render_samples=32
w=bpy.data.worlds.new("w"); scene.world=w; w.use_nodes=True
bg=next(n for n in w.node_tree.nodes if n.type=='BACKGROUND'); bg.inputs[0].default_value=(0.42,0.55,0.70,1); bg.inputs[1].default_value=0.9
sd=bpy.data.lights.new("sun",'SUN'); sd.energy=3.5; sd.angle=math.radians(3)
sun=bpy.data.objects.new("sun",sd); scene.collection.objects.link(sun)
sun.rotation_euler=(math.radians(50),0,math.radians(-35))
try: scene.view_settings.view_transform=(argv[5] if len(argv)>5 else 'Standard')
except: pass
cd=bpy.data.cameras.new("cam"); cd.type='ORTHO'; cd.clip_end=2000
cam=bpy.data.objects.new("cam",cd); scene.collection.objects.link(cam); scene.camera=cam
H=zhi-zlo; W=2*GAP+2*8.2
cd.ortho_scale=max(H,W)*1.02
if H>=W: scene.render.resolution_y=res; scene.render.resolution_x=int(res*W/H)
else: scene.render.resolution_x=res; scene.render.resolution_y=int(res*H/W)
cam.location=(0,-300,(zlo+zhi)/2); cam.rotation_euler=(math.radians(90),0,0)
for a in angs:
    B.rotation_euler=(0,0,math.radians(-a)); C.rotation_euler=(0,0,math.radians(-a))
    scene.render.filepath=f"{outp}_a{int(a):03d}.png"; bpy.ops.render.render(write_still=True)
    print("RENDERED",scene.render.filepath)
