# blender -b nail.blend -P export_glb.py -- <outdir>
import bpy, sys, os, bmesh
argv = sys.argv[sys.argv.index("--") + 1:]; outdir = argv[0]
scn = bpy.context.scene
for name in ("CelestiaNail_Complete", "CelestiaNail_Broken"):
    o = bpy.data.objects[name]
    me = o.data
    bm = bmesh.new(); bm.from_mesh(me)
    nm = sum(1 for e in bm.edges if not e.is_manifold and not e.is_boundary)
    zero = sum(1 for f in bm.faces if f.calc_area() < 1e-9)
    print("CHECK", name, "verts", len(me.vertices), "tris", sum(len(p.vertices) - 2 for p in me.polygons), "nonmanifold(non-boundary)", nm, "zero-area", zero, "mats", [m.name for m in me.materials])
    bm.free()
    for ob in scn.objects: ob.select_set(ob == o)
    bpy.context.view_layer.objects.active = o
    o.location = (0, 0, 0); o.rotation_mode = 'XYZ'; o.rotation_euler = (0, 0, 0)
    fp = os.path.join(outdir, name + ".glb")
    bpy.ops.export_scene.gltf(filepath=fp, export_format='GLB', use_selection=True, export_yup=True,
                              export_texcoords=True, export_normals=True, export_tangents=True, export_materials='EXPORT',
                              export_image_format='AUTO', export_extras=False, export_animations=False)
    print("EXPORTED", fp, os.path.getsize(fp))
