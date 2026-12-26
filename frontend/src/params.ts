import { useSearchParams, type NavigateOptions } from 'react-router'

type Next = Record<string, string> | ((now: URLSearchParams) => URLSearchParams)

/** Filtros no endereço. Parte do endereço atual, não do último desenho da tela: duas trocas seguidas não se perdem. */
export function useAddress() {
  const [params, setParams] = useSearchParams()
  return [params, (next: Next, options?: NavigateOptions) => setParams(typeof next === 'function' ? next(new URLSearchParams(window.location.search)) : next, options)] as const
}
