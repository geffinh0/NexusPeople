import { CanvasTexture, CircleGeometry, Color, DirectionalLight, Group, HemisphereLight, InstancedBufferAttribute, InstancedMesh, Matrix4, Mesh, MeshBasicMaterial, MeshDepthMaterial, MeshStandardMaterial, PlaneGeometry, Quaternion, RepeatWrapping, RGBADepthPacking, SphereGeometry, SRGBColorSpace, TextureLoader, Vector3, DoubleSide, type Material } from 'three'
import { createStage, css, ease, growing, isDay, limb, loadPlant, merge, random, type Stage } from './stage'

/** Cada galho é um departamento; cada folha, `perLeaf` pessoas. As folhas claras são as admissões do período. */
export interface Branch { id: string; people: number; hires: number }
export interface Spot { id: string; x: number; y: number }
export interface Canopy { highlight: (id: string | null) => void; dispose: () => void }
export const perLeaf = (total: number) => Math.max(1, Math.ceil(total / 1400))

const GREENS = ['#6f9a5c', '#8db378', '#5d8a63', '#a3b26c', '#7fa884', '#93a857', '#6b9b78', '#b0bf86']

function leafShape() {
  const g = new PlaneGeometry(1, 1, 2, 5), p = g.attributes.position!
  for (let i = 0; i < p.count; i++) {
    const t = p.getY(i) + .5, side = p.getX(i) * 2, width = .3 * Math.sin(Math.PI * Math.min(1, t * .93 + .04)) ** .75
    p.setXYZ(i, side * width, t, Math.abs(side) * width * .35 - t * t * .28)
  }
  g.computeVertexNormals()
  return g
}
/** Folha composta: uma folha só, com vários folíolos. Dá corpo à árvore de empresas menores. */
const compound = () => merge([[0, .42, 0, 1], [.75, .2, .03, .8], [-.75, .2, .03, .8], [1.25, .02, 0, .66], [-1.25, .02, 0, .66]].map(([turn, up, z, s]) => leafShape().scale(s!, s!, s!).rotateZ(turn!).translate(0, up!, z!)))

export default function canopy(canvas: HTMLCanvasElement, branches: Branch[], on: { hover: (id: string | null) => void; pick: (id: string) => void; spots: (list: Spot[]) => void }): Canopy {
  const total = branches.reduce((s, b) => s + b.people, 0), unit = perLeaf(total), dice = random(branches.length * 97 + 11)
  const leaves = branches.map((b) => ({ ...b, count: Math.max(1, Math.round(b.people / unit)), fresh: Math.min(b.people, b.hires) / Math.max(1, b.people) }))
  const count = leaves.reduce((s, b) => s + b.count, 0), size = Math.min(.44, Math.max(.15, .235 * Math.cbrt(260 / count)))
  const grow = { value: 0 }, wind = { value: 0 }, clock = { value: 0 }, day = isDay()

  // Onde fica cada copa: em volta do tronco, afastadas até não se cobrirem.
  const crowns = leaves.map((b, i) => {
    const angle = i * 2.39996 + .5, radius = Math.max(size * 1.05, size * .62 * Math.cbrt(b.count)), up = 1 - (i + .5) / leaves.length
    return { ...b, radius, at: new Vector3(Math.cos(angle) * (1.1 + .5 * (1 - up)), 1.7 + up * 1.35, Math.sin(angle) * .85) }
  })
  for (let round = 0; round < 90; round++) for (const a of crowns) {
    for (const b of crowns) {
      if (a === b) continue
      const gap = a.at.clone().sub(b.at), need = (a.radius + b.radius) * .92, d = gap.length() || .01
      if (d < need) a.at.addScaledVector(gap, (need - d) / d * .25)
    }
    a.at.x *= .992; a.at.z *= .97; a.at.y = Math.max(1.05 + a.radius * .55, a.at.y - (a.at.y - 2.2) * .01)
  }
  const reach = Math.max(1.5, ...crowns.map((c) => Math.hypot(c.at.x, c.at.z) + c.radius)), top = Math.max(...crowns.map((c) => c.at.y + c.radius * .8))

  const tree = new Group(), forks: ReturnType<typeof limb>[] = []
  const trunk = limb([[0, -.05, 0], [.06, .5, .03], [-.05, .95, -.04], [.04, 1.35, .02], [0, Math.max(1.75, top * .68), 0]].map(([x, y, z]) => new Vector3(x, y, z)), .2, .05, [0, .5], 40, 12, .06)
  forks.push(trunk)
  for (let i = 0; i < 6; i++) { const a = i * 1.05 + .3; forks.push(limb([new Vector3(0, .34, 0), new Vector3(Math.cos(a) * .2, .1, Math.sin(a) * .2), new Vector3(Math.cos(a) * .55, -.05, Math.sin(a) * .55)], .1, .012, [0, .15], 10, 7, .05)) }
  for (const c of crowns) {
    const t = Math.min(.96, .46 + .46 * (c.at.y - 1) / Math.max(.1, top - 1)), base = trunk.path.getPointAt(t), thick = Math.min(.1, .028 + .011 * Math.cbrt(c.count))
    const middle = base.clone().lerp(c.at, .5).add(new Vector3(0, -.12 - .08 * dice(), 0)), arm = limb([base, middle, c.at], thick, thick * .4, [t * .5, .72], 18, 8, .05)
    forks.push(arm)
    for (let k = 0; k < Math.min(7, 2 + Math.floor(c.count / 12)); k++) {
      const tip = new Vector3(dice() - .5, dice() * .8 - .2, dice() - .5).normalize().multiplyScalar(c.radius * .8).add(c.at), from = arm.path.getPointAt(.6 + dice() * .38)
      forks.push(limb([from, from.clone().lerp(tip, .5).add(new Vector3(0, .05, 0)), tip], thick * .4, .006, [.62, .84], 8, 5))
    }
  }
  const texture = (name: string, colour = false) => { const t = new TextureLoader().load(`/3d/${name}.webp`, () => stage.wake()); t.wrapS = t.wrapT = RepeatWrapping; t.repeat.set(2, 3); if (colour) t.colorSpace = SRGBColorSpace; return t }
  const bark = new Mesh(merge(forks.map((f) => f.geometry)), growing(new MeshStandardMaterial({ map: texture('casca-cor', true), normalMap: texture('casca-relevo'), color: day ? '#c9bda8' : '#d8c9ad', roughness: .95 }), { grow }))
  bark.customDepthMaterial = growing(new MeshDepthMaterial({ depthPacking: RGBADepthPacking }), { grow })
  bark.castShadow = bark.receiveShadow = true
  tree.add(bark)

  const shape = count < 700 ? compound() : leafShape(), up = new Vector3(0, 1, 0), fresh = new Color(day ? '#d9cf74' : '#eef0b4')
  const crownsMeshes = crowns.map((c, index) => {
    const lift = { value: 0 }, dim = { value: 0 }, geometry = shape.clone(), seeds = new Float32Array(c.count * 2)
    const leafy = <M extends Material>(m: M): M => {
      m.onBeforeCompile = (s) => {
        Object.assign(s.uniforms, { uGrow: grow, uWind: wind, uClock: clock, uLift: lift, uDim: dim })
        s.vertexShader = 'attribute vec2 aSeed; uniform float uGrow, uWind, uClock, uLift;\n' + s.vertexShader.replace('#include <begin_vertex>', `
          float open = smoothstep(0., .2, uGrow * 1.2 - aSeed.x);
          vec3 transformed = position * open * (1. + uLift * .16);
          transformed.z += sin(uClock * 1.6 + aSeed.y * 6.283) * uWind * .16 * position.y;
          transformed.x += cos(uClock * 1.1 + aSeed.y * 9.) * uWind * .07 * position.y;`)
        s.fragmentShader = 'uniform float uLift, uDim;\n' + s.fragmentShader.replace('#include <opaque_fragment>', 'outgoingLight *= (1. + uLift * .4) * (1. - uDim * .5);\n#include <opaque_fragment>')
      }
      return m
    }
    const mesh = new InstancedMesh(geometry, leafy(new MeshStandardMaterial({ side: DoubleSide, roughness: .58 })), c.count)
    const place = new Matrix4(), turn = new Quaternion(), twist = new Quaternion(), at = new Vector3(), out = new Vector3(), scale = new Vector3(), base = new Color(GREENS[index % GREENS.length]), tint = new Color()
    for (let i = 0; i < c.count; i++) {
      out.set(dice() * 2 - 1, dice() * 1.7 - .7, dice() * 2 - 1).normalize()
      at.copy(out).multiplyScalar(c.radius * (.35 + .65 * Math.sqrt(dice()))); at.y *= .78; at.add(c.at)
      out.y -= .25; out.x += (dice() - .5) * .9; out.z += (dice() - .5) * .9
      turn.setFromUnitVectors(up, out.normalize()); twist.setFromAxisAngle(up, dice() * 6.28)
      const isNew = i < Math.round(c.count * c.fresh)
      mesh.setMatrixAt(i, place.compose(at, turn.multiply(twist), scale.setScalar(size * (.78 + dice() * .5) * (isNew ? 1.1 : 1))))
      mesh.setColorAt(i, isNew ? fresh : tint.copy(base).offsetHSL((dice() - .5) * .03, (dice() - .5) * .08, (dice() - .5) * .12))
      seeds[i * 2] = .58 + dice() * .42; seeds[i * 2 + 1] = dice()
    }
    geometry.setAttribute('aSeed', new InstancedBufferAttribute(seeds, 2))
    mesh.customDepthMaterial = leafy(new MeshDepthMaterial({ depthPacking: RGBADepthPacking, side: DoubleSide }))
    mesh.castShadow = mesh.receiveShadow = true
    tree.add(mesh)
    const target = new Mesh(new SphereGeometry(c.radius * 1.05, 12, 8), new MeshBasicMaterial({ visible: false }))
    target.position.copy(c.at); target.name = c.id
    tree.add(target)
    return { id: c.id, lift, dim, target, label: c.at.clone().add(new Vector3(0, c.radius * .5, 0)) }
  })

  let angle = -.35, spin = 0, drag: { x: number; moved: number } | null = null, over: string | null = null, forced: string | null = null
  const stage: Stage = createStage(canvas, {
    fov: 26, shadows: true,
    resize: ({ camera }) => {
      const tall = top + .75, wide = reach * 2.15, tan = Math.tan(camera.fov * Math.PI / 360), far = Math.max(tall / 2 / tan, wide / 2 / tan / camera.aspect) * 1.06
      camera.position.set(0, tall * .55, far); camera.lookAt(0, tall * .43, 0)
    },
    frame: (time, delta, s) => {
      grow.value = ease(time / 2.4)
      clock.value = time
      const busy = drag || over || forced
      wind.value += ((s.still ? 0 : time < 5 || busy ? 1 : 0) - wind.value) * Math.min(1, delta * 1.4)
      if (!drag) { angle += spin * delta; spin *= Math.max(0, 1 - delta * 2.5) }
      tree.rotation.y = angle + (s.still ? 0 : -(1 - ease(time / 3)) * .7)
      tree.updateMatrixWorld(true)
      const found = drag ? over : s.pointer.x > 1 ? null : s.hit(crownsMeshes.map((c) => c.target))?.name ?? null
      if (found !== over) { over = found; canvas.style.cursor = over ? 'pointer' : 'grab'; on.hover(over); s.wake(1.2) }
      const lit = forced ?? over
      for (const c of crownsMeshes) {
        const step = s.still ? 1 : Math.min(1, delta * 9)
        c.lift.value += ((lit === c.id ? 1 : 0) - c.lift.value) * step
        c.dim.value += ((lit && lit !== c.id ? 1 : 0) - c.dim.value) * step
      }
      on.spots(crownsMeshes.map((c) => { const { x, y } = s.place(c.label.clone().applyMatrix4(tree.matrixWorld)); return { id: c.id, x, y } }))
    },
  })
  const { scene } = stage
  scene.add(tree, new HemisphereLight(day ? '#fffbe8' : '#cfe3d0', day ? '#a8a47c' : '#16251c', day ? 2.1 : 1.15))
  const key = new DirectionalLight(day ? '#fff4d8' : '#f3ead0', day ? 2.6 : 2.9), rim = new DirectionalLight(day ? '#cfe0d6' : '#8fc3b0', day ? .8 : 1.9)
  key.position.set(3.4, 6.5, 4.2); rim.position.set(-4, 3.2, -4.5)
  key.castShadow = true; key.shadow.mapSize.set(1024, 1024); key.shadow.bias = -.002; key.shadow.normalBias = .03
  Object.assign(key.shadow.camera, { left: -reach * 1.2, right: reach * 1.2, top: top, bottom: -reach, near: 1, far: 18 })
  scene.add(key, rim)

  // Chão: um círculo de musgo que se desfaz na borda.
  const paint = document.createElement('canvas'); paint.width = paint.height = 256
  const pen = paint.getContext('2d')!, fade = pen.createRadialGradient(128, 128, 8, 128, 128, 126), moss = css('--moss')
  fade.addColorStop(0, `#${moss.getHexString()}`); fade.addColorStop(.55, `#${moss.getHexString()}b0`); fade.addColorStop(1, `#${moss.getHexString()}00`)
  pen.fillStyle = fade; pen.fillRect(0, 0, 256, 256)
  const map = new CanvasTexture(paint); map.colorSpace = SRGBColorSpace
  const ground = new Mesh(new CircleGeometry(reach * 1.15, 48), new MeshStandardMaterial({ map, transparent: true, roughness: 1, depthWrite: false }))
  ground.rotation.x = -Math.PI / 2; ground.receiveShadow = true
  tree.add(ground)
  let gone = false
  loadPlant('samambaia').then((pieces) => {
    if (gone) return
    for (let i = 0; i < 9; i++) {
      const a = i * .7 + dice() * .4, far = .5 + dice() * .75, source = pieces[i % pieces.length]!, plant = new Mesh(source.geometry, source.material)
      plant.position.set(Math.cos(a) * far, 0, Math.sin(a) * far); plant.rotation.y = dice() * 6; plant.scale.setScalar(.55 + dice() * .5); plant.castShadow = plant.receiveShadow = true
      tree.add(plant)
    }
    stage.wake(.2)
  }).catch(() => { /* a árvore se basta */ })

  const down = (e: PointerEvent) => { drag = { x: e.clientX, moved: 0 }; canvas.setPointerCapture(e.pointerId) }
  const move = (e: PointerEvent) => {
    if (drag) { const d = e.clientX - drag.x; drag.x = e.clientX; drag.moved += Math.abs(d); angle += d * .008; spin = stage.still ? 0 : d * .25 }
    stage.wake(drag ? 1.5 : .8)
  }
  const lift = () => { if (drag && drag.moved < 5 && over) on.pick(over); drag = null; stage.wake(1.5) }
  const leave = () => stage.wake(1.5)
  canvas.addEventListener('pointerdown', down); canvas.addEventListener('pointermove', move); canvas.addEventListener('pointerup', lift); canvas.addEventListener('pointercancel', lift); canvas.addEventListener('pointerleave', leave)
  stage.wake(8)
  return {
    highlight: (id) => { forced = id; stage.wake(1.2) },
    dispose: () => { gone = true; canvas.removeEventListener('pointerdown', down); canvas.removeEventListener('pointermove', move); canvas.removeEventListener('pointerup', lift); canvas.removeEventListener('pointercancel', lift); canvas.removeEventListener('pointerleave', leave); stage.dispose() },
  }
}
