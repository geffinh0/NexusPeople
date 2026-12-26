import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useRef } from 'react'
import { toast } from './ui'

export type Permission =
  | 'PEOPLE_VIEW' | 'PEOPLE_EDIT' | 'PEOPLE_RESOLVE' | 'PEOPLE_SENSITIVE' | 'PAYROLL_TOTALS' | 'SOURCES_VIEW' | 'SOURCES_MANAGE' | 'IMPORTS_RUN' | 'REPORTS_EXPORT' | 'VIEWS_SHARE' | 'TASKS_USE' | 'TASKS_MANAGE' | 'AUTOMATIONS_MANAGE' | 'ASSISTANT_USE'
  | 'ORG_MANAGE' | 'USERS_VIEW' | 'USERS_MANAGE' | 'ROLES_MANAGE' | 'COMPANY_MANAGE' | 'AUDIT_VIEW' | 'PRIVACY_VIEW' | 'PRIVACY_MANAGE' | 'PRIVACY_ERASE'
  | 'DOCUMENTS_VIEW' | 'DOCUMENTS_ATTACH' | 'DOCUMENTS_MANAGE' | 'DOCUMENTS_RESTRICTED' | 'RECRUITING_MANAGE' | 'RECRUITING_TAKE_PART' | 'RECRUITING_DELETE' | 'APPROVALS_DECIDE'

export interface Session {
  user: { id: string; email: string; name: string; platformAdmin: boolean } | null
  tenantId: string | null
  roleName: string | null
  permissions: Permission[]
  scoped: boolean
  companies: { tenantId: string; company: string }[]
  /** A instalação envia e-mail, então a pessoa pode pedir nova senha sozinha. */
  passwordByEmail: boolean
  /** A sessão terminou no servidor; a página continua aberta para não perder o que foi digitado. */
  expired?: boolean
}
export interface Source {
  id: string; name: string; vendor: string | null; category: string; method: string; freshnessDays: number | null
  active: boolean; builtin: boolean; notes: string; lastReceivedAt: string | null; stale: boolean; people: number
}
export type StructureKind = 'UNITS' | 'DEPARTMENTS' | 'POSITIONS' | 'COST_CENTERS'
export interface StructureItem { id: string; name: string; code: string | null; active: boolean }
export type FieldType = 'TEXT' | 'CPF' | 'EMAIL' | 'STATUS' | 'DATE' | 'REFERENCE' | 'MONEY'
export interface Claim {
  sourceId: string; sourceName: string; value: string | null; display: string; method: string; receivedAt: string
  selected: boolean; decided: boolean; stale: boolean; transformation: string | null
}
export interface PersonField {
  field: string; label: string; type: FieldType; sensitive: boolean; conflict: boolean
  officialSourceId: string | null; claims: Claim[]
  /** Data sugerida pelas regras da empresa, quando nenhuma fonte a informou. */
  calculated: string | null
}
export interface Person {
  id: string; fullName: string; status: string; fields: PersonField[]
  externalIds: { sourceId: string; sourceName: string; externalId: string }[]
  periods: { hiredOn: string | null; terminatedOn: string | null }[]
  placements: { startsOn: string | null; department: string | null; unit: string | null; position: string | null; costCenter: string | null }[]
  /** Fontes que já informaram esta pessoa e não a trouxeram no último arquivo completo. */
  absentFrom: string[]
  scheduled: { id: string; effectiveOn: string; items: { label: string; display: string | null }[]; reason: string | null; status: 'PENDING' | 'FAILED'; message: string | null; actor: string | null }[]
  createdAt: string; updatedAt: string; anonymizedAt: string | null
}

export class ApiError extends Error {
  constructor(readonly status: number, message: string) { super(message) }
}

const cookie = (name: string) => document.cookie.split('; ').find((c) => c.startsWith(name + '='))?.slice(name.length + 1)

/** Envios que ficaram sem resposta. Repetir o mesmo envio usa a mesma chave, e o servidor não grava duas vezes. */
const unanswered = new Map<string, string>()
const bodyKey = (body: unknown) => (body instanceof FormData ? JSON.stringify([...body].map(([k, v]) => [k, v instanceof File ? [v.name, v.size, v.lastModified] : v])) : JSON.stringify(body))

async function send(method: string, path: string, body?: unknown): Promise<Response> {
  let response: Response
  const call = method === 'GET' ? '' : `${method} ${path} ${bodyKey(body)}`
  const key = unanswered.get(call) ?? crypto.randomUUID()
  try {
    response = await fetch('/api' + path, {
      method,
      headers: {
        ...(body === undefined || body instanceof FormData ? {} : { 'Content-Type': 'application/json' }),
        ...(method === 'GET' ? {} : { 'X-XSRF-TOKEN': cookie('XSRF-TOKEN') ?? '', 'Idempotency-Key': key }),
      },
      body: body === undefined || body instanceof FormData ? body : JSON.stringify(body),
    })
  } catch {
    if (call) unanswered.set(call, key)
    throw new ApiError(0, 'Sem conexão com o servidor. Verifique a rede e tente de novo.')
  }
  // 502 e 504 vêm do caminho até o servidor: ele pode ter gravado.
  if (response.status === 502 || response.status === 504) { if (call) unanswered.set(call, key) } else unanswered.delete(call)
  if (response.ok) return response
  const text = await response.text()
  let detail: string | undefined
  try { detail = JSON.parse(text).detail } catch { /* resposta sem corpo JSON */ }
  const fallback: Record<number, string> = {
    401: 'A sua sessão terminou. Entre de novo.',
    403: 'Você não tem permissão para fazer isso.',
  }
  const known = response.status === 422 || response.status === 409 || detail?.endsWith('.')
  throw new ApiError(response.status, (known && detail) || fallback[response.status] || 'Algo deu errado no servidor. Tente de novo em instantes.')
}

export async function api<T = void>(method: string, path: string, body?: unknown): Promise<T> {
  const text = await (await send(method, path, body)).text()
  return (text ? JSON.parse(text) : undefined) as T
}

export function saveFile(content: Blob, name: string) {
  const link = document.createElement('a')
  link.href = URL.createObjectURL(content)
  link.download = name
  link.click()
  URL.revokeObjectURL(link.href)
}

export async function download(path: string, body?: unknown) {
  const response = await send(body === undefined ? 'GET' : 'POST', path, body)
  const disposition = response.headers.get('Content-Disposition') ?? ''
  const encoded = /filename\*=UTF-8''([^;]+)/i.exec(disposition)?.[1]
  saveFile(await response.blob(), encoded ? decodeURIComponent(encoded) : /filename="?([^";]+)"?/.exec(disposition)?.[1] ?? 'arquivo')
}

export const useApi = <T>(path: string, enabled = true) =>
  useQuery({ queryKey: [path], queryFn: () => api<T>('GET', path), enabled })

/** Grava e atualiza tudo o que está em tela: os dados do Hub se relacionam entre si. */
export function useSave<V, R = void>(run: (value: V) => Promise<R>, message?: string, done?: (result: R) => void) {
  const client = useQueryClient()
  const running = useRef(new Set<string>())
  const mutation = useMutation({
    mutationFn: run,
    onSettled: (_, __, value) => { running.current.delete(keyOf(value)) },
    onSuccess: async (result) => {
      await client.invalidateQueries({ predicate: (q) => q.queryKey[0] !== 'import-preview' })
      if (message) toast(message)
      done?.(result)
    },
  })
  // O botão só se desabilita na próxima pintura; um clique duplo antes disso gravaria duas vezes.
  const mutate = ((value: V, options) => {
    if (running.current.has(keyOf(value))) return
    running.current.add(keyOf(value))
    mutation.mutate(value, options)
  }) as typeof mutation.mutate
  return { ...mutation, mutate }
}
const keyOf = (value: unknown) => JSON.stringify(value) ?? ''

export function useSession() {
  const client = useQueryClient()
  return useQuery({
    queryKey: ['/session'],
    queryFn: async () => {
      const now = await api<Session>('GET', '/session'), before = client.getQueryData<Session>(['/session'])
      return !now.user && before?.user ? { ...before, expired: true } : now
    },
  })
}
export function useCan() {
  const { data } = useSession()
  return (permission: Permission) => data?.permissions.includes(permission) ?? false
}
export const useStructure = () => useApi<Record<StructureKind, StructureItem[]>>('/structure')
