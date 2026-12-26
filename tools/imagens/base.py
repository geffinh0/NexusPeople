import bpy,math,random,os
from mathutils import Vector,Matrix
D=os.path.dirname(os.path.abspath(__file__))
def novo(w,h,spp):
    bpy.ops.wm.read_factory_settings(use_empty=True); s=bpy.context.scene; s.render.engine='CYCLES'; c=s.cycles
    c.samples=spp; c.use_adaptive_sampling=True; c.adaptive_threshold=.03; c.use_denoising=True; c.max_bounces=8; c.transparent_max_bounces=24; c.caustics_reflective=c.caustics_refractive=False
    s.render.resolution_x,s.render.resolution_y=w,h; s.view_settings.view_transform='AgX'; s.view_settings.look='AgX - Medium High Contrast'
    s.world=bpy.data.worlds.new('w'); s.world.use_nodes=True; return s
def planta(nome):
    """Importa e devolve [objetos] separados, com origem no próprio pé, escondidos da cena."""
    antes=set(bpy.data.objects); bpy.ops.import_scene.gltf(filepath=f'{D}/a/{nome}/{nome}.gltf'); novos=[o for o in bpy.data.objects if o not in antes]; r=[]
    for o in novos:
        if o.type!='MESH': continue
        m=o.data; m.transform(o.matrix_world); o.parent=None; o.matrix_world=Matrix()
        vs=[v.co for v in m.vertices]; z=min(v.z for v in vs); base=[v for v in vs if v.z<z+.03*(max(v.z for v in vs)-z)+1e-4]; c=sum(base,Vector())/len(base); m.transform(Matrix.Translation((-c.x,-c.y,-z)))
        for c in list(o.users_collection): c.objects.unlink(o)
        for mat in m.materials: folha(mat)
        r.append(o)
    return r
def folha(mat):
    """Folha deixa a luz passar: é o que separa planta de plástico."""
    if mat.get('ok'): return
    mat['ok']=1; n=mat.node_tree; b=next((x for x in n.nodes if x.type=='BSDF_PRINCIPLED'),None)
    if not b: return
    out=next(x for x in n.nodes if x.type=='OUTPUT_MATERIAL'); src=b.inputs['Base Color'].links
    if not src: return
    cor=src[0].from_socket; hs=n.nodes.new('ShaderNodeHueSaturation'); hs.inputs['Saturation'].default_value=1.35; hs.inputs['Hue'].default_value=.515; hs.inputs['Value'].default_value=1.15; n.links.new(cor,hs.inputs['Color']); cor=hs.outputs[0]; n.links.new(cor,b.inputs['Base Color']); t=n.nodes.new('ShaderNodeBsdfTranslucent'); h=n.nodes.new('ShaderNodeHueSaturation'); h.inputs['Saturation'].default_value=1.15; h.inputs['Value'].default_value=1.7; n.links.new(cor,h.inputs['Color']); n.links.new(h.outputs[0],t.inputs[0])
    mx=n.nodes.new('ShaderNodeMixShader'); mx.inputs[0].default_value=.5; al=b.inputs['Alpha'].links; alfa=al[0].from_socket if al else None
    if alfa: n.links.remove(al[0]); b.inputs['Alpha'].default_value=1
    n.links.new(b.outputs[0],mx.inputs[1]); n.links.new(t.outputs[0],mx.inputs[2]); fim=mx
    if alfa:
        tr=n.nodes.new('ShaderNodeBsdfTransparent'); m2=n.nodes.new('ShaderNodeMixShader'); n.links.new(alfa,m2.inputs[0]); n.links.new(tr.outputs[0],m2.inputs[1]); n.links.new(mx.outputs[0],m2.inputs[2]); fim=m2
    n.links.new(fim.outputs[0],out.inputs[0]); b.inputs['Specular IOR Level'].default_value=.07; [n.links.remove(l) for l in list(b.inputs['Roughness'].links)]; b.inputs['Roughness'].default_value=.4; [n.links.remove(l) for l in list(b.inputs['Metallic'].links)]; b.inputs['Metallic'].default_value=0
def por(o,p,esc=1,giro=0,inc=(0,0)):
    c=o.copy(); bpy.context.scene.collection.objects.link(c); c.location=p; c.scale=(esc,)*3; c.rotation_euler=(inc[0],inc[1],giro); return c
def luz(tipo,p,alvo,e,cor,tam=1):
    l=bpy.data.lights.new('l',tipo); l.energy=e; l.color=cor
    if tipo=='AREA': l.size=tam
    elif tipo!='SUN': l.shadow_soft_size=tam
    o=bpy.data.objects.new('l',l); o.location=p; o.rotation_euler=(Vector(alvo)-Vector(p)).to_track_quat('-Z','Y').to_euler(); bpy.context.scene.collection.objects.link(o); return o
def camera(p,alvo,mm,foco=None,f=2):
    c=bpy.data.cameras.new('c'); c.lens=mm; o=bpy.data.objects.new('c',c); o.location=p; o.rotation_euler=(Vector(alvo)-Vector(p)).to_track_quat('-Z','Y').to_euler(); s=bpy.context.scene; s.collection.objects.link(o); s.camera=o
    if foco: c.dof.use_dof=True; c.dof.focus_distance=foco; c.dof.aperture_fstop=f
    return o
def grava(o): bpy.context.scene.render.filepath=o; bpy.ops.render.render(write_still=True)
