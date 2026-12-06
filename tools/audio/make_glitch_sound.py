# 圣土块冒出来时的电流杂音（"呲呲"两三下）：比特压缩的白噪声 + 嗡嗡的方波，随机断续
# python3 -I make_glitch_sound.py <sounds 目录>（需要 numpy、soundfile；和 make_sounds.py 一样输出单声道 Ogg Vorbis）
import sys, os
import numpy as np
import soundfile as sf

out = sys.argv[1]
SR = 44100
rng = np.random.default_rng(42)
n = int(SR * 0.62)
t = np.arange(n) / SR
sig = np.zeros(n)
# 三下"呲"：每下 40–110 ms，中间有断续
starts = [0.0, 0.16, 0.30, 0.43]
for i, s0 in enumerate(starts):
    d = rng.uniform(0.04, 0.11)
    a, b = int(s0 * SR), min(n, int((s0 + d) * SR))
    seg = rng.normal(0, 1, b - a)
    seg = np.round(seg * 3) / 3                          # 比特压缩，听起来"数字"
    hold = rng.integers(3, 9)                            # 降采样（采样保持）
    seg = np.repeat(seg[::hold], hold)[:b - a]
    buzz = np.sign(np.sin(2 * np.pi * rng.uniform(70, 140) * t[a:b]))
    gate = (rng.random(b - a) > 0.15).astype(float)
    gate = np.repeat(gate[::200], 200)[:b - a]           # 每 4.5 ms 随机断一下
    env = np.minimum(1, np.minimum(np.arange(b - a) / 60, (b - a - np.arange(b - a)) / 300))
    sig[a:b] += (0.55 * seg + 0.35 * buzz) * gate * env * (1.0 - 0.18 * i)
# 高通一下去掉闷声（一阶差分），归一化
sig = np.append(sig[0], np.diff(sig) * 0.6 + sig[1:] * 0.4)
sig = sig / np.max(np.abs(sig)) * 0.7
sf.write(os.path.join(out, 'sanct_glitch.ogg'), sig.astype(np.float32), SR, format='OGG', subtype='VORBIS')
print('ok')
