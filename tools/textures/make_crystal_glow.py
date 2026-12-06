# 晶体辉光贴图（加色混合用，亮度预乘进 RGB，alpha 恒为 1）
# 原版 position_tex_color 着色器会丢弃 alpha < 0.1 的像素，柔光的外圈如果放在 alpha 里会被整圈切掉、留下一道硬边，
# 所以亮度放在灰度里，alpha 恒为 255；用的时候顶点 alpha 也给 1，强度乘进顶点颜色。
# python3 -I make_crystal_glow.py <assets/celestianail 目录>
#
# 衰减曲线像真实的泛光：中心很亮（会被天钉挡住），往外是一条很长、很缓的尾巴，
# 没有 glow.png 那种"一圈之内亮、出圈就没了"的平台，叠在夜空上不会像一个半透明的圆泡。
#   a(r) = 2 × [1/(1+(r/0.18)²) − 边缘值] / (1 − 边缘值)，r 是到中心的距离（贴图边缘 r=1），0.8 以外再平滑收到 0。
import sys, os
import numpy as np
from PIL import Image

root = sys.argv[1]
N = 256
y, x = np.mgrid[0:N, 0:N]
r = np.hypot(x - (N - 1) / 2, y - (N - 1) / 2) / (N / 2)
lor = lambda v: 1 / (1 + (v / 0.18) ** 2)
edge = lor(1.0)
a = 2.0 * (lor(r) - edge) / (1 - edge)
t = np.clip((r - 0.8) / 0.2, 0, 1)
a *= 1 - t * t * (3 - 2 * t)
a = np.clip(a, 0, 1)
img = np.zeros((N, N, 4), np.uint8)
img[..., :3] = np.round(a * 255).astype(np.uint8)[..., None]
img[..., 3] = 255
out = os.path.join(root, "textures", "fx", "crystal_glow.png")
Image.fromarray(img, "RGBA").save(out)
print(out, "alpha along radius:", [int(img[N // 2, N // 2 + k, 0]) for k in range(0, N // 2, 16)])
