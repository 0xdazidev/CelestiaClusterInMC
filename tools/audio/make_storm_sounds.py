# 灾变的环境声（合成，无缝循环）：
#   storm_wind.ogg   呼啸的大风（沙尘暴 / 暴风雪）：带通噪声 + 一阵一阵的起伏 + 随风速变化的哨音
#   tornado_roar.ogg 龙卷风的轰鸣：很低的隆隆声（像远处的货运列车）+ 缓慢的颤动
#   rift_drone.ogg   浓雾里的低鸣：几个略微失谐的低音互相拍频 + 很远的、倒放似的气声
#   rift_slip.ogg    时空错位的一声：倒放的"吸气"加一下低频的闷响（不循环）
# 用 numpy 合成 wav，再用 ffmpeg 自带的 vorbis 编码器转成 ogg（这台机器的 ffmpeg 没有 libvorbis，Python 也没装 soundfile）：python3 -I make_storm_sounds.py <sounds 目录>
import sys, os, wave, subprocess, tempfile
import numpy as np

out = sys.argv[1]
SR = 44100


def onepole(x, a):
    y = np.empty_like(x); acc = 0.0
    for i in range(len(x)):
        acc += a * (x[i] - acc); y[i] = acc
    return y


def norm(x, peak=0.7):
    return x / (np.max(np.abs(x)) + 1e-9) * peak


def loop(sig, d, x):
    m = int(SR * d); k = int(SR * x)
    fade = np.linspace(0, 1, k)[:, None]
    lp = sig[:m].copy()
    lp[:k] = sig[:k] * fade + sig[m:m + k] * (1 - fade)
    return lp


def save(name, sig, peak=0.7):
    sig = norm(sig, peak)
    pcm = (np.clip(sig, -1, 1) * 32767).astype('<i2')
    tmp = os.path.join(tempfile.gettempdir(), name + '.wav')
    with wave.open(tmp, 'wb') as w:
        w.setnchannels(2); w.setsampwidth(2); w.setframerate(SR); w.writeframes(pcm.tobytes())
    subprocess.run(['ffmpeg', '-y', '-loglevel', 'error', '-i', tmp, '-c:a', 'vorbis', '-strict', '-2', '-q:a', '5', os.path.join(out, name + '.ogg')], check=True)
    os.remove(tmp)


def bandnoise(r, n, lo, hi):
    w = r.normal(0, 1, n)
    return onepole(w, hi) - onepole(w, lo)


# ---- storm_wind ----
D, X = 16.0, 2.0
n = int(SR * (D + X)); t = np.arange(n) / SR
chs = []
for seed in (11, 12):
    r = np.random.default_rng(seed)
    gust = 0.55 + 0.25 * np.sin(2 * np.pi * t / 5.3 + r.uniform(0, 6)) + 0.2 * np.sin(2 * np.pi * t / 2.1 + r.uniform(0, 6))
    body = norm(bandnoise(r, n, 0.004, 0.06), 1.0)
    hiss = norm(bandnoise(r, n, 0.08, 0.5), 1.0)
    # 哨音：窄带噪声，中心频率随阵风滑动
    f = 420 + 260 * gust + 60 * np.sin(2 * np.pi * t / 1.3 + r.uniform(0, 6))
    ph = np.cumsum(2 * np.pi * f / SR)
    whistle = np.sin(ph) * norm(onepole(np.abs(r.normal(0, 1, n)), 0.0008), 1.0)
    chs.append((0.9 * body + 0.22 * hiss * gust + 0.10 * whistle * gust ** 2) * (0.5 + 0.5 * gust))
save('storm_wind', loop(np.stack(chs, -1), D, X), 0.65)

# ---- tornado_roar ----
D, X = 12.0, 2.0
n = int(SR * (D + X)); t = np.arange(n) / SR
chs = []
for seed in (21, 22):
    r = np.random.default_rng(seed)
    low = norm(onepole(onepole(r.normal(0, 1, n), 0.012), 0.012), 1.0)
    sub = norm(onepole(r.normal(0, 1, n), 0.003), 1.0)
    trem = 0.75 + 0.25 * np.sin(2 * np.pi * 7.5 * t + 2 * np.sin(2 * np.pi * t / 3.1 + r.uniform(0, 6)))
    swell = 0.8 + 0.2 * np.sin(2 * np.pi * t / 4.0 + r.uniform(0, 6))
    mid = norm(bandnoise(r, n, 0.01, 0.05), 1.0)
    chs.append((0.75 * low * trem + 0.5 * sub + 0.18 * mid) * swell)
save('tornado_roar', loop(np.stack(chs, -1), D, X), 0.75)

# ---- rift_drone ----
D, X = 20.0, 3.0
n = int(SR * (D + X)); t = np.arange(n) / SR
chs = []
for seed, det in ((31, 0.0), (32, 0.37)):
    r = np.random.default_rng(seed)
    s = np.zeros(n)
    for f, a in ((55.0, 1.0), (55.6 + det, 0.9), (82.4, 0.5), (110.3 - det, 0.35), (164.9, 0.12)):
        s += a * np.sin(2 * np.pi * f * t + r.uniform(0, 6))
    s *= 0.6 + 0.4 * np.sin(2 * np.pi * t / 10.0 + r.uniform(0, 6))
    breath = norm(bandnoise(r, n, 0.02, 0.12), 1.0)
    env = np.clip(np.sin(2 * np.pi * t / 6.7 + r.uniform(0, 6)), 0, 1) ** 3
    chs.append(norm(s, 1.0) * 0.8 + 0.25 * breath * env)
save('rift_drone', loop(np.stack(chs, -1), D, X), 0.6)

# ---- rift_slip ----
D = 1.6
n = int(SR * D); t = np.arange(n) / SR
chs = []
for seed in (41, 42):
    r = np.random.default_rng(seed)
    rise = (t / 1.1) ** 3 * (t < 1.1)                                   # 倒放似的吸气：越来越响，突然切断
    air = norm(bandnoise(r, n, 0.03, 0.3), 1.0) * rise
    tone = np.sin(2 * np.pi * (180 + 500 * (t / 1.1) ** 2) * t) * rise * 0.3
    tt = np.clip(t - 1.1, 0, None)
    thud = np.sin(2 * np.pi * 48 * tt) * np.exp(-tt * 9) * (t >= 1.1)
    chs.append(0.8 * air + tone + 1.2 * thud)
save('rift_slip', np.stack(chs, -1), 0.8)
print('ok')
