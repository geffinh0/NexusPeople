import sys; sys.path.insert(0,'.'); from base import *
from bpy_extras.object_utils import world_to_camera_view
q=sys.argv[1]; alta=q=='alta'
camada=sys.argv[2] if len(sys.argv)>2 else 'tudo'
larga=camada=='larga'
s=novo(*((2000,600) if alta else (640,192)) if larga else ((700,840) if camada=='fundo' else (1350,1620) if alta else (450,540)),72 if alta else 28)
random.seed(11); R=random.uniform
def suave(l):
    for o in l:
        o2=o; s.collection.objects.link(o2); m=o2.modifiers.new('s','SUBSURF'); m.levels=m.render_levels=1
        d=bpy.context.evaluated_depsgraph_get(); nova=bpy.data.meshes.new_from_object(o2.evaluated_get(d)); o2.modifiers.clear(); o2.data=nova; s.collection.objects.unlink(o2)
        for p in nova.polygons: p.use_smooth=True
    return l
cal=suave(planta('calathea_orbifolia_01')); ant=suave(planta('anthurium_botany_01')); fer=suave(planta('fern_02')); pac=[o for o in planta('pachira_aquatica_01') if 'leaves' in o.name]; sor=planta('shrub_sorrel_01'); net=planta('nettle_plant')
# chão escuro
bpy.ops.mesh.primitive_plane_add(size=30); g=bpy.context.object; m=bpy.data.materials.new('chao'); m.use_nodes=True; b=m.node_tree.nodes['Principled BSDF']; b.inputs['Base Color'].default_value=(.002,.004,.003,1); b.inputs['Roughness'].default_value=.9; g.data.materials.append(m)
# herói em foco e massa atrás, por planos
por(cal[0],(.02,0,0),1.5,.5); por(cal[1],(-.5,.18,0),1.6,2.2); por(cal[2],(.52,.12,0),1.5,-.6); por(cal[0],(.95,.5,0),1.7,2.6); por(cal[1],(-1.0,.55,0),1.8,4)
herois=[o for o in s.collection.objects if o.type=='MESH' and o.name.startswith('calathea')]
for i in range(26): por(random.choice(ant),(R(-1.9,1.9),R(.7,2.4),0),R(.9,1.7),R(0,6.28))
for i in range(20): por(random.choice(cal[:3]),(R(-1.6,1.6),R(.6,2.6),0),R(1.8,2.6),R(0,6.28))
for i in range(22): por(random.choice(fer),(R(-1.6,1.6),R(-.35,1.2),0),R(.45,.8),R(0,6.28))
for i in range(14): por(random.choice(cal[2:]),(R(-.8,.8),R(-.35,.1),0),R(1.3,1.9),R(0,6.28))
# folhagem pendente emoldurando o alto, à direita
for x,y,z,e in [(.62,.35,1.75,.7),(.95,.7,1.55,.8),(.3,.9,1.95,.7)]: por(pac[0],(x,y,z),e,R(0,6),(R(-.3,.3),math.pi*.85))
# primeiro plano fora de foco
por(cal[0],(-.42,-.95,-.12),1.0,1); por(ant[1],(.5,-.9,.1),.8,2)
# lâmpadas ao longe
m=bpy.data.materials.new('lampada'); m.use_nodes=True; b=m.node_tree.nodes['Principled BSDF']; b.inputs['Emission Color'].default_value=(1,.40,.09,1); b.inputs['Emission Strength'].default_value=3.2
for x,y,z,e in [(.95,3.4,1.62,.022),(1.5,4.4,2.35,.026),(.75,5.2,2.0,.026),(1.75,5.4,1.75,.03),(1.2,7,1.6,.036)]:
    bpy.ops.mesh.primitive_uv_sphere_add(radius=e,location=(x,y,z)); bpy.context.object.data.materials.append(m)
# estufa: céu noturno atrás do vidro e a armação de ferro
bpy.ops.mesh.primitive_plane_add(size=1,location=(0,11,4),rotation=(math.pi/2,0,0)); f=bpy.context.object; f.scale=(26,14,1); m=bpy.data.materials.new('ceu'); m.use_nodes=True; n=m.node_tree; n.nodes.clear(); o=n.nodes.new('ShaderNodeOutputMaterial'); e=n.nodes.new('ShaderNodeEmission'); c=n.nodes.new('ShaderNodeTexCoord'); x=n.nodes.new('ShaderNodeSeparateXYZ'); k=n.nodes.new('ShaderNodeValToRGB'); n.links.new(c.outputs['UV'],x.inputs[0]); n.links.new(x.outputs['Y'],k.inputs[0]); n.links.new(k.outputs[0],e.inputs[0]); n.links.new(e.outputs[0],o.inputs[0]); k.color_ramp.elements[0].position=.2; k.color_ramp.elements[0].color=(.030,.085,.056,1); k.color_ramp.elements[1].position=.62; k.color_ramp.elements[1].color=(.004,.011,.008,1); f.data.materials.append(m)
ferro=bpy.data.materials.new('ferro'); ferro.use_nodes=True; b=ferro.node_tree.nodes['Principled BSDF']; b.inputs['Base Color'].default_value=(.004,.006,.005,1); b.inputs['Roughness'].default_value=.5
def barra(pts,e):
    c=bpy.data.curves.new('b','CURVE'); c.dimensions='3D'; c.bevel_depth=e; p=c.splines.new('POLY'); p.points.add(len(pts)-1)
    for i,v in enumerate(pts): p.points[i].co=(*v,1)
    o=bpy.data.objects.new('b',c); c.materials.append(ferro); s.collection.objects.link(o)
arco=lambda y,raio:[(raio*math.cos(a*math.pi/24),y,1.7+raio*.85*math.sin(a*math.pi/24)) for a in range(25)]
for y in (3.2,5.2,7.2,9.2): barra([(2.5,y,0)]+arco(y,2.5)+[(-2.5,y,0)],.035)
for a in range(0,25,3):
    p=arco(0,2.5)[a]; barra([(p[0],2.5,p[2]),(p[0],9.2,p[2])],.018)
for i in range(-6,7): barra([(i*.42,9.2,0),(i*.42,9.2,1.7+2.5*.85*math.sqrt(max(0,1-(i*.42/2.5)**2)))],.016)
for z in (1.0,1.7,2.5): barra([(-2.4,9.2,z),(2.4,9.2,z)],.016)
s.world.node_tree.nodes['Background'].inputs[0].default_value=(.02,.05,.045,1); s.world.node_tree.nodes['Background'].inputs[1].default_value=.25
k=luz('SPOT',(.7,2.4,3.0),(-.05,.05,.6),760,(1,.80,.48),.3); k.data.spot_size=.95; k.data.spot_blend=.8   # contraluz quente
luz('AREA',(-2.4,1.5,1.9),(0,.2,.55),60,(.5,1,.8),1.0)      # luar
luz('AREA',(-.9,-2.4,1.9),(.1,.1,.5),34,(.92,1,.88),1.2)         # preenchimento
# orvalho: gotas achatadas só onde a folha existe de fato (máscara da textura)
import numpy as np
bpy.ops.mesh.primitive_uv_sphere_add(segments=20,ring_count=12,radius=1); gota=bpy.context.object; bpy.ops.object.shade_smooth(); m=bpy.data.materials.new('agua'); m.use_nodes=True; b=m.node_tree.nodes['Principled BSDF']; b.inputs['Transmission Weight'].default_value=1; b.inputs['Roughness'].default_value=0; b.inputs['IOR'].default_value=1.33; gota.data.materials.append(m); gota.location=(0,0,-9); gota.visible_shadow=False
def orvalho(o,n):
    d=o.data; d.calc_loop_triangles(); uv=d.uv_layers.active.data; mask=None
    for x in d.materials[0].node_tree.nodes:
        if x.type=='TEX_IMAGE' and x.outputs['Alpha'].links: im=x.image; mask=np.array(im.pixels[:]).reshape(im.size[1],im.size[0],-1)[:,:,3]
    ts=[x for x in d.loop_triangles if x.normal.z>.45]; pesos=[x.area for x in ts]
    for x in random.choices(ts,pesos,k=n):
        a,c=sorted((random.random(),random.random())); w=(a,c-a,1-c); p=sum((d.vertices[v].co*k for v,k in zip(x.vertices,w)),Vector()); u=sum((uv[l].uv*k for l,k in zip(x.loops,w)),Vector((0,0)))
        if mask is not None and mask[int(u.y%1*(mask.shape[0]-1)),int(u.x%1*(mask.shape[1]-1))]<.9: continue
        g=gota.copy(); s.collection.objects.link(g); e=.0011+.0034*random.random()**3; q=x.normal.to_track_quat('Z','Y'); g.matrix_world=o.matrix_world@Matrix.LocRotScale(p,q,Vector((e,e*R(.85,1.15),e*.55)))
bpy.context.view_layer.update()
for o in herois: orvalho(o,420)
camera((-.62,-1.75,.92),(-.50,.35,.86),42,1.78,1.6) if larga else camera((-.05,-1.75,.86),(.0,.35,.80),50,1.72,1.6)
plantas=('calathea','anthurium','fern','pachira','shrub','Sphere','Plane')
if camada=='frente':
    s.render.film_transparent=True
    for o in s.collection.objects:
        if o.type in('MESH','CURVE') and (o.type=='CURVE' or o.active_material and o.active_material.name in('ceu','lampada','chao')): o.visible_camera=False
if camada=='fundo':
    for o in list(s.collection.objects):
        if o.type=='MESH' and not(o.active_material and o.active_material.name in('ceu','lampada')): o.hide_render=True
grava(D+f'/entrada-{q}-{camada}.png')
