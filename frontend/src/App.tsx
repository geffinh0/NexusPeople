import { useState } from 'react'
import { Link, Navigate, NavLink, Outlet, Route, Routes, useLocation } from 'react-router'
import { useCan, useSession, type Permission, type Session } from './api'
import { AcceptInvitation, Account, AskAccess, Login, ResetPassword, SignInAgain } from './pages/Access'
import { AuditLog, Company, Roles, Structure, Users } from './pages/Admin'
import { Assistant } from './pages/Assistant'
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
import { Attendance } from './pages/BulkPeople'
import { IntegrationHealth } from './pages/Health'
import { AbsencesPage } from './pages/Absences'
import { Calendar, NotificationsPage, Processes, ProcessPage, Requests, TaskPage, Tasks, Templates, Workload } from './pages/Tasks'
import { ADMIN, useAreas } from './nav'
import { Shell } from './Shell'
import { Button, Empty, Loaded } from './ui'

export function App() {
  const session = useSession()
  const path = useLocation().pathname
  if (path === '/convite') return <AcceptInvitation />
  if (path === '/senha') return <ResetPassword />
  return (
    <Loaded query={session}>
      {(s) => !s.user ? <Login /> : (
        <Routes>
          <Route element={<><Shell session={s} />{s.expired && <SignInAgain session={s} />}</>}>
            <Route index element={<Home session={s} />} />
            <Route path="pessoas" element={<Need permission="PEOPLE_VIEW"><Tabs /></Need>}>
              <Route index element={<People />} />
              <Route path="vencimentos" element={<Deadlines />} />
              <Route path="ausencias" element={<AbsencesPage />} />
              <Route path="presenca" element={<Attendance />} />
            </Route>
            <Route path="pessoas/nova" element={<Need permission="PEOPLE_EDIT"><NewPerson /></Need>} />
            <Route path="pessoas/:id" element={<Need permission="PEOPLE_VIEW"><PersonPage /></Need>} />
            <Route element={<Need permission="TASKS_USE"><Tabs /></Need>}>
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
            <Route path="documentos" element={<Need permission="DOCUMENTS_VIEW"><Tabs /></Need>}>
              <Route index element={<Documents />} />
              <Route path="faltam" element={<Need permission="PEOPLE_VIEW"><MissingDocuments /></Need>} />
              <Route path="categorias" element={<Need permission="DOCUMENTS_MANAGE"><DocumentCategories /></Need>} />
            </Route>
            <Route path="vagas" element={<Need permission="RECRUITING_TAKE_PART" or="RECRUITING_MANAGE"><Vacancies /></Need>} />
            <Route path="vagas/:id" element={<Need permission="RECRUITING_TAKE_PART" or="RECRUITING_MANAGE"><VacancyPage /></Need>} />
            <Route path="candidatos/:id" element={<Need permission="RECRUITING_TAKE_PART" or="RECRUITING_MANAGE"><CandidatePage /></Need>} />
            <Route path="assistente" element={<Need permission="ASSISTANT_USE"><Assistant /></Need>} />
            <Route path="avisos" element={<NotificationsPage />} />
            <Route path="relatorios" element={<Need permission="PEOPLE_VIEW"><Tabs /></Need>}>
              <Route index element={<Reports />} />
              <Route path="fechamento" element={<Months />} />
            </Route>
            <Route path="integracoes" element={<Need permission="SOURCES_VIEW"><Tabs /></Need>}>
              <Route index element={<Sources />} />
              <Route path="saude" element={<IntegrationHealth />} />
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
              <Route path="privacidade" element={<Need permission="PRIVACY_VIEW">{s.scoped ? <Empty title="Só quem vê a empresa toda cuida da privacidade" /> : <Privacy />}</Need>} />
              <Route path="auditoria" element={<Need permission="AUDIT_VIEW"><AuditLog path="/audit" /></Need>} />
            </Route>
            {s.user.platformAdmin && <Route path="plataforma" element={<Tabs />}>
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
  if (session.permissions.includes('RECRUITING_MANAGE') || session.permissions.includes('RECRUITING_TAKE_PART')) return <Navigate to="/vagas" replace />
  if (session.permissions.includes('DOCUMENTS_VIEW')) return <Navigate to="/documentos" replace />
  if (session.tenantId) {
    const first = ADMIN.find(([, , p]) => session.permissions.includes(p))
    if (first) return <Navigate to={'/administracao/' + first[0]} replace />
    if (session.permissions.includes('SOURCES_VIEW')) return <Navigate to="/integracoes" replace />
  }
  if (session.user?.platformAdmin) return <Navigate to="/plataforma" replace />
  return <Empty title="O seu acesso ainda não tem permissões"><p>Peça a quem administra a empresa para revisar o seu perfil.</p></Empty>
}

function Need({ permission, or, children }: { permission: Permission; or?: Permission; children: React.ReactNode }) {
  const can = useCan()
  return can(permission) || or && can(or) ? children : <NoAccess permission={permission} />
}

function NoAccess({ permission }: { permission?: Permission }) {
  const [asking, setAsking] = useState(false)
  return (
    <>
    <Empty title="Você não tem acesso a esta área">
      <p>Se precisar dela, peça a quem administra a empresa.</p>
      {useSession().data?.tenantId && <Button onClick={() => setAsking(true)}>Pedir acesso</Button>}
    </Empty>
    {asking && <AskAccess permission={permission} onClose={() => setAsking(false)} />}
    </>
  )
}

function AdminStart() {
  const can = useCan()
  const first = ADMIN.find(([, , p]) => can(p))
  return first ? <Navigate to={first[0]} replace /> : null
}

function AdminTabs() {
  const can = useCan()
  if (!ADMIN.some(([, , p]) => can(p))) return <NoAccess />
  return <Tabs />
}

/** As mesmas seções da barra lateral, para quando ela está recolhida ou no celular. */
function Tabs() {
  const { pathname } = useLocation()
  const { work, system } = useAreas()
  const area = [...work, ...system].find((a) => a.match.test(pathname))
  return (
    <>
      {area && area.items.length > 1 && <nav className="tabs" aria-label="Seções">{area.items.map(([to, text]) => <NavLink key={to} to={to} end={to.split('/').length === 2}>{text}</NavLink>)}</nav>}
      <Outlet />
    </>
  )
}
