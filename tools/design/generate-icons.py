"""Reproducible original UI icons. PNG exports work in both native uni-app x and web previews."""
from pathlib import Path
from PIL import Image,ImageDraw
import math
root=Path(__file__).resolve().parents[2]/'app/static/icons'
root.mkdir(parents=True,exist_ok=True)
S=12
colors={'green':'#31974C','ink':'#1C2B20','muted':'#69786C','white':'#FFFFFF'}
def bezier(a,b,c,d):
 return [((1-t)**3*a[0]+3*(1-t)**2*t*b[0]+3*(1-t)*t*t*c[0]+t**3*d[0],(1-t)**3*a[1]+3*(1-t)**2*t*b[1]+3*(1-t)*t*t*c[1]+t**3*d[1]) for t in [n/30 for n in range(31)]]
for tone,color in colors.items():
 for name in ('leaf','home','book','chart','shield','clock','check','chevron','back','close','apps','lock','sun','info','phone','game'):
  im=Image.new('RGBA',(24*S,24*S));d=ImageDraw.Draw(im);w=round(1.65*S)
  def line(points):
   points=[(round(x*S),round(y*S)) for x,y in points];d.line(points,fill=color,width=w,joint='curve')
   for x,y in (points[0],points[-1]):d.ellipse((x-w/2,y-w/2,x+w/2,y+w/2),fill=color)
  def circle(x,y,r):d.ellipse(((x-r)*S,(y-r)*S,(x+r)*S,(y+r)*S),outline=color,width=w)
  def rect(x,y,a,b,r=1):d.rounded_rectangle((x*S,y*S,a*S,b*S),radius=r*S,outline=color,width=w)
  if name=='leaf':line(bezier((4,18),(1,9),(10,2),(21,3))+bezier((21,3),(21,14),(14,22),(4,18)));line([(3,21),(13,11)])
  elif name=='home':line([(3,10),(12,3),(21,10)]);line([(5,9),(5,21),(10,21),(10,14),(14,14),(14,21),(19,21),(19,9)])
  elif name=='book':line([(12,6),(12,21)]);line([(12,6),(7,3),(3,5),(3,19),(8,18),(12,21),(16,18),(21,19),(21,5),(17,3),(12,6)])
  elif name=='chart':rect(3,12,7,21);rect(10,7,14,21);rect(17,3,21,21)
  elif name=='shield':line([(12,2),(21,6),(20,13),(18,18),(12,22),(6,18),(4,13),(3,6),(12,2)]);line([(8,12),(11,15),(16,9)])
  elif name=='clock':circle(12,12,9);line([(12,6),(12,12),(16,14)])
  elif name=='check':line([(5,12),(10,17),(20,7)])
  elif name=='chevron':line([(9,5),(16,12),(9,19)])
  elif name=='back':line([(14,5),(7,12),(14,19)]);line([(7,12),(21,12)])
  elif name=='close':line([(6,6),(18,18)]);line([(18,6),(6,18)])
  elif name=='apps':
   for x in (3,14):
    for y in (3,14):rect(x,y,x+7,y+7,2)
  elif name=='lock':rect(5,10,19,21,3);line([(8,10),(8,7),(9,4),(12,3),(15,4),(16,7),(16,10)]);line([(12,14),(12,17)])
  elif name=='sun':
   circle(12,12,4)
   for i in range(8):
    a=i*math.pi/4;line([(12+7*math.cos(a),12+7*math.sin(a)),(12+10*math.cos(a),12+10*math.sin(a))])
  elif name=='info':circle(12,12,9);line([(12,11),(12,17)]);circle(12,7,.2)
  elif name=='phone':rect(6,2,18,22,3);line([(10,18),(14,18)])
  elif name=='game':line([(7,6),(17,6),(20,9),(22,17),(21,19),(18,18),(16,16),(8,16),(5,19),(2,18),(3,12),(5,7),(7,6)]);line([(6,11),(10,11)]);line([(8,9),(8,13)]);circle(16,10,.5);circle(19,13,.5)
  im.resize((72,72),Image.Resampling.LANCZOS).save(root/f'{name}-{tone}.png',optimize=True)
print(f'Generated {len(colors)*16} original UI icons.')
for n in range(37):
 size=732;im=Image.new('RGBA',(size,size));d=ImageDraw.Draw(im);inset=24;w=15;box=(inset,inset,size-inset,size-inset)
 d.ellipse(box,outline='#E8EDE6',width=w)
 if n:
  end=-90+n*10;d.arc(box,start=-90,end=end,fill='#31974C',width=w)
  radius=(size-2*inset-w)/2;center=size/2
  for a in (-90,end):
   x=center+radius*math.cos(math.radians(a));y=center+radius*math.sin(math.radians(a));d.ellipse((x-w/2,y-w/2,x+w/2,y+w/2),fill='#31974C')
 im.save(root/f'ring-{n}.png',optimize=True)
print('Generated 37 display-only progress ring frames.')
