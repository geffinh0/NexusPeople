import { LazyMotion, MotionConfig } from 'motion/react'
import { useEffect, useRef, type ReactNode } from 'react'
import { calm, useCalm } from './prefs'

/* Movimento: explica de onde algo veio ou o que mudou. Nunca atrasa um clique nem a leitura. */
export const DURATION = { instant: .16, fast: .22, normal: .38, expressive: .55, cinematic: .8 }
export const EASE = { standard: [.22, 1, .36, 1], entrance: [.16, 1, .3, 1], exit: [.4, 0, 1, 1] } as const
export const SPRING = { type: 'spring', stiffness: 420, damping: 38, mass: .9 } as const

const features = () => import('motion/react').then((m) => m.domMax)

export const Motion = ({ children }: { children: ReactNode }) => (
  <LazyMotion features={features} strict><MotionConfig reducedMotion={useCalm() ? 'always' : 'never'}>{children}</MotionConfig></LazyMotion>
)

/** Número que cresce até o valor. Parte perto do final, para já ser lido como a grandeza certa. */
export function Count({ value, format = (v) => v.toLocaleString('pt-BR') }: { value: number; format?: (v: number) => string }) {
  const ref = useRef<HTMLSpanElement>(null), shown = useRef<number | null>(null)
  useEffect(() => {
    const el = ref.current!, from = shown.current ?? Math.round(value * .7)
    shown.current = value
    if (calm() || from === value) { el.textContent = format(value); return }
    const start = performance.now()
    let frame = requestAnimationFrame(function step(now) {
      const t = Math.min(1, (now - start) / 700)
      el.textContent = format(t === 1 ? value : Math.round(from + (value - from) * (1 - (1 - t) ** 4)))
      if (t < 1) frame = requestAnimationFrame(step)
    })
    return () => { cancelAnimationFrame(frame); el.textContent = format(value) }
  }, [value])
  return <span ref={ref}>{format(value)}</span>
}

/** Entrada de página, sem desmontar nada: só acompanha a troca de endereço. */
export function useReveal(key: string) {
  const ref = useRef<HTMLElement>(null)
  useEffect(() => {
    if (calm()) return
    const run = ref.current!.animate([{ opacity: 0, transform: 'translateY(10px)' }, { opacity: 1, transform: 'none' }], { duration: 420, easing: `cubic-bezier(${EASE.entrance})` })
    return () => run.cancel()
  }, [key])
  return ref
}
