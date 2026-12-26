/** Situação de hoje, que segue as datas do cadastro. */
export const STATUS: Record<string, string> = { ACTIVE: 'Ativo', ON_LEAVE: 'Afastado', UPCOMING: 'Admissão prevista', TERMINATED: 'Desligado', WITHDRAWN: 'Não admitido' }
/** O que uma pessoa pode registrar: a admissão prevista resulta da data, não de escolha. */
export const STATUS_INPUT: Record<string, string> = Object.fromEntries(Object.entries(STATUS).filter(([k]) => k !== 'UPCOMING'))
export const STATUS_FILTER: Record<string, string> = { PRESENT: 'No quadro', ...STATUS }
export const statusTone = (status: string) => (status === 'ACTIVE' ? 'ok' : status === 'ON_LEAVE' || status === 'UPCOMING' ? 'warn' : 'off')
export const CATEGORY: Record<string, string> = {
  PAYROLL: 'Folha de pagamento', TIME: 'Ponto', BENEFITS: 'Benefícios', RECRUITING: 'Recrutamento',
  OCCUPATIONAL_HEALTH: 'Medicina ocupacional', DOCUMENTS: 'Documentos', HR: 'Gestão de pessoas', OTHER: 'Outros',
}
export const METHOD: Record<string, string> = {
  FILE: 'Arquivo', API: 'API', WEBHOOK: 'Webhook', DATABASE: 'Banco de dados', MANUAL: 'Digitação',
}
export const STRUCTURE = { UNITS: 'Unidades', DEPARTMENTS: 'Departamentos', POSITIONS: 'Cargos', COST_CENTERS: 'Centros de custo' } as const

const dateTime = new Intl.DateTimeFormat('pt-BR', { dateStyle: 'short', timeStyle: 'short' })
const relative = new Intl.RelativeTimeFormat('pt-BR', { numeric: 'auto' })
const money = new Intl.NumberFormat('pt-BR', { style: 'currency', currency: 'BRL' })

export const formatDateTime = (iso: string) => dateTime.format(new Date(iso))
/** Datas sem hora não passam por Date, para não mudarem de dia com o fuso. */
export const formatDate = (iso: string) => iso.split('-').reverse().join('/')

/** O dia de hoje aqui, no formato das datas do cadastro. */
export const today = () => { const d = new Date(); return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}` }

export function ago(iso: string) {
  const minutes = Math.round((new Date(iso).getTime() - Date.now()) / 60000)
  if (Math.abs(minutes) < 1) return 'agora'
  if (Math.abs(minutes) < 60) return relative.format(minutes, 'minute')
  const hours = Math.round(minutes / 60)
  if (Math.abs(hours) < 24) return relative.format(hours, 'hour')
  const days = Math.round(hours / 24)
  return Math.abs(days) < 45 ? relative.format(days, 'day') : formatDate(iso.slice(0, 10))
}

export function formatValue(type: string, value: string) {
  if (type === 'DATE') return /^\d{4}-/.test(value) ? formatDate(value) : value
  if (type === 'STATUS') return STATUS[value] ?? value
  if (type === 'MONEY') return /^\d/.test(value) ? money.format(Number(value)) : value
  if (type === 'CPF') return value.replace(/^(\d{3})(\d{3})(\d{3})(\d{2})$/, '$1.$2.$3-$4')
  return value
}

export function formatTaxId(value: string | null) {
  return value?.replace(/^(.{2})(.{3})(.{3})(.{4})(.{2})$/, '$1.$2.$3/$4-$5') ?? '—'
}

/** Aceita "4.500,50", "4500,50" e "4500.50". */
export const parseMoney = (raw: string) => {
  const text = raw.replace(/[R$\s]/g, '')
  return text.includes(',') ? text.replace(/\./g, '').replace(',', '.') : /^\d{1,3}(\.\d{3})+$/.test(text) ? text.replace(/\./g, '') : text
}

export const plural = (n: number, one: string, many: string) => `${n.toLocaleString('pt-BR')} ${n === 1 ? one : many}`
