import { useEffect, useRef, useState } from 'react'
import { useSession } from './api'

const PREFIX = 'nexus-rascunho:', LIFE = 7 * 864e5

/**
 * O que foi digitado e ainda não foi enviado continua ali se a página fechar ou a conexão cair. Fica só neste navegador,
 * por pessoa e empresa, por até sete dias. Nunca use com dado sensível: o que é guardado aqui não é cifrado.
 */
export function useDraft<T>(name: string, initial: T): [T, (v: T) => void, () => void] {
  const session = useSession().data
  const key = `${PREFIX}${session?.user?.id}:${session?.tenantId}:${name}`
  const [value, setValue] = useState<T>(() => read(key) ?? initial)
  const gone = useRef(false)
  const first = useRef(JSON.stringify(initial))
  useEffect(() => {
    if (gone.current) return
    const text = JSON.stringify(value)
    try { if (text === first.current) localStorage.removeItem(key); else localStorage.setItem(key, JSON.stringify({ at: Date.now(), value })) } catch { /* sem espaço ou bloqueado: segue sem rascunho */ }
  }, [key, value])
  return [value, (v) => { gone.current = false; setValue(v) }, () => { gone.current = true; localStorage.removeItem(key); setValue(initial) }]
}

function read<T>(key: string): T | undefined {
  try {
    const saved = JSON.parse(localStorage.getItem(key) ?? 'null') as { at: number; value: T } | null
    if (saved && Date.now() - saved.at < LIFE) return saved.value
    localStorage.removeItem(key)
  } catch { /* conteúdo ilegível: começa do zero */ }
  return undefined
}

/** Ao sair da conta, o computador pode passar para outra pessoa. */
export const forgetDrafts = () => Object.keys(localStorage).filter((k) => k.startsWith(PREFIX)).forEach((k) => localStorage.removeItem(k))
