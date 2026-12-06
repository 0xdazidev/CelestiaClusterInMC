# 圣土化荒原的风（无缝循环 20 秒，立体声）：褐噪声低通 + 缓慢的阵风起伏 + 很轻的高频沙沙声，首尾交叉淡化接成循环
# python3 -I make_wind_sound.py <sounds 目录>（需要 numpy、soundfile）
import sys, os
import numpy as np
import soundfile as sf

out = sys.argv[1]
SR = 44100
D = 20.0
X = 2.0                                   # 交叉淡化的长度
n = int(SR * (D + X))
rng = np.random.default_rng(7)


def onepole(x, a):
    y = np.empty_like(x); acc = 0.0
    for i in range(len(x)):
        acc += a * (x[i] - acc); y[i] = acc
    return y


def channel(seed):
    r = np.random.default_rng(seed)
    white = r.normal(0, 1, n)
    brown = np.cumsum(white); brown -= onepole(brown, 0.0005)          # 去掉直流漂移
    low = onepole(brown, 0.02)
    low /= np.max(np.abs(low)) + 1e-9
    hiss = onepole(r.normal(0, 1, n), 0.35) - onepole(r.normal(0, 1, n), 0.05)
    hiss /= np.max(np.abs(hiss)) + 1e-9
    t = np.arange(n) / SR
    gust = 0.55 + 0.30 * np.sin(2 * np.pi * t / 7.3 + r.uniform(0, 6)) + 0.15 * np.sin(2 * np.pi * t / 2.9 + r.uniform(0, 6))
    return (0.85 * low + 0.12 * hiss * gust) * gust


sig = np.stack([channel(1), channel(2)], -1)
m = int(SR * D); x = int(SR * X)
fade = np.linspace(0, 1, x)[:, None]
loop = sig[:m].copy()
loop[:x] = sig[:x] * fade + sig[m:m + x] * (1 - fade)                # 结尾接回开头
loop = loop / np.max(np.abs(loop)) * 0.6
sf.write(os.path.join(out, 'sanct_wind.ogg'), loop.astype(np.float32), SR, format='OGG', subtype='VORBIS')
print('ok')
