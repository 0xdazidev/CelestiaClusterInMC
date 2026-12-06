import bpy, sys
argv = sys.argv[sys.argv.index("--") + 1:]
bpy.ops.wm.read_factory_settings(use_empty=True)
for f in argv[:-1]: bpy.ops.import_scene.gltf(filepath=f)
for o in bpy.context.scene.objects: print("OBJ", o.name, o.type, o.parent.name if o.parent else None)
bpy.ops.wm.save_as_mainfile(filepath=argv[-1])
