# 把专用服务器生成的世界复制成单人存档，打开作弊、创造模式、固定白天
import sys, shutil, os, nbtlib
src, dst = sys.argv[1], sys.argv[2]
if os.path.exists(dst): shutil.rmtree(dst)
shutil.copytree(src, dst, ignore=shutil.ignore_patterns("session.lock"))
f = nbtlib.load(os.path.join(dst, "level.dat"))
d = f["Data"]
d["allowCommands"] = nbtlib.Byte(1)
d["GameType"] = nbtlib.Int(1)
d["LevelName"] = nbtlib.String("nailtest")
d["DayTime"] = nbtlib.Long(6000)
gr = d.get("GameRules")
if gr is not None:
    gr["doDaylightCycle"] = nbtlib.String("false")
    gr["doWeatherCycle"] = nbtlib.String("false")
f.save()
print("prepared", dst, "allowCommands", d["allowCommands"], "GameType", d["GameType"])
