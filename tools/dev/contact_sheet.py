# 把几张游戏截图拼成一张带标题的对比图（发给用户验收用）。
# /usr/local/bin/python3 -I contact_sheet.py <输出.jpg> <列数> <图片=标题> [<图片=标题> ...]
import sys
from PIL import Image, ImageDraw, ImageFont

out, cols = sys.argv[1], int(sys.argv[2])
items = [a.split('=', 1) for a in sys.argv[3:]]
W = 960
font = None
for path in ('/System/Library/Fonts/PingFang.ttc', '/System/Library/Fonts/STHeiti Medium.ttc', '/System/Library/Fonts/Hiragino Sans GB.ttc'):
    try:
        font = ImageFont.truetype(path, 30)
        break
    except OSError:
        pass
tiles = []
for path, title in items:
    im = Image.open(path).convert('RGB')
    im = im.resize((W, round(im.height * W / im.width)), Image.LANCZOS)
    d = ImageDraw.Draw(im)
    box = d.textbbox((0, 0), title, font=font)
    d.rectangle((0, 0, box[2] + 28, box[3] + 22), fill=(0, 0, 0))
    d.text((14, 8), title, fill=(255, 255, 255), font=font)
    tiles.append(im)
rows = (len(tiles) + cols - 1) // cols
H = max(t.height for t in tiles)
sheet = Image.new('RGB', (cols * W + (cols - 1) * 6, rows * H + (rows - 1) * 6), (20, 20, 20))
for i, t in enumerate(tiles):
    sheet.paste(t, ((i % cols) * (W + 6), (i // cols) * (H + 6)))
sheet.save(out, quality=88)
print(out, sheet.size)
