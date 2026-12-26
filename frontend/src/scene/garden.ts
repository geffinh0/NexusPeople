import { AdditiveBlending, BufferGeometry, Color, DirectionalLight, Float32BufferAttribute, Fog, Group, HemisphereLight, Mesh, MeshStandardMaterial, PointLight, Points, PointsMaterial, SphereGeometry, Vector3 } from 'three'
import { createStage, ease, growing, limb, loadPlant, merge, random } from './stage'

/** Jardim noturno da entrada. As plantas são modelos em domínio público (Poly Haven). */
export default function garden(canvas: HTMLCanvasElement, _: null, on: { ready: () => void }) {
  const dice = random(8), grow = { value: 0 }, bed = new Group()
  let start = 0, gone = false
  const stage = createStage(canvas, {
    fov: 34,
    resize: ({ camera }) => { const narrow = camera.aspect < .9; camera.position.set(0, .62, narrow ? 3.3 : 2.75); camera.lookAt(0, .42, 0) },
    frame: (time, delta, s) => {
      if (plants.children.length && !start) start = time
      grow.value = start ? ease((time - start) / 3) : 0
      const x = s.pointer.x > 1 || s.still ? 0 : s.pointer.x, y = s.pointer.x > 1 || s.still ? 0 : s.pointer.y, k = Math.min(1, delta * 1.6)
      bed.rotation.y += (x * .09 - bed.rotation.y) * k; bed.position.y += (-y * .03 - bed.position.y) * k
      plants.children.forEach((p, i) => { const open = s.still ? 1 : ease((time - start - i * .05) / 1.6); p.scale.setScalar(p.userData.size * (.25 + .75 * open)); p.rotation.z = p.userData.lean + (s.still ? 0 : Math.sin(time * .7 + i) * .012) })
      if (!s.still) { const a = spores.geometry.attributes.position!; for (let i = 0; i < a.count; i++) { let h = a.getY(i) + delta * (.018 + (i % 5) * .006); if (h > 1.7) h = 0; a.setY(i, h); a.setX(i, a.getX(i) + Math.sin(time * .5 + i) * delta * .012) } a.needsUpdate = true }
    },
  })
  const { scene } = stage, dark = new Color('#0b1410')
  scene.fog = new Fog(dark, 2.4, 5.2)
  const moon = new DirectionalLight('#cfe6d6', 2.6), warm = new DirectionalLight('#f0dcae', 1.5), low = new PointLight('#9abf86', 1.6, 3)
  moon.position.set(-2.4, 3, -2.2); warm.position.set(2.6, 2.4, 2.6); low.position.set(.2, .5, .7)
  scene.add(bed, moon, warm, low, new HemisphereLight('#9fc3b0', '#0a130e', .75))

  // Linhas orgânicas: sistemas diferentes que chegam ao mesmo broto.
  const heart = new Vector3(.42, .6, .1), vines = [.1, .42, .74, 1.02, 1.3, 1.6].map((x, i) => limb([new Vector3(x + .1, 1.9 - (i > 3 ? (i - 3) * .3 : 0), -.6), new Vector3(.42 + (x - .42) * .85, 1.24 - (i > 3 ? .14 : 0), -.3), new Vector3(.42 + (x - .42) * .22, .92 - (i % 3) * .04, .05), heart], .0016, .0042, [i * .05, .75 + i * .04], 70, 6))
  vines.push(limb([heart, new Vector3(.45, .38, .06), new Vector3(.4, .12, .02), new Vector3(.44, -.05, 0)], .0045, .009, [.8, 1], 24, 6))
  bed.add(new Mesh(merge(vines.map((v) => v.geometry)), growing(new MeshStandardMaterial({ color: '#d3c39c', roughness: .4, metalness: .5, emissive: '#d3c39c', emissiveIntensity: .35 }), { grow })))
  const knot = new Mesh(new SphereGeometry(.024, 24, 16), new MeshStandardMaterial({ color: '#f1e6c4', emissive: '#e9d9a6', emissiveIntensity: 1.2 })); knot.position.copy(heart); bed.add(knot)

  const points = new BufferGeometry().setAttribute('position', new Float32BufferAttribute(Array.from({ length: 70 }, () => [(dice() - .5) * 3.6, dice() * 1.7, (dice() - .5) * 1.8]).flat(), 3))
  const spores = new Points(points, new PointsMaterial({ color: '#dfe8b8', size: .011, transparent: true, opacity: .7, blending: AdditiveBlending, depthWrite: false }))
  bed.add(spores)

  const plants = new Group(); bed.add(plants)
  Promise.all([loadPlant('calathea'), loadPlant('samambaia')]).then(([broad, ferns]) => {
    if (gone) return
    const put = (list: Mesh[], i: number, x: number, z: number, size: number) => { const from = list[i % list.length]!, plant = new Mesh(from.geometry, from.material); plant.position.set(x, 0, z); plant.rotation.y = dice() * 6.28; plant.userData = { size, lean: -x * .06 }; plants.add(plant) }
    ;[[-1.05, .35, 1.75], [-.55, -.15, 1.55], [.02, .1, 1.7], [.62, -.1, 1.65], [1.12, .3, 1.8], [-1.55, -.35, 1.9], [1.65, -.4, 1.9], [-.2, -.75, 2], [.45, -.8, 1.9]].forEach(([x, z, size], i) => put(broad, i, x!, z!, size!))
    ;[[-.75, .72, 1.05], [-.2, .62, .85], [.32, .66, .95], [.85, .72, 1.1], [-1.3, .7, 1.2], [1.4, .75, 1.2], [-.4, .3, 1.1], [.9, .25, 1.2], [0, -.4, 1.5], [-1.1, -.5, 1.6], [1.2, -.55, 1.6]].forEach(([x, z, size], i) => put(ferns, i, x!, z!, size!))
    on.ready(); stage.wake(stage.still ? 0 : 3600)
  }).catch(() => { /* fica a gravura */ })
  return { highlight: () => {}, dispose: () => { gone = true; stage.dispose() } }
}
