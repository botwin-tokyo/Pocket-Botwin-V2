#!/usr/bin/env python3
from pathlib import Path
import re
source=(Path(__file__).resolve().parents[1]/'core/designsystem/src/main/java/com/pocketbotwin/core/designsystem/PocketColors.kt').read_text()
def lum(hexvalue):
 rgb=[int(hexvalue[n:n+2],16)/255 for n in [2,4,6]]
 linear=[v/12.92 if v<=.04045 else ((v+.055)/1.055)**2.4 for v in rgb]
 return sum(a*b for a,b in zip(linear,[.2126,.7152,.0722]))
def ratio(a,b):return (max(a,b)+.05)/(min(a,b)+.05)
text=[('ink','canvas'),('ink','surface'),('ink','surfaceRaised'),('inkMuted','surface'),('accentStrong','canvas'),('accentStrong','surface'),('railInk','rail'),('onRailSelected','railSelected'),('onUserBubble','userBubble'),('onAccent','accent'),('error','errorSurface'),('warning','warningSurface'),('success','surface')]
checks=0
for name,section in re.findall(r'val (\w+) = PocketColors\((.*?)\n        \)',source,re.S):
 colors={k:lum(v) for k,v in re.findall(r'(\w+) = Color\(0x([A-F0-9]{8})\)',section)}
 for a,b in text:
  r=ratio(colors[a],colors[b]);assert r>=4.5,(name,a,b,r);checks+=1
 for a,b in [('outline','canvas'),('outline','surface'),('outline','surfaceRaised'),('focus','surfaceRaised'),('accent','railSelected')]:
  r=ratio(colors[a],colors[b]);assert r>=3,(name,a,b,r);checks+=1
 print(f'{name}: normal text minimum {min(ratio(colors[a],colors[b]) for a,b in text):.2f}:1')
print(f'PASS: {checks} semantic color comparisons; rendering and TalkBack still require a device')
