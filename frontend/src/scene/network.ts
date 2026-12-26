import { Color, DirectionalLight, Group, HemisphereLight, InstancedMesh, LatheGeometry, Matrix4, Mesh, MeshBasicMaterial, MeshPhysicalMaterial, MeshStandardMaterial, SphereGeometry, SplineCurve, Vector2, Vector3, PointLight } from 'three'
import { createStage, css, ease, growing, isDay, limb, merge, random, type Stage } from './stage'
import type { Spot } from './canopy'

/** Cada fonte é um bulbo ligado ao cadastro por uma raiz. A espessura acompanha as pessoas; só fonte em dia tem fluxo. */
export interface Root { id: string; people: number; state: 'ok' | 'late' | 'off' | 'empty'; colour: string }
export interface Network { highlight: (id: string | null) => void; dispose: () => void }

const bulb = (r: number) => new LatheGeometry(new SplineCurve([[0, -1.1], [.42, -.92], [.78, -.5], [.86, -.05], [.66, .42], [.3, .8], [.1, 1.12], [0, 1.3]].map(([x, y]) => new Vector2(x! * r, y! * r))).getPoints(40).map((p) => new Vector2(Math.max(0, p.x), p.y)), 40)

export default function network(canvas: HTMLCanvasElement, sources: Root[], on: { spots: (list: Spot[]) => void }): Network {
  const dice = random(sources.length * 31 + 5), day = isDay(), grow = { value: 0 }, garden = new Group(), narrow = canvas.parentElement!.clientWidth < 620
  const rows = Math.ceil(sources.length / 2), tall = narrow ? Math.max(4.6, rows * 1.5) : Math.max(3.4, rows * 1.15), wide = narrow ? 3 : 7.4
  const seeds = sources.map((s, i) => {
    const side = i % 2 ? 1 : -1, row = Math.floor(i / 2), inSide = side < 0 ? rows : Math.floor(sources.length / 2)
    return { ...s, at: new Vector3(side * (wide / 2 - (row % 2) * .55), ((inSide - 1) / 2 - row) * (tall - .9) / Math.max(1, rows - 1 || 1), (dice() - .5) * 1.6) }
  })
  const tones = { ok: css('--accent'), late: css('--warn'), off: css('--ink-3'), empty: css('--ink-3') }
  const vines = seeds.map((s) => {
    const thick = s.state === 'empty' ? .012 : .018 + .011 * Math.log10(1 + s.people), side = Math.sign(s.at.x), end = new Vector3(side * .34, s.at.y * .12, 0)
    const points = [s.at, new Vector3(s.at.x * .68, s.at.y * 1.02 + .18, s.at.z + .3), new Vector3(s.at.x * .34, s.at.y * .42 - .12, s.at.z * .5 - .2), end], main = limb(points, thick, thick * 1.5, [0, .8], 60, 8, .05), hairs = [main]
    for (let k = 0; k < (s.state === 'empty' ? 2 : 7); k++) {
      const t = .15 + dice() * .7, from = main.path.getPointAt(t), tip = from.clone().add(new Vector3((dice() - .5) * .5 - side * .25, -.18 - dice() * .4, (dice() - .5) * .6))
      hairs.push(limb([from, from.clone().lerp(tip, .5).add(new Vector3(0, -.05, .04)), tip], thick * .4, .002, [t * .8, t * .8 + .2], 9, 5))
    }
    const material = growing(new MeshStandardMaterial({ color: tones[s.state].clone().lerp(new Color(day ? '#8c7b5e' : '#6f6a52'), .55), roughness: .8, transparent: s.state === 'off', opacity: s.state === 'off' ? .45 : 1, emissive: tones[s.state], emissiveIntensity: 0 }), { grow })
    const root = new Mesh(merge(hairs.map((h) => h.geometry)), material)
    const pod = new Mesh(bulb(.17 + .035 * Math.log10(1 + s.people)), new MeshPhysicalMaterial({ color: s.state === 'off' ? tones.off : new Color(s.colour), roughness: .34, clearcoat: .6, sheen: .5, emissive: new Color(s.colour), emissiveIntensity: s.state === 'ok' ? .16 : 0 }))
    pod.position.copy(s.at); pod.rotation.z = side * -.35
    garden.add(root, pod)
    return { ...s, path: main.path, root, material, pod }
  })
  const heart = new Mesh(bulb(.62), new MeshPhysicalMaterial({ color: day ? '#6f9a5c' : '#56774a', roughness: .3, clearcoat: .8, clearcoatRoughness: .3, emissive: tones.ok, emissiveIntensity: day ? .08 : .22 }))
  const shoots = [[-.5, .95, .1], [.55, .9, -.1], [.05, 1.25, .1]].map(([x, y, z]) => limb([new Vector3(0, .65, 0), new Vector3(x! * .4, y! * .85, z), new Vector3(x, y, z)], .03, .01, [.6, 1], 12, 6))
  garden.add(heart, new Mesh(merge(shoots.map((s) => s.geometry)), growing(new MeshStandardMaterial({ color: tones.ok, roughness: .6 }), { grow })))
  for (const s of shoots) { const tip = s.path.getPointAt(1), petal = new Mesh(new SphereGeometry(.2, 16, 10).scale(.42, 1, .12).translate(0, .16, 0), new MeshStandardMaterial({ color: day ? '#7fa566' : '#a9cc92', roughness: .5 })); petal.position.copy(tip); petal.rotation.z = -tip.x * 1.3; garden.add(petal) }

  // Fluxo: gotas de luz da fonte para o cadastro.
  const live = vines.filter((v) => v.state === 'ok' && v.people > 0), each = 6, drops = new InstancedMesh(new SphereGeometry(1, 10, 8), new MeshBasicMaterial({ color: day ? '#4f7a2f' : '#e6f3c9' }), Math.max(1, live.length * each)), m = new Matrix4()
  drops.frustumCulled = false; drops.count = live.length * each
  garden.add(drops)

  let forced: string | null = null, flow = 0, moving = 0
  const stage: Stage = createStage(canvas, {
    fov: 26,
    resize: ({ camera }) => { const tan = Math.tan(camera.fov * Math.PI / 360); camera.position.set(0, .25, Math.max((tall + .9) / 2 / tan, (wide + (narrow ? 1.2 : 2.6)) / 2 / tan / camera.aspect)); camera.lookAt(0, .08, 0) },
    frame: (time, delta, s) => {
      grow.value = ease(time / 2)
      const inside = s.pointer.x <= 1
      if (inside && !s.still) s.wake(.6)
      moving += ((s.still ? 0 : time < 6 || inside || forced ? 1 : 0) - moving) * Math.min(1, delta * 2)
      flow += delta * .16 * moving
      garden.rotation.y += ((inside && !s.still ? s.pointer.x * .1 : 0) - garden.rotation.y) * Math.min(1, delta * 3)
      garden.rotation.x += ((inside && !s.still ? -s.pointer.y * .05 : 0) - garden.rotation.x) * Math.min(1, delta * 3)
      heart.scale.setScalar(ease(time / 1.2) * (1 + Math.sin(time * 1.8) * .012 * moving))
      vines.forEach((v, i) => { v.pod.scale.setScalar(ease((time - i * .07) / .7) * (forced === v.id ? 1.25 : 1)); v.material.emissiveIntensity = forced === v.id ? .7 : 0 })
      live.forEach((v, i) => { for (let k = 0; k < each; k++) { const t = (flow * (1 + (i % 3) * .15) + k / each + i * .13) % 1, p = v.path.getPointAt(t), r = .034 * Math.sin(Math.PI * t) ** .5 * (grow.value > t * .8 ? 1 : 0); drops.setMatrixAt(i * each + k, m.makeScale(r, r, r).setPosition(p.x, p.y + .02, p.z + .05)) } })
      drops.instanceMatrix.needsUpdate = true
      garden.updateMatrixWorld(true)
      on.spots([...vines.map((v) => ({ id: v.id, at: v.at })), { id: '', at: new Vector3(0, -.95, 0) }].map(({ id, at }) => { const { x, y } = s.place(at.clone().applyMatrix4(garden.matrixWorld)); return { id, x, y } }))
    },
  })
  const key = new DirectionalLight('#fff1d2', day ? 2.6 : 2.4), rim = new DirectionalLight(day ? '#dcebe0' : '#86c0ac', 1.8), glow = new PointLight(tones.ok, day ? 0 : 7, 5)
  key.position.set(2, 4, 5); rim.position.set(-3, 2, -4); glow.position.set(0, .2, 1.2)
  stage.scene.add(garden, key, rim, glow, new HemisphereLight(day ? '#fffdf0' : '#c5dccb', day ? '#b5b08c' : '#13211a', day ? 2 : 1))
  const move = () => stage.wake(1)
  canvas.addEventListener('pointermove', move); canvas.addEventListener('pointerleave', move)
  stage.wake(7.5)
  return { highlight: (id) => { forced = id; stage.wake(1.5) }, dispose: () => { canvas.removeEventListener('pointermove', move); canvas.removeEventListener('pointerleave', move); stage.dispose() } }
}
