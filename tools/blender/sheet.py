from PIL import Image, ImageDraw, ImageFont
import sys
R='renders/'; out=sys.argv[1]
F=lambda s: ImageFont.truetype('/System/Library/Fonts/Hiragino Sans GB.ttc', s)
W=2336; pad=12
rows=[("整体（正交视图）", [(f"fin_full_a{a:03d}.png", f"{a}°") for a in (0,45,90,180)]),
      ("冠部特写", [("fin_crown_a000.png","0°"),("fin_crown_a090.png","90°")]),
      ("底部尖端特写", [("fin_tip_a000.png","0°"),("fin_tip_a090.png","90°")])]
blocks=[]
for title, items in rows:
    ims=[Image.open(R+f).convert("RGB") for f,_ in items]
    n=len(ims); w=(W-(n-1)*pad)//n
    ims=[i.resize((w,int(i.height*w/i.width)),Image.LANCZOS) for i in ims]
    h=max(i.height for i in ims)
    b=Image.new("RGB",(W,h+56),"white"); d=ImageDraw.Draw(b)
    d.text((4,8),title,font=F(30),fill=(30,30,30))
    x=0
    for im,(f,lab) in zip(ims,items):
        b.paste(im,(x,52)); dd=ImageDraw.Draw(b)
        dd.text((x+10,60),lab,font=F(26),fill=(255,255,255))
        dd.text((x+w*0.17,60),"原版（破损）",font=F(26),fill=(255,255,255))
        dd.text((x+w*0.62,60),"复原版（完整）",font=F(26),fill=(255,255,255))
        x+=w+pad
    blocks.append(b)
head=Image.new("RGB",(W,80),"white"); ImageDraw.Draw(head).text((4,14),"天钉 CelestiaClusterBig_01 复原对比：每格左为原版破损形态，右为复原完整版",font=F(36),fill=(0,0,0))
H=head.height+sum(b.height+pad for b in blocks)
s=Image.new("RGB",(W,H),"white"); s.paste(head,(0,0)); y=head.height
for b in blocks: s.paste(b,(0,y)); y+=b.height+pad
s.save(out); print(out,s.size)
