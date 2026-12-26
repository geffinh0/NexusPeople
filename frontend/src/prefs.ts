import { useSyncExternalStore } from 'react'

/** Preferências de aparência, guardadas neste navegador. */
interface Prefs { theme: 'noite' | 'dia'; motion: 'completo' | 'reduzido'; compact: boolean }
const KEY = 'nexus-aparencia'
const listeners = new Set<() => void>()
let prefs: Prefs = { theme: 'noite', motion: 'completo', compact: false }
try { prefs = { ...prefs, ...JSON.parse(localStorage.getItem(KEY) ?? '{}') } } catch { /* sem armazenamento: vale o padrão */ }

const apply = () => { document.documentElement.dataset.theme = prefs.theme; document.documentElement.dataset.motion = prefs.motion }
apply()

export function setPrefs(part: Partial<Prefs>) {
  prefs = { ...prefs, ...part }
  try { localStorage.setItem(KEY, JSON.stringify(prefs)) } catch { /* vale só enquanto a página estiver aberta */ }
  apply()
  listeners.forEach((l) => l())
}
const subscribe = (l: () => void) => { listeners.add(l); return () => { listeners.delete(l) } }
export const usePrefs = () => useSyncExternalStore(subscribe, () => prefs)

const query = matchMedia('(prefers-reduced-motion: reduce)')
/** Vale a escolha do sistema operacional ou a feita aqui, a que pedir menos movimento. */
export const calm = () => query.matches || prefs.motion === 'reduzido'
export const useCalm = () => useSyncExternalStore((l) => { const stop = subscribe(l); query.addEventListener('change', l); return () => { stop(); query.removeEventListener('change', l) } }, calm)
