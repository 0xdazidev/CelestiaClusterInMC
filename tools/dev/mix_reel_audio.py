# 按 DevRecorder 记下的声音日志（<片段>.sounds.txt）离线混出这个片段的音轨（测试客户端静音，系统声音也录不下来）。
#   python3 -I mix_reel_audio.py <片段.sounds.txt> <输出.wav> [时长秒]
# 日志每行：
#   L t x y z fx fy fz ux uy uz          听者位置、朝前、朝上
#   S t id 文件 类别 循环 相对 衰减 衰减距离   新出现的声音（文件是资源路径，如 minecraft:sounds/ambient/weather/rain1.ogg）
#   V t id 音量 音高 x y z               音量 / 音高 / 位置（变了才写）
#   E t id                              停了
# 按原版 OpenAL 的做法：线性衰减（最远 max(音量,1)×衰减距离），单声道按方位左右声像，立体声不做空间化；音高 = 变速。
import sys, os, re, json, subprocess
import numpy as np

SR = 48000
CTRL = 200                       # 包络的控制频率（Hz）
ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
MOD_ASSETS = os.path.join(ROOT, "mod", "src", "main", "resources", "assets")
MC_ASSETS = os.path.expanduser("~/.gradle/caches/forge_gradle/assets")
_index = None
_cache = {}


def vanilla_index():
    global _index
    if _index is None:
        idx = os.path.join(MC_ASSETS, "indexes", "5.json")
        _index = json.load(open(idx))["objects"]
    return _index


def sound_file(res):
    ns, path = res.split(":", 1)                      # celestianail:sounds/fall_roar.ogg
    local = os.path.join(MOD_ASSETS, ns, path)
    if os.path.exists(local): return local
    obj = vanilla_index().get(f"{ns}/{path}")
    if obj is None: return None
    h = obj["hash"]
    return os.path.join(MC_ASSETS, "objects", h[:2], h)


def decode(path):
    if path in _cache: return _cache[path]
    probe = subprocess.run(["ffprobe", "-v", "error", "-select_streams", "a:0", "-show_entries", "stream=channels", "-of", "csv=p=0", path],
                           capture_output=True, text=True).stdout.strip()
    ch = 2 if probe.startswith("2") else 1
    raw = subprocess.run(["ffmpeg", "-v", "error", "-i", path, "-f", "f32le", "-ac", str(ch), "-ar", str(SR), "-"],
                         capture_output=True, check=True, stdin=subprocess.DEVNULL).stdout
    x = np.frombuffer(raw, np.float32).reshape(-1, ch).astype(np.float64)
    _cache[path] = x
    return x


def main():
    log, out = sys.argv[1], sys.argv[2]
    dur_arg = float(sys.argv[3]) if len(sys.argv) > 3 else None
    L, S, V, E = [], {}, {}, {}
    for line in open(log):
        p = line.split()
        if not p or p[0].startswith("#"): continue
        if p[0] == "L": L.append([float(v) for v in p[1:11]])
        elif p[0] == "S":
            S[int(p[2])] = dict(t=float(p[1]), res=p[3], cat=p[4], loop=p[5] == "true", rel=p[6] == "true", att=p[7], dist=float(p[8]))
        elif p[0] == "V": V.setdefault(int(p[2]), []).append([float(p[1])] + [float(v) for v in p[3:8]])
        elif p[0] == "E": E[int(p[2])] = float(p[1])
    if not L: sys.exit("no listener lines")
    L = np.array(L)
    dur = dur_arg or (L[-1, 0] + 0.5)
    n = int(dur * SR)
    mix = np.zeros((n, 2))
    tc = np.arange(0, dur, 1.0 / CTRL)                 # 控制点时刻
    lp = np.stack([np.interp(tc, L[:, 0], L[:, k]) for k in range(1, 4)], 1)
    lf = np.stack([np.interp(tc, L[:, 0], L[:, k]) for k in range(4, 7)], 1)
    lu = np.stack([np.interp(tc, L[:, 0], L[:, k]) for k in range(7, 10)], 1)
    lr = np.cross(lf, lu)                              # 听者右手方向（MC 的镜头：朝前 × 朝上 = 朝右）
    lr /= np.maximum(1e-6, np.linalg.norm(lr, axis=1, keepdims=True))
    used = {}
    for sid, s in S.items():
        if s["cat"] == "music": continue
        f = sound_file(s["res"])
        if f is None: print("  missing", s["res"]); continue
        x = decode(f)
        vs = np.array(V.get(sid, []))
        if len(vs) == 0: continue
        t0, t1 = s["t"], min(E.get(sid, dur), dur)
        if t1 <= t0: continue
        m = (tc >= t0) & (tc < t1)
        if not m.any(): continue
        tt = tc[m]
        vol = np.interp(tt, vs[:, 0], vs[:, 1])
        pit = np.clip(np.interp(tt, vs[:, 0], vs[:, 2]), 0.5, 2.0)
        pos = np.stack([np.interp(tt, vs[:, 0], vs[:, k]) for k in (3, 4, 5)], 1)
        rel = pos if s["rel"] else pos - lp[m]
        d = np.linalg.norm(rel, axis=1)
        g = np.clip(vol, 0, 1)
        if s["att"] == "LINEAR" and not (s["rel"] and d.max() < 1e-3):
            maxd = np.maximum(vol, 1.0) * s["dist"]
            g = g * np.clip(1 - d / maxd, 0, 1)
        if g.max() < 1e-4: continue
        # 控制点 → 采样点
        i0 = int(t0 * SR); i1 = min(n, int(t1 * SR))
        ts = np.arange(i0, i1) / SR
        gs = np.interp(ts, tt, g)
        ps = np.interp(ts, tt, pit)
        src = np.cumsum(ps) - ps[0]                    # 源文件里的采样位置（变速）
        if s["loop"]: src = np.mod(src, len(x))
        ok = src < len(x) - 1
        if not ok.any(): continue
        last = np.nonzero(ok)[0][-1] + 1
        ts, gs, src = ts[:last], gs[:last], src[:last]
        k = src.astype(np.int64); fr = src - k
        y = x[k] * (1 - fr)[:, None] + x[np.minimum(k + 1, len(x) - 1)] * fr[:, None]
        if x.shape[1] == 1 and not (s["rel"] and d.max() < 1e-3) and s["att"] != "NONE":
            dirv = rel / np.maximum(1e-6, d)[:, None]
            pan = np.clip(np.einsum("ij,ij->i", dirv, lr[m]), -1, 1)
            pan_s = np.interp(ts, tt, pan) * 0.85
            lg, rg = np.sqrt(0.5 * (1 - pan_s)), np.sqrt(0.5 * (1 + pan_s))
            y = np.stack([y[:, 0] * lg, y[:, 0] * rg], 1) * np.sqrt(2) * 0.85
        elif x.shape[1] == 1:
            y = np.repeat(y, 2, 1)
        mix[i0:i0 + len(y)] += y * gs[:, None]
        name = s["res"].split("sounds/")[-1]
        used[name] = used.get(name, 0) + 1
    print("  sounds:", ", ".join(f"{k}×{v}" if v > 1 else k for k, v in sorted(used.items())))
    peak = np.percentile(np.abs(mix), 99.95) if mix.any() else 1
    if peak > 0.7: mix *= 0.7 / peak
    mix = np.tanh(mix * 1.2) / np.tanh(1.2) * 0.9
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-f", "f32le", "-ac", "2", "-ar", str(SR), "-i", "-", out],
                   input=mix.astype(np.float32).tobytes(), check=True)


if __name__ == "__main__":
    main()
