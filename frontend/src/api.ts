import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { toast } from './ui'

export type Permission =
  | 'PEOPLE_VIEW' | 'PEOPLE_EDIT' | 'PEOPLE_RESOLVE' | 'PEOPLE_SENSITIVE' | 'SOURCES_VIEW' | 'SOURCES_MANAGE' | 'IMPORTS_RUN'
  | 'ORG_MANAGE' | 'USERS_VIEW' | 'USERS_MANAGE' | 'ROLES_MANAGE' | 'COMPANY_MANAGE' | 'AUDIT_VIEW'

export interface Session {
  user: { email: string; name: string; platformAdmin: boolean } | null
  tenantId: string | null
  roleName: string | null
  permissions: Permission[]
  scoped: boolean
  companies: { tenantId: string; company: string }[]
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
}
export interface Person {
  id: string; fullName: string; status: string; fields: PersonField[]
  externalIds: { sourceId: string; sourceName: string; externalId: string }[]
  createdAt: string; updatedAt: string
}

export class ApiError extends Error {
  constructor(readonly status: number, message: string) { super(message) }
}

const cookie = (name: string) => document.cookie.split('; ').find((c) => c.startsWith(name + '='))?.slice(name.length + 1)

export async function api<T = void>(method: string, path: string, body?: unknown): Promise<T> {
  let response: Response
  try {
    response = await fetch('/api' + path, {
      method,
      headers: {
        ...(body === undefined || body instanceof FormData ? {} : { 'Content-Type': 'application/json' }),
        ...(method === 'GET' ? {} : { 'X-XSRF-TOKEN': cookie('XSRF-TOKEN') ?? '' }),
      },
      body: body === undefined || body instanceof FormData ? body : JSON.stringify(body),
    })
  } catch {
    throw new ApiError(0, 'Sem conexão com o servidor. Verifique a rede e tente de novo.')
  }
  const text = await response.text()
  if (response.ok) return (text ? JSON.parse(text) : undefined) as T
  let detail: string | undefined
  try { detail = JSON.parse(text).detail } catch { /* resposta sem corpo JSON */ }
  const fallback: Record<number, string> = {
    401: 'A sua sessão terminou. Entre de novo.',
    403: 'Você não tem permissão para fazer isso.',
  }
  const known = response.status === 422 || response.status === 409 || detail?.endsWith('.')
  throw new ApiError(response.status, (known && detail) || fallback[response.status] || 'Algo deu errado no servidor. Tente de novo em instantes.')
}

export const useApi = <T>(path: string, enabled = true) =>
  useQuery({ queryKey: [path], queryFn: () => api<T>('GET', path), enabled })

/** Grava e atualiza tudo o que está em tela: os dados do Hub se relacionam entre si. */
export function useSave<V, R = void>(run: (value: V) => Promise<R>, message?: string, done?: (result: R) => void) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: run,
    onSuccess: async (result) => {
      await client.invalidateQueries({ predicate: (q) => q.queryKey[0] !== 'import-preview' })
      if (message) toast(message)
      done?.(result)
    },
  })
}

export const useSession = () => useApi<Session>('/session')
export function useCan() {
  const { data } = useSession()
  return (permission: Permission) => data?.permissions.includes(permission) ?? false
}
export const useStructure = () => useApi<Record<StructureKind, StructureItem[]>>('/structure')
