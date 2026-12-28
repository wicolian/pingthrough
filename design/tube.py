# The glass tube and capsule, rendered with Blender 4 (Cycles, CPU).
# blender -b -P tube.py -- out=/abs/on.png w=585 h=720 spp=64 thr=3 cz=1.75 d=14 bg=#86bfee at=.66 gpu=METAL
# at = where the capsule is on the path, 0 to 1. state=empty|paused, theme=dark, cx cz d = camera.
import bpy, math, sys, numpy as np
from mathutils import Vector, Matrix
a=dict(x.split("=") for x in sys.argv[sys.argv.index("--")+1:])
theme=a.get("theme","light"); W=int(a.get("w",390)); H=int(a.get("h",520)); spp=int(a.get("spp",48)); at=float(a.get("at",.5)); out=a["out"]; state=a.get("state","on"); shape=a.get("shape","loop")
bpy.ops.wm.read_factory_settings(use_empty=True)
S=bpy.context.scene; S.render.engine="CYCLES"; c=S.cycles; c.samples=spp; c.use_adaptive_sampling=True
try: c.use_denoising=a.get("dn","1")=="1"; c.denoiser="OPENIMAGEDENOISE"
except Exception as e: print("NO OIDN",e); c.use_denoising=False
if a.get("gpu"):
    pr=bpy.context.preferences.addons["cycles"].preferences; pr.compute_device_type=a["gpu"]; pr.get_devices()
    for dv in pr.devices: dv.use=dv.type==a["gpu"]
    c.device="GPU"
c.max_bounces=9; c.transmission_bounces=9; c.transparent_max_bounces=14; c.caustics_refractive=False; c.caustics_reflective=False; c.sample_clamp_indirect=2; c.sample_clamp_direct=12; S.view_settings.exposure=float(a.get("ev",.35))
S.render.threads_mode="FIXED"; S.render.threads=int(a.get("thr",6))
S.render.resolution_x=W; S.render.resolution_y=H; S.render.filepath=out; S.render.image_settings.file_format="PNG"
S.view_settings.view_transform="AgX" if a.get("vt")=="agx" else "Filmic"; S.view_settings.look="Medium High Contrast"
def lin(h):
    v=[int(h[i:i+2],16)/255 for i in (1,3,5)]; return tuple((x/12.92 if x<=.04045 else ((x+.055)/1.055)**2.4) for x in v)+(1,)
def mat(n,col,rough=.4,metal=0,trans=0,ior=1.45,coat=0,emit=0):
    m=bpy.data.materials.new(n); m.use_nodes=True; b=m.node_tree.nodes["Principled BSDF"]
    b.inputs["Base Color"].default_value=lin(col); b.inputs["Roughness"].default_value=rough; b.inputs["Metallic"].default_value=metal
    b.inputs["Transmission Weight"].default_value=trans; b.inputs["IOR"].default_value=ior; b.inputs["Coat Weight"].default_value=coat; b.inputs["Coat Roughness"].default_value=.04
    if emit: b.inputs["Emission Color"].default_value=lin(col); b.inputs["Emission Strength"].default_value=emit
    return m
dark=theme=="dark"
yellow=mat("cap",a.get("cap","#ffa600" if state!="paused" else "#8b8f94"),.22,coat=1)
rubber=mat("rubber","#141414",.55); chrome=mat("chrome","#e8e8ea",.09,1); felt=mat("felt","#f4f1ea",.8)
glass=mat("glass","#ffffff" if not dark else "#eaf2ff",.0,trans=1,ior=1.47)
_t=glass.node_tree; _o=_t.nodes["Material Output"]; _b=_t.nodes["Principled BSDF"]; _m=_t.nodes.new("ShaderNodeMixShader"); _tr=_t.nodes.new("ShaderNodeBsdfTransparent"); _tr.inputs[0].default_value=(.93,.95,.97,1); _lp=_t.nodes.new("ShaderNodeLightPath")
_mx=_t.nodes.new("ShaderNodeMath"); _mx.operation="MAXIMUM"; _t.links.new(_lp.outputs["Is Shadow Ray"],_mx.inputs[0]); _t.links.new(_lp.outputs["Is Diffuse Ray"],_mx.inputs[1])
_t.links.new(_mx.outputs[0],_m.inputs[0]); _t.links.new(_b.outputs[0],_m.inputs[1]); _t.links.new(_tr.outputs[0],_m.inputs[2]); _t.links.new(_m.outputs[0],_o.inputs[0])
# the path

LR=float(a.get("lr",2.15))
ts=np.linspace(0,1,1400)
def P(t):
    if shape=="loop":
        # a run in from top left, one loop, out at the lower right
        u=(t-.5)*2; ang=2*math.pi*(1/(1+math.exp(-9*u)))  # loop angle eases in and out
        x=4.6*u+LR*math.sin(ang); z=LR*(1-math.cos(ang))-1.5*u; y=-1.35*math.tanh(2.2*u)
        return (x,y,z)
    u=(t-.5)*2
    return (3.2*math.tanh(1.9*u)*.9, -.9*u, -6.5*u)
LR=float(a.get("lr",2.15))
pts=np.array([P(t) for t in ts]); seg=np.linalg.norm(np.diff(pts,axis=0),axis=1); L=np.concatenate([[0],np.cumsum(seg)]); total=L[-1]
n=1100; ss=np.linspace(0,total,n); pts=np.stack([np.interp(ss,L,pts[:,i]) for i in range(3)],1)
T=np.gradient(pts,axis=0); T/=np.linalg.norm(T,axis=1)[:,None]
N=np.zeros_like(T); v=np.cross(T[0],[0,1,0]); N[0]=v/np.linalg.norm(v)
for i in range(1,n):
    v=N[i-1]-T[i]*np.dot(N[i-1],T[i]); N[i]=v/np.linalg.norm(v)
B=np.cross(T,N)
def at_s(s):
    f=lambda M: np.array([np.interp(s,ss,M[:,k]) for k in range(3)]); return f(pts),f(N),f(B)
def sweep(name,prof,m,sides=96):
    V=[];F=[]
    for s,r in prof:
        p,nn,bb=at_s(s)
        for k in range(sides):
            q=2*math.pi*k/sides; V.append(p+r*(math.cos(q)*nn+math.sin(q)*bb))
    for i in range(len(prof)-1):
        for k in range(sides):
            k2=(k+1)%sides; F.append((i*sides+k,i*sides+k2,(i+1)*sides+k2,(i+1)*sides+k))
    me=bpy.data.meshes.new(name); me.from_pydata([tuple(x) for x in V],[],F); me.update(); o=bpy.data.objects.new(name,me); S.collection.objects.link(o)
    me.materials.append(m)
    for p in me.polygons: p.use_smooth=True
    return o
R=.8; r=.7
sweep("outer",[(s,R) for s in ss],glass)
sweep("inner",[(s,r) for s in ss[::-1]],glass)
# collars
for f in ([.27,.76] if shape=="loop" else [.2,.8]):
    s0=f*total
    prof=[(s0-.17,R),(s0-.17,R+.06),(s0-.15,R+.085),(s0+.15,R+.085),(s0+.17,R+.06),(s0+.17,R)]
    fine=[]
    for (s1,r1),(s2,r2) in zip(prof,prof[1:]):
        fine+= [(s1+(s2-s1)*k/8,r1+(r2-r1)*k/8) for k in range(8)]
    sweep("collar",fine+[prof[-1]],chrome)
# the capsule
if a.get("gate"):                                     # a closed shutter in the second ring: the capsule waits for a yes
    s0=.76*total; q=np.linspace(0,1,12)
    sweep("shutter",[(s0-.05,.0005)]+[(s0-.05,.71*x) for x in q[1:]]+[(s0+.05,.71*x) for x in q[:0:-1]]+[(s0+.05,.0005)],chrome)
many=int(a.get("many",0)); gap=float(a.get("gap",1.5))
for k_ in ([] if state=="empty" else range(max(many,1))):
    s0=at*total-k_*gap; half=float(a.get("half",1.25)); rb=.62
    if s0<1: break
    def body(x0,x1,ro,m,e=.05):
        prof=[(s0+x0,0.0005)]+[(s0+x0+e*(1-math.cos(q)),ro-e+e*math.sin(q)) for q in np.linspace(0,math.pi/2,8)]+[(s0+x,ro) for x in np.linspace(x0+e,x1-e,30)]+[(s0+x1-e+e*math.sin(q),ro-e+e*math.cos(q)) for q in np.linspace(0,math.pi/2,8)]+[(s0+x1,0.0005)]
        sweep("b",prof,m)
    body(-half,half,rb-.05,yellow,.1)
    body(-half+.34,half-.34,rb-.012,yellow,.05)
    for sg in (-1,1):
        x=sg*(half-.24); body(x-.075,x+.075,rb+.045,rubber,.06)
        x=sg*(half-.02); body(x-.07,x+.07,rb-.14,chrome,.05)
# light
world=bpy.data.worlds.new("w"); S.world=world; world.use_nodes=True
bgc=a.get("bg","#e9edf1" if not dark else "#0b0d10")
nt=world.node_tree; bg=nt.nodes["Background"]; bg.inputs[0].default_value=lin("#dfe6ee" if not dark else "#1a2027"); bg.inputs[1].default_value=.75 if not dark else .25
def area(loc,rot_to,sx,sy,p,col="#ffffff"):
    d=bpy.data.lights.new("a","AREA"); d.shape="RECTANGLE"; d.size=sx; d.size_y=sy; d.energy=p; d.color=lin(col)[:3]; o=bpy.data.objects.new("a",d); S.collection.objects.link(o)
    o.location=loc; o.rotation_euler=(Vector(rot_to)-Vector(loc)).to_track_quat("-Z","Y").to_euler(); return o
k=1 if not dark else .75
area((-5,-6,7),(0,0,1),3,6,900*k); area((7,-3,4),(0,0,1),1.2,7,420*k,"#ffe9c8" if dark else "#ffffff"); area((0,5,9),(0,0,1),8,2,600*k,"#cfe0ff" if dark else "#ffffff")
for (x,w) in ((-9,3),(9,3)):
    bm=bpy.data.meshes.new("card"); bm.from_pydata([(x,-8,-12),(x,3,-12),(x,3,14),(x,-8,14)],[],[(0,1,2,3)]); o=bpy.data.objects.new("card",bm); S.collection.objects.link(o); bm.materials.append(mat("k","#0c1016" if not dark else "#5a6b80",1)); o.visible_diffuse=False; o.visible_shadow=False
# backdrop wall and glass receives soft shadow
bp=bpy.data.meshes.new("wall"); bp.from_pydata([(-40,3.6,-40),(40,3.6,-40),(40,3.6,40),(-40,3.6,40)],[],[(0,1,2,3)]); wo=bpy.data.objects.new("wall",bp); S.collection.objects.link(wo)
wm=mat("wall",bgc,.9); bp.materials.append(wm)
cam=bpy.data.cameras.new("c"); co=bpy.data.objects.new("c",cam); S.collection.objects.link(co); S.camera=co
cz=float(a.get("cz",1.4)); cx=float(a.get("cx",0)); d=float(a.get("d",15)); co.location=(cx+1.2,-d,cz+1.4); tgt=Vector((cx,0,cz)); co.rotation_euler=(tgt-co.location).to_track_quat("-Z","Y").to_euler(); cam.lens=float(a.get("lens",50)); cam.sensor_fit="VERTICAL"; cam.sensor_height=36
cam.dof.use_dof=True; p,_,_=at_s(at*total); cam.dof.focus_distance=(Vector(p)-co.location).length; cam.dof.aperture_fstop=float(a.get("fs",1.1))
bpy.ops.render.render(write_still=True)
