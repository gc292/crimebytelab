from pathlib import Path
import subprocess

# Keep paths relative to this file so rendering works from any directory.
OUTPUT = Path(__file__).resolve().parent
import xml.etree.ElementTree as E
NS='http://www.w3.org/2000/svg'
E.register_namespace('',NS)
def tag(name):return '{'+NS+'}'+name
root=E.Element(tag('svg'),{'width':'960','height':'510','viewBox':'0 0 960 510'})
E.SubElement(root,tag('title')).text='CrimeByteLab application network — final deployment'
E.SubElement(root,tag('desc')).text='Seven VMs and four application subnets. Orthogonal arrows show permitted requests. The internal firewall routes UI connections, without terminating TLS. IPv6 application traffic is blocked.'
def elem(kind,**attrs):return E.SubElement(root,tag(kind),{k.replace('_','-'):str(v) for k,v in attrs.items()})
def text(x,y,value,size=18,bold=False,anchor='start',color='#20344c'):
 n=elem('text',x=x,y=y,font_family='DejaVu Sans, sans-serif',font_size=size,font_weight='700' if bold else '400',text_anchor=anchor,fill=color)
 n.text=value
 return n

def box(x,y,w,h,fill='#ffffff',stroke='#a9bfd7',radius=10):
 return elem('rect',x=x,y=y,width=w,height=h,rx=radius,fill=fill,stroke=stroke,stroke_width=1.5)
def zone(x,y,w,h,label):
 box(x,y,w,h,fill='#f3f7fc',stroke='#d2dfed',radius=14)
 text(x+16,y+27,label,17,bold=True)
def vm(x,y,w,h,title,lines,firewall=False):
 box(x,y,w,h,fill='#e8f0fa' if firewall else '#ffffff',stroke='#779bc1' if firewall else '#a9bfd7')
 text(x+w/2,y+29,title,20,True,'middle')
 for i,line in enumerate(lines):text(x+w/2,y+54+i*23,line,18,False,'middle')
def path(d,blue=False):
 color='#326ba3' if blue else '#16796b'
 elem('path',d=d,fill='none',stroke=color,stroke_width=2.3,stroke_linejoin='round',marker_end='url(#blue)' if blue else 'url(#green)')
defs=E.SubElement(root,tag('defs'))
for id,color in [('blue','#326ba3'),('green','#16796b')]:
 marker=E.SubElement(defs,tag('marker'),{'id':id,'viewBox':'0 0 10 10','refX':'9','refY':'5','markerWidth':'7','markerHeight':'7','orient':'auto-start-reverse'})
 E.SubElement(marker,tag('path'),{'d':'M 0 0 L 10 5 L 0 10 Z','fill':color})
elem('rect',width=960,height=510,fill='white')
zone(24,20,526,170,'EXTERNAL · 10.10.10.0/24')
zone(24,220,230,170,'AUTH · 10.10.40.0/24')
zone(324,220,612,242,'CASES · 10.10.50.0/24')
# Route paths before the VM cards; all bends and attachment points are explicit.
path('M 214 122 H 345',blue=True)
path('M 530 122 H 710')
path('M 760 176 V 200 H 12 V 320 H 42')
path('M 880 176 V 211 H 600 V 254 H 447 V 270')
path('M 545 307 H 700')
path('M 545 345 H 645 V 402 H 700')
vm(42,70,172,100,'Employee',['10.10.10.10','VPN 10.10.90.2'])
vm(345,60,185,116,'UI + WireGuard',['ext 10.10.10.11','ui 10.10.20.11','VPN 10.10.90.1'])
vm(710,60,220,116,'Internal Firewall',['ui 10.10.20.254','auth 10.10.40.254','cases 10.10.50.254'],True)
vm(42,270,196,100,'Auth Manager',['10.10.40.11','mTLS · TCP/443'])
vm(350,270,195,100,'Case Manager',['10.10.50.12','mTLS · TCP/443'])
vm(700,260,220,88,'Case DB',['10.10.50.22'])
text(810,336,'TLS + SCRAM · TCP/5432',14,anchor='middle')
vm(700,358,220,88,'Key Vault',['10.10.50.32'])
text(810,434,'mTLS · TCP/443',16,anchor='middle')
# Link annotations occupy reserved whitespace, away from lines and node text.
text(280,87,'WireGuard',15,anchor='middle',color='#326ba3')
text(280,107,'UDP/51820',15,anchor='middle',color='#326ba3')
text(280,150,'mTLS · TCP/443',14,anchor='middle',color='#326ba3')
text(620,88,'UI',16,True,'middle')
text(620,109,'10.10.20.0/24',16,anchor='middle')
text(620,150,'mTLS to Auth / Case',14,anchor='middle')
text(24,485,'Arrows: permitted requests; established replies follow the reverse path.',15)
text(24,505,'Firewall routes UI connections. Unlisted new flows and IPv6 application traffic are blocked.',15)
E.indent(root,space='    ')
(OUTPUT / 'topology.svg').write_text(E.tostring(root,encoding='unicode')+'\n')

# Export the SVG at twice its native size for the Markdown/PDF report.
subprocess.run(['rsvg-convert', '-w', '1920', '-h', '1020', str(OUTPUT / 'topology.svg'), '-o', str(OUTPUT / 'topology.png')], check=True)
