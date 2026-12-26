import { Bell, ChartSpline, FileText, Leaf, ListTodo, Network, Settings2, Sparkles, Sprout, UserRoundSearch, UsersRound, type LucideIcon } from 'lucide-react'
import { useCan, useSession, type Permission } from './api'
import { useAssistant } from './pages/Assistant'

/** Mapa da plataforma: alimenta a barra lateral, as abas do celular e a busca. */
export interface Area { to: string; label: string; icon: LucideIcon; match: RegExp; items: [string, string][] }

export const ADMIN: [string, string, Permission][] = [
  ['usuarios', 'Usuários', 'USERS_VIEW'], ['perfis', 'Perfis de acesso', 'USERS_VIEW'],
  ['estrutura', 'Estrutura', 'ORG_MANAGE'], ['empresa', 'Empresa', 'COMPANY_MANAGE'], ['privacidade', 'Privacidade', 'PRIVACY_VIEW'], ['auditoria', 'Auditoria', 'AUDIT_VIEW'],
]

export function useAreas(): { work: Area[]; system: Area[] } {
  const can = useCan()
  const s = useSession().data!
  const assistant = useAssistant(can('ASSISTANT_USE')).data
  const list = (...items: (false | [string, string])[]) => items.filter(Boolean) as [string, string][]
  const admin = ADMIN.filter(([, , p]) => can(p)).map(([to, label]) => ['/administracao/' + to, label] as [string, string])
  const work: (false | undefined | Area)[] = [
    can('PEOPLE_VIEW') && { to: '/', label: 'Visão geral', icon: Leaf, match: /^\/$/, items: [] },
    can('PEOPLE_VIEW') && { to: '/pessoas', label: 'Pessoas', icon: UsersRound, match: /^\/pessoas/, items: [['/pessoas', 'Colaboradores'], ['/pessoas/vencimentos', 'Vencimentos'], ['/pessoas/ausencias', 'Férias e afastamentos'], ['/pessoas/presenca', 'Lista de presença']] },
    can('TASKS_USE') && {
      to: '/tarefas', label: 'Operações', icon: ListTodo, match: /^\/(tarefas|processos|calendario|pedidos|equipe|modelos|automacoes)/,
      items: list(['/tarefas', 'Tarefas'], ['/processos', 'Processos'], ['/calendario', 'Calendário'], ['/pedidos', 'Pedidos ao RH'], can('TASKS_MANAGE') && ['/equipe', 'Carga da equipe'], can('TASKS_MANAGE') && ['/modelos', 'Modelos de processo'], can('AUTOMATIONS_MANAGE') && ['/automacoes', 'Automações']),
    },
    can('DOCUMENTS_VIEW') && { to: '/documentos', label: 'Documentos', icon: FileText, match: /^\/documentos/, items: list(['/documentos', 'Todos os documentos'], can('PEOPLE_VIEW') && ['/documentos/faltam', 'O que falta'], can('DOCUMENTS_MANAGE') && ['/documentos/categorias', 'Categorias']) },
    (can('RECRUITING_MANAGE') || can('RECRUITING_TAKE_PART')) && { to: '/vagas', label: 'Vagas', icon: UserRoundSearch, match: /^\/(vagas|candidatos)/, items: [] },
    can('PEOPLE_VIEW') && { to: '/relatorios', label: 'Relatórios', icon: ChartSpline, match: /^\/relatorios/, items: list(['/relatorios', 'Montar relatório'], !s.scoped && ['/relatorios/fechamento', 'Fechamento do mês']) },
    can('SOURCES_VIEW') && { to: '/integracoes', label: 'Integrações', icon: Network, match: /^\/integracoes/, items: list(['/integracoes', 'Fontes de dados'], ['/integracoes/saude', 'Saúde das integrações'], ['/integracoes/importacoes', 'Importações'], ['/integracoes/oficiais', 'Fonte oficial por campo'], can('PEOPLE_VIEW') && ['/integracoes/comparar', 'Comparar fontes']) },
    assistant?.available && assistant.enabled && { to: '/assistente', label: 'Assistente', icon: Sparkles, match: /^\/assistente/, items: [] },
  ]
  const system: (false | null | Area)[] = [
    !!s.tenantId && { to: '/avisos', label: 'Avisos', icon: Bell, match: /^\/avisos/, items: [] },
    admin.length > 0 && { to: admin[0]![0], label: 'Administração', icon: Settings2, match: /^\/administracao/, items: admin },
    s.user!.platformAdmin && { to: '/plataforma', label: 'Plataforma', icon: Sprout, match: /^\/plataforma/, items: [['/plataforma', 'Empresas'], ['/plataforma/auditoria', 'Auditoria da plataforma']] },
  ]
  return { work: work.filter(Boolean) as Area[], system: system.filter(Boolean) as Area[] }
}
