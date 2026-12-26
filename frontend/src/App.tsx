import { useEffect, useState } from 'react'
import { Link, Navigate, NavLink, Outlet, Route, Routes, useLocation } from 'react-router'
import { api, useCan, useSession, type Permission, type Session } from './api'
import { AcceptInvitation, Account, Login, SignInAgain } from './pages/Access'
import { AuditLog, Company, Roles, Structure, Users } from './pages/Admin'
import { Assistant, useAssistant } from './pages/Assistant'
import { AutomationPage, Automations } from './pages/Automations'
import { ConnectorPage } from './pages/Connector'
import { Months } from './pages/Months'
import { DocumentCategories, Documents, MissingDocuments } from './pages/Documents'
import { ImportPage, Imports } from './pages/Imports'
import { Overview } from './pages/Overview'
import { Deadlines, NewPerson, People } from './pages/People'
import { PersonPage } from './pages/Person'
import { Platform } from './pages/Platform'
import { Privacy } from './pages/Privacy'
import { CandidatePage, Vacancies, VacancyPage } from './pages/Recruiting'
import { Reports } from './pages/Reports'
import { Authorities, Compare, Sources } from './pages/Sources'
import { Calendar, NotificationsPage, Processes, ProcessPage, Requests, TaskPage, Tasks, Templates, useInbox, Workload } from './pages/Tasks'
import { Empty, Loaded, Logo } from './ui'

const ADMIN: [string, string, Permission | null][] = [
  ['usuarios', 'Usuários', 'USERS_VIEW'], ['perfis', 'Perfis de acesso', 'USERS_VIEW'],
  ['estrutura', 'Estrutura', 'ORG_MANAGE'], ['empresa', 'Empresa', 'COMPANY_MANAGE'], ['privacidade', 'Privacidade', 'PRIVACY_MANAGE'], ['auditoria', 'Auditoria', 'AUDIT_VIEW'],
]

export function App() {
  const session = useSession()
  const path = useLocation().pathname
  if (path === '/convite') return <AcceptInvitation />
  return (
    <Loaded query={session}>
      {(s) => !s.user ? <Login /> : (
        <Routes>
          <Route element={<><Shell session={s} />{s.expired && <SignInAgain session={s} />}</>}>
            <Route index element={<Home session={s} />} />
            <Route path="pessoas" element={<Need permission="PEOPLE_VIEW"><Tabs base="/pessoas" items={[['', 'Colaboradores'], ['vencimentos', 'Vencimentos']]} /></Need>}>
              <Route index element={<People />} />
              <Route path="vencimentos" element={<Deadlines />} />
            </Route>
            <Route path="pessoas/nova" element={<Need permission="PEOPLE_EDIT"><NewPerson /></Need>} />
            <Route path="pessoas/:id" element={<Need permission="PEOPLE_VIEW"><PersonPage /></Need>} />
            <Route element={<Need permission="TASKS_USE"><WorkTabs /></Need>}>
              <Route path="tarefas" element={<Tasks />} />
              <Route path="processos" element={<Processes />} />
              <Route path="calendario" element={<Calendar />} />
              <Route path="pedidos" element={<Requests />} />
              <Route path="equipe" element={<Need permission="TASKS_MANAGE"><Workload /></Need>} />
              <Route path="automacoes" element={<Need permission="AUTOMATIONS_MANAGE"><Automations /></Need>} />
              <Route path="modelos" element={<Need permission="TASKS_MANAGE"><Templates /></Need>} />
            </Route>
            <Route path="tarefas/:id" element={<Need permission="TASKS_USE"><TaskPage /></Need>} />
            <Route path="processos/:id" element={<Need permission="TASKS_USE"><ProcessPage /></Need>} />
            <Route path="automacoes/:id" element={<Need permission="AUTOMATIONS_MANAGE"><AutomationPage /></Need>} />
            <Route path="documentos" element={<Need permission="DOCUMENTS_VIEW"><DocumentTabs /></Need>}>
              <Route index element={<Documents />} />
              <Route path="faltam" element={<Need permission="PEOPLE_VIEW"><MissingDocuments /></Need>} />
              <Route path="categorias" element={<Need permission="DOCUMENTS_MANAGE"><DocumentCategories /></Need>} />
            </Route>
            <Route path="vagas" element={<Need permission="RECRUITING_MANAGE"><Vacancies /></Need>} />
            <Route path="vagas/:id" element={<Need permission="RECRUITING_MANAGE"><VacancyPage /></Need>} />
            <Route path="candidatos/:id" element={<Need permission="RECRUITING_MANAGE"><CandidatePage /></Need>} />
            <Route path="assistente" element={<Need permission="ASSISTANT_USE"><Assistant /></Need>} />
            <Route path="avisos" element={<NotificationsPage />} />
            <Route path="relatorios" element={<Need permission="PEOPLE_VIEW"><Tabs base="/relatorios" items={[['', 'Relatórios'], ...(s.scoped ? [] : [['fechamento', 'Fechamento do mês'] as [string, string]])]} /></Need>}>
              <Route index element={<Reports />} />
              <Route path="fechamento" element={<Months />} />
            </Route>
            <Route path="integracoes" element={<Need permission="SOURCES_VIEW"><Tabs base="/integracoes" items={[['', 'Fontes de dados'], ['importacoes', 'Importações'], ['oficiais', 'Fonte oficial por campo'], ...(s.permissions.includes('PEOPLE_VIEW') ? [['comparar', 'Comparar fontes'] as [string, string]] : [])]} /></Need>}>
              <Route index element={<Sources />} />
              <Route path="importacoes" element={<Imports />} />
              <Route path="importacoes/:id" element={<ImportPage />} />
              <Route path="conexao/:source" element={<Need permission="SOURCES_MANAGE"><ConnectorPage /></Need>} />
              <Route path="oficiais" element={<Authorities />} />
              <Route path="comparar" element={<Need permission="PEOPLE_VIEW"><Compare /></Need>} />
            </Route>
            <Route path="administracao" element={<AdminTabs />}>
              <Route index element={<AdminStart />} />
              <Route path="usuarios" element={<Need permission="USERS_VIEW"><Users /></Need>} />
              <Route path="perfis" element={<Need permission="USERS_VIEW"><Roles /></Need>} />
              <Route path="estrutura" element={<Need permission="ORG_MANAGE"><Structure /></Need>} />
              <Route path="empresa" element={<Need permission="COMPANY_MANAGE"><Company /></Need>} />
              <Route path="privacidade" element={<Need permission="PRIVACY_MANAGE">{s.scoped ? <Empty title="Só quem vê a empresa toda cuida da privacidade" /> : <Privacy />}</Need>} />
              <Route path="auditoria" element={<Need permission="AUDIT_VIEW"><AuditLog path="/audit" /></Need>} />
            </Route>
            {s.user.platformAdmin && <Route path="plataforma" element={<Tabs base="/plataforma" items={[['', 'Empresas'], ['auditoria', 'Auditoria da plataforma']]} />}>
              <Route index element={<Platform />} />
              <Route path="auditoria" element={<AuditLog path="/platform/audit" />} />
            </Route>}
            <Route path="conta" element={<Account />} />
            <Route path="*" element={<Empty title="Página não encontrada"><Link to="/">Voltar ao início</Link></Empty>} />
          </Route>
        </Routes>
      )}
    </Loaded>
  )
}

function Home({ session }: { session: Session }) {
  if (session.permissions.includes('PEOPLE_VIEW')) return <Overview />
  if (session.permissions.includes('TASKS_USE')) return <Navigate to="/tarefas" replace />
  if (session.permissions.includes('RECRUITING_MANAGE')) return <Navigate to="/vagas" replace />
  if (session.permissions.includes('DOCUMENTS_VIEW')) return <Navigate to="/documentos" replace />
  if (session.tenantId) {
    const first = ADMIN.find(([, , p]) => p && session.permissions.includes(p))
    if (first) return <Navigate to={'/administracao/' + first[0]} replace />
    if (session.permissions.includes('SOURCES_VIEW')) return <Navigate to="/integracoes" replace />
  }
  if (session.user?.platformAdmin) return <Navigate to="/plataforma" replace />
  return <Empty title="O seu acesso ainda não tem permissões"><p>Peça a quem administra a empresa para revisar o seu perfil.</p></Empty>
}

function Need({ permission, children }: { permission: Permission; children: React.ReactNode }) {
  return useCan()(permission) ? children : <Empty title="Você não tem acesso a esta área"><p>Se precisar dela, fale com quem administra a empresa.</p></Empty>
}

function AdminStart() {
  const can = useCan()
  const first = ADMIN.find(([, , p]) => !p || can(p))
  return first ? <Navigate to={first[0]} replace /> : null
}

function AdminTabs() {
  const can = useCan()
  if (!ADMIN.some(([, , p]) => !p || can(p))) return <Empty title="Você não tem acesso a esta área"><p>Se precisar dela, fale com quem administra a empresa.</p></Empty>
  return <Tabs base="/administracao" items={ADMIN.filter(([, , p]) => !p || can(p)).map(([to, text]) => [to, text])} />
}

function DocumentTabs() {
  const can = useCan()
  return <Tabs base="/documentos" items={[['', 'Documentos'], ...(can('PEOPLE_VIEW') ? [['faltam', 'O que falta'] as [string, string]] : []), ...(can('DOCUMENTS_MANAGE') ? [['categorias', 'Categorias'] as [string, string]] : [])]} />
}

function WorkTabs() {
  const can = useCan()
  return <Tabs base="" items={[['tarefas', 'Tarefas'], ['processos', 'Processos'], ['calendario', 'Calendário'], ['pedidos', 'Pedidos ao RH'], ...(can('TASKS_MANAGE') ? [['equipe', 'Carga da equipe'], ['modelos', 'Modelos de processo']] as [string, string][] : []), ...(can('AUTOMATIONS_MANAGE') ? [['automacoes', 'Automações'] as [string, string]] : [])]} />
}

function Tabs({ base, items }: { base: string; items: [string, string][] }) {
  return (
    <>
      <nav className="tabs" aria-label="Seções">
        {items.map(([to, text]) => <NavLink key={to} to={to ? `${base}/${to}` : base} end={!to}>{text}</NavLink>)}
      </nav>
      <Outlet />
    </>
  )
}

function Shell({ session }: { session: Session }) {
  const can = useCan()
  const { pathname, key } = useLocation()
  const [open, setOpen] = useState(false)
  useEffect(() => setOpen(false), [key])

  const unread = useInbox(!!session.tenantId).data?.unread ?? 0
  const assistant = useAssistant(can('ASSISTANT_USE')).data
  const admin = ADMIN.find(([, , p]) => p && can(p))
  const links = [
    can('PEOPLE_VIEW') && ['/', 'Visão geral'],
    can('TASKS_USE') && ['/tarefas', 'Tarefas e processos'],
    can('PEOPLE_VIEW') && ['/pessoas', 'Pessoas'],
    can('DOCUMENTS_VIEW') && ['/documentos', 'Documentos'],
    can('RECRUITING_MANAGE') && ['/vagas', 'Vagas'],
    can('PEOPLE_VIEW') && ['/relatorios', 'Relatórios'],
    assistant?.available && assistant.enabled && ['/assistente', 'Assistente'],
    can('SOURCES_VIEW') && ['/integracoes', 'Integrações'],
    admin && ['/administracao/' + admin[0], 'Administração'],
    session.tenantId && ['/avisos', 'Avisos'],
    session.user!.platformAdmin && ['/plataforma', 'Plataforma'],
  ].filter(Boolean) as [string, string][]

  /** Recarrega tudo: nada do acesso anterior pode ficar na memória da página. */
  const reset = () => location.assign('/')
  return (
    <div className="shell">
      <a className="skip" href="#conteudo">Ir para o conteúdo</a>
      <aside className={open ? 'rail open' : 'rail'}>
        <div className="rail-top">
          <Link to="/" aria-label="Início"><Logo /></Link>
          <button type="button" className="menu" aria-expanded={open} onClick={() => setOpen(!open)}>{open ? 'Fechar' : 'Menu'}{!open && unread > 0 && <span className="badge" aria-label={`${unread} avisos não lidos`}>{unread}</span>}</button>
        </div>
        <div className="rail-body">
          {session.companies.length > 0 && (
            <label className="company">
              <span>Empresa</span>
              {session.companies.length === 1 && session.tenantId ? <b>{session.companies[0]!.company}</b> : (
                <select value={session.tenantId ?? ''} onChange={(e) => api('PUT', '/session/company', { tenantId: e.target.value }).then(reset)}>
                  {!session.tenantId && <option value="">Escolha…</option>}
                  {session.companies.map((c) => <option key={c.tenantId} value={c.tenantId}>{c.company}</option>)}
                </select>
              )}
            </label>
          )}
          <nav aria-label="Principal">
            {links.map(([to, text]) => {
              const root = '/' + to.split('/')[1]
              const active = root === '/' ? pathname === '/' : pathname.startsWith(root) || (root === '/vagas' && pathname.startsWith('/candidatos')) || (root === '/tarefas' && /^\/(processos|calendario|pedidos|equipe|modelos|automacoes)/.test(pathname))
              return <Link key={to} to={to} className={active ? 'active' : ''} aria-current={active ? 'page' : undefined}>{text}{to === '/avisos' && unread > 0 && <span className="badge" aria-label={`${unread} não lidos`}>{unread}</span>}</Link>
            })}
          </nav>
          <div className="me">
            <b>{session.user!.name}</b>
            <span>{session.roleName ?? (session.user!.platformAdmin ? 'Administrador geral' : '')}{session.scoped && ' · acesso restrito'}</span>
            <div><Link to="/conta">Minha conta</Link><button type="button" onClick={() => api('DELETE', '/session').then(reset)}>Sair</button></div>
          </div>
        </div>
      </aside>
      <main id="conteudo"><Outlet /></main>
    </div>
  )
}
