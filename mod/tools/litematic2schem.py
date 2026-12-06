#!/usr/bin/env python3
"""
把 Litematica 投影（.litematic）转成 WorldEdit 能读的 Sponge 投影（.schem，第 2 版），顺便按 MachineScanner 的权重数零件。

用法：
  python3 -I litematic2schem.py 输出目录 投影1.litematic [投影2.litematic ...]
  python3 -I litematic2schem.py --stats 投影.litematic ...      # 只数零件，不输出

- 多个区域（region）合并成一个包围盒；方块按区域各自的位置放进去。
- 1.20.2 以后才有的方块（合成器、试炼方块……）换成空气；改过名的（short_grass）换回 1.20.1 的名字。
- 1.20.5 以后的物品格式（count + components）换回 1.20.1 的（Count + 去掉 components），箱子、发射器里的东西还在。
- 实体（村民、傀儡……）一起写进去，WorldEdit 贴的时候加 -e 才会贴出来。
只用标准库（gzip + struct），不需要装别的。
"""
import gzip
import io
import json
import math
import os
import struct
import sys

# ---------------- NBT ----------------
TAG_END, TAG_BYTE, TAG_SHORT, TAG_INT, TAG_LONG, TAG_FLOAT, TAG_DOUBLE, TAG_BYTE_ARRAY, TAG_STRING, TAG_LIST, TAG_COMPOUND, TAG_INT_ARRAY, TAG_LONG_ARRAY = range(13)


class Tag:
    """带类型的值（写回去时要知道原来的类型）。"""
    __slots__ = ("t", "v", "lt")

    def __init__(self, t, v, lt=None):
        self.t, self.v, self.lt = t, v, lt

    def __repr__(self):
        return f"Tag({self.t},{self.v!r})"


def _read(f, t):
    if t == TAG_BYTE: return struct.unpack(">b", f.read(1))[0]
    if t == TAG_SHORT: return struct.unpack(">h", f.read(2))[0]
    if t == TAG_INT: return struct.unpack(">i", f.read(4))[0]
    if t == TAG_LONG: return struct.unpack(">q", f.read(8))[0]
    if t == TAG_FLOAT: return struct.unpack(">f", f.read(4))[0]
    if t == TAG_DOUBLE: return struct.unpack(">d", f.read(8))[0]
    if t == TAG_BYTE_ARRAY:
        n = struct.unpack(">i", f.read(4))[0]
        return f.read(n)
    if t == TAG_STRING:
        n = struct.unpack(">H", f.read(2))[0]
        return f.read(n).decode("utf-8", "replace")
    if t == TAG_LIST:
        lt = f.read(1)[0]
        n = struct.unpack(">i", f.read(4))[0]
        return Tag(TAG_LIST, [Tag(lt, _read(f, lt)) for _ in range(n)], lt)
    if t == TAG_COMPOUND:
        d = {}
        while True:
            ct = f.read(1)[0]
            if ct == TAG_END: break
            n = struct.unpack(">H", f.read(2))[0]
            name = f.read(n).decode("utf-8", "replace")
            d[name] = Tag(ct, _read(f, ct))
        return d
    if t == TAG_INT_ARRAY:
        n = struct.unpack(">i", f.read(4))[0]
        return list(struct.unpack(f">{n}i", f.read(4 * n)))
    if t == TAG_LONG_ARRAY:
        n = struct.unpack(">i", f.read(4))[0]
        return list(struct.unpack(f">{n}q", f.read(8 * n)))
    raise ValueError(f"bad tag {t}")


def read_nbt(path):
    with gzip.open(path, "rb") as g:
        f = io.BytesIO(g.read())
    t = f.read(1)[0]
    n = struct.unpack(">H", f.read(2))[0]
    f.read(n)
    return _read(f, t)


def _write(f, t, v):
    if t == TAG_BYTE: f.write(struct.pack(">b", v))
    elif t == TAG_SHORT: f.write(struct.pack(">h", v))
    elif t == TAG_INT: f.write(struct.pack(">i", v))
    elif t == TAG_LONG: f.write(struct.pack(">q", v))
    elif t == TAG_FLOAT: f.write(struct.pack(">f", v))
    elif t == TAG_DOUBLE: f.write(struct.pack(">d", v))
    elif t == TAG_BYTE_ARRAY:
        f.write(struct.pack(">i", len(v))); f.write(bytes(v))
    elif t == TAG_STRING:
        b = v.encode("utf-8"); f.write(struct.pack(">H", len(b))); f.write(b)
    elif t == TAG_LIST:
        items = v.v
        lt = v.lt if v.lt is not None else (items[0].t if items else TAG_END)
        f.write(bytes([lt])); f.write(struct.pack(">i", len(items)))
        for it in items: _write(f, lt, it.v)
    elif t == TAG_COMPOUND:
        for k, tv in v.items():
            f.write(bytes([tv.t])); b = k.encode("utf-8"); f.write(struct.pack(">H", len(b))); f.write(b)
            _write(f, tv.t, tv.v)
        f.write(bytes([TAG_END]))
    elif t == TAG_INT_ARRAY:
        f.write(struct.pack(">i", len(v))); f.write(struct.pack(f">{len(v)}i", *v))
    elif t == TAG_LONG_ARRAY:
        f.write(struct.pack(">i", len(v))); f.write(struct.pack(f">{len(v)}q", *v))


def write_nbt(path, name, root):
    f = io.BytesIO()
    f.write(bytes([TAG_COMPOUND])); b = name.encode(); f.write(struct.pack(">H", len(b))); f.write(b)
    _write(f, TAG_COMPOUND, root)
    with gzip.open(path, "wb") as g:
        g.write(f.getvalue())


def val(tag):
    """Tag → 普通 Python 值（只读时用）。"""
    if isinstance(tag, Tag):
        if tag.t == TAG_LIST: return [val(x) for x in tag.v.v] if isinstance(tag.v, Tag) else [val(x) for x in tag.v]
        if tag.t == TAG_COMPOUND: return {k: val(x) for k, x in tag.v.items()}
        return tag.v
    if isinstance(tag, dict): return {k: val(x) for k, x in tag.items()}
    return tag


# ---------------- 零件（和 MachineScanner 一致） ----------------
TYPES = [
    ("活塞", 2.0, {"minecraft:piston", "minecraft:sticky_piston"}),
    ("侦测器", 2.0, {"minecraft:observer"}),
    ("漏斗", 1.5, {"minecraft:hopper"}),
    ("比较器", 1.0, {"minecraft:comparator"}),
    ("中继器", 0.5, {"minecraft:repeater"}),
    ("发射器/投掷器", 1.0, {"minecraft:dispenser", "minecraft:dropper"}),
    ("粘液/蜂蜜块", 1.0, {"minecraft:slime_block", "minecraft:honey_block"}),
    ("红石粉", 0.2, {"minecraft:redstone_wire"}),
    ("TNT", 3.0, {"minecraft:tnt"}),
    ("红石火把", 0.3, {"minecraft:redstone_torch", "minecraft:redstone_wall_torch"}),
    ("动力/探测/激活铁轨", 0.3, {"minecraft:powered_rail", "minecraft:detector_rail", "minecraft:activator_rail"}),
]
PART = {}
for i, (_, w, names) in enumerate(TYPES):
    for n in names: PART[n] = (i, w)

# 1.20.1 没有的方块（换成空气）和改了名的
NEWER = ("crafter", "trial_spawner", "vault", "heavy_core", "copper_bulb", "copper_grate", "copper_door", "copper_trapdoor",
         "chiseled_copper", "tuff_", "polished_tuff", "chiseled_tuff", "pale_", "creaking", "resin", "eyeblossom", "leaf_litter",
         "wildflowers", "bush", "firefly_bush", "cactus_flower", "dried_ghast", "test_block", "test_instance", "copper_chest",
         "copper_golem_statue", "lightning_rod_", "shelf", "copper_bars", "copper_chain", "copper_lantern", "copper_torch")
RENAMED = {"minecraft:short_grass": "minecraft:grass"}


def state_string(entry):
    name = entry["Name"]
    props = entry.get("Properties") or {}
    name = RENAMED.get(name, name)
    base = name.split(":", 1)[1]
    if any(base.startswith(p) for p in NEWER):
        return "minecraft:air", name
    if props:
        return name + "[" + ",".join(f"{k}={v}" for k, v in sorted(props.items())) + "]", None
    return name, None


def unpack(longs, bits, count):
    """Litematica 的位数组：条目可以跨两个 long。"""
    out = [0] * count
    mask = (1 << bits) - 1
    for i in range(count):
        start = i * bits
        li, off = start >> 6, start & 63
        v = (longs[li] & 0xFFFFFFFFFFFFFFFF) >> off
        if off + bits > 64:
            v |= (longs[li + 1] & 0xFFFFFFFFFFFFFFFF) << (64 - off)
        out[i] = v & mask
    return out


def fix_item(item):
    """1.20.5+ 的物品（count + components）→ 1.20.1（Count，去掉 components）。item 是 dict[str, Tag]。"""
    if "count" in item and "Count" not in item:
        c = item.pop("count").v
        item["Count"] = Tag(TAG_BYTE, max(1, min(127, int(c))))
    item.pop("components", None)
    return item


def fix_block_entity(be):
    for key in ("Items",):
        if key in be and be[key].t == TAG_LIST:
            for it in be[key].v.v:
                if it.t == TAG_COMPOUND: fix_item(it.v)
    if "item" in be and be["item"].t == TAG_COMPOUND:     # 1.20.5+ 的单物品（唱片机之类）
        fix_item(be["item"].v)
    be.pop("components", None)
    return be


def load(path):
    root = read_nbt(path)
    meta = val(root.get("Metadata", Tag(TAG_COMPOUND, {})))
    dv = root["MinecraftDataVersion"].v if "MinecraftDataVersion" in root else 0
    regions = []
    for rname, rt in root["Regions"].v.items():
        r = rt.v
        pos = val(r["Position"]); size = val(r["Size"])
        sx, sy, sz = size["x"], size["y"], size["z"]
        ox = pos["x"] + (sx + 1 if sx < 0 else 0)
        oy = pos["y"] + (sy + 1 if sy < 0 else 0)
        oz = pos["z"] + (sz + 1 if sz < 0 else 0)
        ax, ay, az = abs(sx), abs(sy), abs(sz)
        palette = val(r["BlockStatePalette"])
        bits = max(2, math.ceil(math.log2(len(palette)))) if len(palette) > 1 else 2
        idx = unpack(r["BlockStates"].v, bits, ax * ay * az)
        tes = [t.v for t in r["TileEntities"].v.v] if "TileEntities" in r else []
        ents = [t.v for t in r["Entities"].v.v] if "Entities" in r else []
        regions.append(dict(name=rname, origin=(ox, oy, oz), pos=(pos["x"], pos["y"], pos["z"]), size=(ax, ay, az), palette=palette, idx=idx, tes=tes, ents=ents))
    return dict(meta=meta, dv=dv, regions=regions)


def stats(sch):
    counts = [0] * len(TYPES)
    S = 0.0
    total = 0
    lo = [1 << 30] * 3; hi = [-(1 << 30)] * 3
    for r in sch["regions"]:
        names = [p["Name"] for p in r["palette"]]
        hist = {}
        for v in r["idx"]:
            hist[v] = hist.get(v, 0) + 1
        for v, n in hist.items():
            name = names[v] if v < len(names) else "minecraft:air"
            if name in ("minecraft:air", "minecraft:cave_air", "minecraft:void_air"): continue
            total += n
            if name in PART:
                i, w = PART[name]
                counts[i] += n
                S += n * w
        for a in range(3):
            lo[a] = min(lo[a], r["origin"][a]); hi[a] = max(hi[a], r["origin"][a] + r["size"][a])
    size = tuple(hi[a] - lo[a] for a in range(3))
    return dict(S=S, counts=counts, blocks=total, size=size, villagers=sum(1 for r in sch["regions"] for e in r["ents"] if "villager" in str(e.get("id", Tag(8, "")).v)))


def convert(sch, out_path):
    lo = [min(r["origin"][a] for r in sch["regions"]) for a in range(3)]
    hi = [max(r["origin"][a] + r["size"][a] for r in sch["regions"]) for a in range(3)]
    W, H, L = (hi[a] - lo[a] for a in range(3))
    grid = bytearray()  # 先用 int 列表
    cells = [0] * (W * H * L)          # 0 = 空气
    pal = {"minecraft:air": 0}
    dropped = {}
    bes = []
    ents = []
    for r in sch["regions"]:
        ox, oy, oz = (r["origin"][a] - lo[a] for a in range(3))
        ax, ay, az = r["size"]
        local = []
        for p in r["palette"]:
            s, drop = state_string(p)
            if drop: dropped[drop] = dropped.get(drop, 0) + 1
            if s not in pal: pal[s] = len(pal)
            local.append(pal[s])
        idx = r["idx"]
        i = 0
        for y in range(ay):
            for z in range(az):
                for x in range(ax):
                    v = idx[i]; i += 1
                    g = local[v] if v < len(local) else 0
                    if g == 0: continue
                    cells[(x + ox) + (z + oz) * W + (y + oy) * W * L] = g
        for te in r["tes"]:
            te = dict(te)
            x, y, z = te.pop("x").v + ox, te.pop("y").v + oy, te.pop("z").v + oz
            st = cells[x + z * W + y * W * L]
            if st == 0: continue
            sname = next(k for k, v in pal.items() if v == st).split("[")[0]
            be = fix_block_entity(te)
            be.pop("id", None)
            be["Id"] = Tag(TAG_STRING, BE_ID.get(sname.split(":")[1], sname))
            be["Pos"] = Tag(TAG_INT_ARRAY, [x, y, z])
            bes.append(Tag(TAG_COMPOUND, be))
        for e in r["ents"]:
            e = dict(e)
            pos = [t.v for t in e["Pos"].v.v]
            # Litematica 的实体坐标相对区域的 Position（不是最小角：区域尺寸是负的时候坐标也是负的）；方块实体才相对最小角
            npos = [pos[a] + r["pos"][a] - lo[a] for a in range(3)]
            e.pop("UUID", None)
            eid = e.pop("id").v if "id" in e else None
            if eid is None: continue
            for k in ("HandItems", "ArmorItems", "Inventory"):
                if k in e and e[k].t == TAG_LIST:
                    for it in e[k].v.v:
                        if it.t == TAG_COMPOUND: fix_item(it.v)
            e["Id"] = Tag(TAG_STRING, eid)
            e["Pos"] = Tag(TAG_LIST, Tag(TAG_LIST, [Tag(TAG_DOUBLE, float(c)) for c in npos], TAG_DOUBLE), TAG_DOUBLE)
            ents.append(Tag(TAG_COMPOUND, e))
    data = bytearray()
    for v in cells:
        while v & ~0x7F:
            data.append((v & 0x7F) | 0x80); v >>= 7
        data.append(v)
    root = {
        "Version": Tag(TAG_INT, 2),
        "DataVersion": Tag(TAG_INT, 3465),          # 1.20.1
        "Width": Tag(TAG_SHORT, W), "Height": Tag(TAG_SHORT, H), "Length": Tag(TAG_SHORT, L),
        "Offset": Tag(TAG_INT_ARRAY, [0, 0, 0]),
        "PaletteMax": Tag(TAG_INT, len(pal)),
        "Palette": Tag(TAG_COMPOUND, {k: Tag(TAG_INT, v) for k, v in pal.items()}),
        "BlockData": Tag(TAG_BYTE_ARRAY, bytes(data)),
        "BlockEntities": Tag(TAG_LIST, Tag(TAG_LIST, bes, TAG_COMPOUND), TAG_COMPOUND),
        "Entities": Tag(TAG_LIST, Tag(TAG_LIST, ents, TAG_COMPOUND), TAG_COMPOUND),
        "Metadata": Tag(TAG_COMPOUND, {"WEOffsetX": Tag(TAG_INT, 0), "WEOffsetY": Tag(TAG_INT, 0), "WEOffsetZ": Tag(TAG_INT, 0)}),
    }
    write_nbt(out_path, "Schematic", root)
    return dict(size=(W, H, L), palette=len(pal), block_entities=len(bes), entities=len(ents), dropped=dropped)


# 方块实体 id（大多数和方块同名）
BE_ID = {"chest": "minecraft:chest", "trapped_chest": "minecraft:trapped_chest", "hopper": "minecraft:hopper", "dispenser": "minecraft:dispenser",
         "dropper": "minecraft:dropper", "comparator": "minecraft:comparator", "furnace": "minecraft:furnace", "barrel": "minecraft:barrel",
         "piston_head": "minecraft:piston", "moving_piston": "minecraft:piston", "observer": "minecraft:observer"}
for c in ("white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black", ""):
    BE_ID[(c + "_" if c else "") + "shulker_box"] = "minecraft:shulker_box"
for w in ("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "bamboo", "crimson", "warped"):
    BE_ID[w + "_sign"] = "minecraft:sign"; BE_ID[w + "_wall_sign"] = "minecraft:sign"
    BE_ID[w + "_hanging_sign"] = "minecraft:hanging_sign"; BE_ID[w + "_wall_hanging_sign"] = "minecraft:hanging_sign"


def main(argv):
    only_stats = bool(argv) and argv[0] == "--stats"
    split = bool(argv) and argv[0] == "--split"       # 每个区域单独输出一个投影（世界吞噬者的两个站台要分开放）
    if only_stats or split: argv = argv[1:]
    if only_stats:
        out_dir, files = None, argv
    else:
        out_dir, files = argv[0], argv[1:]
        os.makedirs(out_dir, exist_ok=True)
    if split:
        for p in files:
            sch = load(p)
            base = os.path.splitext(os.path.basename(p))[0]
            safe = "".join(ch if ch.isalnum() or ch in "-_" else "_" for ch in base).strip("_").lower()
            lo = [min(r["origin"][a] for r in sch["regions"]) for a in range(3)]
            for i, r in enumerate(sch["regions"]):
                info = convert(dict(meta=sch["meta"], dv=sch["dv"], regions=[r]), os.path.join(out_dir, f"{safe}__r{i}.schem"))
                print(f"{safe}__r{i}: 区域 {r['name']}  相对位置 {[r['origin'][a] - lo[a] for a in range(3)]}  尺寸 {info['size']}  实体 {info['entities']}")
        return
    results = []
    for p in files:
        sch = load(p)
        st = stats(sch)
        row = dict(file=os.path.basename(p), name=sch["meta"].get("Name"), author=sch["meta"].get("Author"), dv=sch["dv"], **st)
        if out_dir:
            base = os.path.splitext(os.path.basename(p))[0]
            safe = "".join(ch if ch.isalnum() or ch in "-_" else "_" for ch in base).strip("_").lower()
            info = convert(sch, os.path.join(out_dir, safe + ".schem"))
            row.update(schem=safe, **{"schem_" + k: v for k, v in info.items()})
        results.append(row)
        parts = " · ".join(f"{TYPES[i][0]} {n}" for i, n in enumerate(st["counts"]) if n)
        print(f"{row['file'][:52]:52s} 尺寸 {st['size']}  方块 {st['blocks']:6d}  规模 S = {st['S']:7.1f}  村民 {st['villagers']}  | {parts}")
        if out_dir and row.get("schem_dropped"):
            print("   换成空气：", row["schem_dropped"])
    print(json.dumps(results, ensure_ascii=False, default=str), file=sys.stderr)


if __name__ == "__main__":
    main(sys.argv[1:])
