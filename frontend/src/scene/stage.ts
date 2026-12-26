import { ACESFilmicToneMapping, BufferAttribute, type BufferGeometry, CatmullRomCurve3, Color, type Curve, type Material, Mesh, type Object3D, PCFShadowMap, PerspectiveCamera, Raycaster, Scene, TubeGeometry, Vector2, Vector3, WebGLRenderer } from 'three'
import { mergeGeometries } from 'three/examples/jsm/utils/BufferGeometryUtils.js'
import { GLTFLoader } from 'three/examples/jsm/loaders/GLTFLoader.js'
import { calm } from '../prefs'

/* Palco comum das cenas. Só desenha enquanto algo muda, para fora da tela ou parado não gastar bateria. */

export interface Stage {
  scene: Scene; camera: PerspectiveCamera; canvas: HTMLCanvasElement; pointer: Vector2; size: Vector2
  /** Sem animação: por escolha da pessoa ou porque o computador não acompanha. */
  still: boolean
  /** Mantém a cena viva por alguns segundos. */
  wake: (seconds?: number) => void
  hit: (targets: Object3D[]) => Object3D | undefined
  /** Posição na tela, em pixels. */
  place: (point: Vector3) => { x: number; y: number; behind: boolean }
  dispose: () => void
}
export type Frame = (time: number, delta: number, stage: Stage) => void

export const css = (name: string) => new Color(getComputedStyle(document.documentElement).getPropertyValue(name).trim())
export const isDay = () => document.documentElement.dataset.theme === 'dia'

export function createStage(canvas: HTMLCanvasElement, options: { fov?: number; shadows?: boolean; frame: Frame; resize?: (stage: Stage) => void }): Stage {
  const renderer = new WebGLRenderer({ canvas, antialias: true, alpha: true, powerPreference: 'low-power' })
  renderer.toneMapping = ACESFilmicToneMapping
  if (options.shadows) { renderer.shadowMap.enabled = true; renderer.shadowMap.type = PCFShadowMap }
  const scene = new Scene(), camera = new PerspectiveCamera(options.fov ?? 32, 1, .1, 80), pointer = new Vector2(9, 9), size = new Vector2(1, 1), ray = new Raycaster()
  let handle = 0, until = 0, last = 0, time = 0, visible = true, drawn = 0, slow = 0, dead = false

  const draw = (now: number) => {
    handle = 0
    if (dead || !visible || size.x < 2) return
    const delta = Math.min(.05, last ? (now - last) / 1000 : 1 / 60)
    // Os primeiros quadros incluem a preparação da placa; contam os seguintes.
    if (last && ++drawn > 4 && drawn <= 24) { slow += now - last; if (drawn === 24 && slow / 20 > 90) stage.still = true }
    last = now
    time = stage.still ? 1e4 : time + delta
    options.frame(time, delta, stage)
    renderer.render(scene, camera)
    if (!stage.still && now < until) handle = requestAnimationFrame(draw); else last = 0
  }
  const stage: Stage = {
    scene, camera, canvas, pointer, size, still: calm(),
    wake: (seconds = 0) => { until = Math.max(until, performance.now() + seconds * 1000); if (!handle && !dead) handle = requestAnimationFrame(draw) },
    hit: (targets) => { ray.setFromCamera(pointer, camera); return ray.intersectObjects(targets, false)[0]?.object },
    place: (point) => { const p = point.clone().project(camera); return { x: (p.x + 1) / 2 * size.x, y: (1 - p.y) / 2 * size.y, behind: p.z > 1 } },
    dispose: () => {
      dead = true
      cancelAnimationFrame(handle); resizer.disconnect(); watcher.disconnect(); canvas.removeEventListener('pointermove', move); canvas.removeEventListener('pointerleave', leave)
      scene.traverse((o) => { if (o instanceof Mesh) { (o.geometry as BufferGeometry).dispose(); for (const m of [o.material].flat() as Material[]) { for (const v of Object.values(m)) if (v?.isTexture) v.dispose(); m.dispose() } } })
      renderer.dispose()
    },
  }
  const resizer = new ResizeObserver(([e]) => {
    const { width, height } = e!.contentRect
    if (!width || !height) return
    size.set(width, height)
    renderer.setPixelRatio(Math.min(devicePixelRatio, 1.75))
    renderer.setSize(width, height, false)
    camera.aspect = width / height
    options.resize?.(stage)
    camera.updateProjectionMatrix()
    stage.wake()
  })
  resizer.observe(canvas.parentElement!)
  const watcher = new IntersectionObserver(([e]) => { visible = e!.isIntersecting; if (visible) stage.wake() })
  watcher.observe(canvas)
  const move = (e: PointerEvent) => { const box = canvas.getBoundingClientRect(); pointer.set(((e.clientX - box.left) / box.width) * 2 - 1, 1 - ((e.clientY - box.top) / box.height) * 2) }
  const leave = () => pointer.set(9, 9)
  canvas.addEventListener('pointermove', move); canvas.addEventListener('pointerleave', leave)
  return stage
}

/** Sorteio repetível: a mesma empresa vê sempre a mesma árvore. */
export function random(seed: number) {
  return () => { seed = (seed + 0x6d2b79f5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296 }
}

/** Galho afinado. `aCore` e `aBirth` permitem que ele cresça da base para a ponta. */
export function limb(points: Vector3[], from: number, to: number, birth: [number, number], rings = 24, sides = 9, rough = 0) {
  const path: Curve<Vector3> = new CatmullRomCurve3(points), geometry = new TubeGeometry(path as CatmullRomCurve3, rings, 1, sides)
  const position = geometry.attributes.position!, core = new Float32Array(position.count * 3), born = new Float32Array(position.count), p = new Vector3(), v = new Vector3()
  for (let i = 0; i <= rings; i++) {
    const t = i / rings, radius = from + (to - from) * t ** .8
    path.getPointAt(t, p)
    for (let j = 0; j <= sides; j++) {
      const k = i * (sides + 1) + j
      v.fromBufferAttribute(position, k).sub(p).multiplyScalar(radius * (1 + rough * Math.sin((j % sides) * 2.4 + i * .9))).add(p)
      position.setXYZ(k, v.x, v.y, v.z)
      p.toArray(core, k * 3)
      born[k] = birth[0] + (birth[1] - birth[0]) * t
    }
  }
  geometry.setAttribute('aCore', new BufferAttribute(core, 3))
  geometry.setAttribute('aBirth', new BufferAttribute(born, 1))
  return { path, geometry }
}
export const merge = (list: BufferGeometry[]) => mergeGeometries(list)!

/** Faz o material crescer com `grow` de 0 a 1. */
export function growing<M extends Material>(material: M, uniforms: { grow: { value: number } }): M {
  material.onBeforeCompile = (shader) => {
    shader.uniforms.uGrow = uniforms.grow
    shader.vertexShader = 'attribute vec3 aCore; attribute float aBirth; uniform float uGrow;\n' + shader.vertexShader.replace('#include <begin_vertex>', 'vec3 transformed = mix(aCore, position, smoothstep(0., .16, uGrow * 1.16 - aBirth));')
  }
  return material
}

export const loadPlant = (name: 'samambaia' | 'calathea') => new GLTFLoader().loadAsync(`/3d/${name}.gltf`).then((g) => {
  const pieces: Mesh[] = []
  g.scene.updateMatrixWorld(true)
  g.scene.traverse((o) => { if (o instanceof Mesh) pieces.push(o) })
  // Cada peça volta à origem, para ser plantada onde a cena quiser.
  return pieces.map((m) => {
    const geometry = (m.geometry as BufferGeometry).clone()
    // Os arquivos guardam números compactos; mover a peça exige precisão inteira.
    for (const name of ['position', 'normal', 'tangent']) {
      const from = geometry.getAttribute(name)
      if (!from) continue
      const to = new Float32Array(from.count * from.itemSize)
      for (let i = 0; i < from.count; i++) for (let k = 0; k < from.itemSize; k++) to[i * from.itemSize + k] = from.getComponent(i, k)
      geometry.setAttribute(name, new BufferAttribute(to, from.itemSize))
    }
    geometry.applyMatrix4(m.matrixWorld)
    geometry.computeBoundingBox()
    const box = geometry.boundingBox!, middle = box.getCenter(new Vector3())
    geometry.translate(-middle.x, -box.min.y, -middle.z)
    return new Mesh(geometry, m.material as Material)
  })
})
export const ease = (t: number) => 1 - (1 - Math.min(1, Math.max(0, t))) ** 3
