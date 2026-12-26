import { useAssistant } from './Assistant'
import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { api, download, useApi, useCan, useSave, useStructure, type Permission, type StructureItem, type StructureKind } from '../api'
import { Link, useSearchParams } from 'react-router'
import { formatDateTime, formatTaxId, METHOD, plural, STRUCTURE } from '../format'
import { Button, CheckList, CopyLink, Dialog, Empty, ErrorNote, Input, Loaded, PageHead, Select, Status } from '../ui'
import { FIELDS } from './People'

interface User { id: string; email: string; name: string; roleId: string; roleName: string; status: 'INVITED' | 'ACTIVE' | 'DISABLED'; departmentIds: string[]; unitIds: string[]; self: boolean }
interface Role { id: string; name: string; description: string; system: boolean; permissions: Permission[]; users: number }

export const inviteUrl = (token: string) => `${location.origin}/convite#${token}`

export function InviteDialog({ token, onClose }: { token: string; onClose: () => void }) {
  return (
    <Dialog title="Convite pronto" onClose={onClose}>
      <p>Envie este link à pessoa convidada. Ele vale por 7 dias, funciona uma única vez e não será mostrado de novo.</p>
      <CopyLink url={inviteUrl(token)} />
    </Dialog>
  )
}

export function Users() {
  const can = useCan()
  const [editing, setEditing] = useState<User | 'new'>()
  const [token, setToken] = useState<string>()
  const structure = useStructure()
  const renew = useSave((id: string) => api<{ token: string }>('POST', `/users/${id}/invitation`), undefined, (r) => setToken(r.token))
  const names = (u: User) => [...u.departmentIds, ...u.unitIds].map((id) => [...(structure.data?.DEPARTMENTS ?? []), ...(structure.data?.UNITS ?? [])].find((i) => i.id === id)?.name).filter(Boolean).join(', ')
  return (
    <>
      <PageHead title="Usuários">{can('USERS_MANAGE') && <Button kind="primary" onClick={() => setEditing('new')}>Convidar usuário</Button>}</PageHead>
      <ErrorNote error={renew.error} />
      <Loaded query={useApi<User[]>('/users')}>
        {(list) => (
          <div className="table-wrap">
            <table>
              <thead><tr><th>Nome</th><th>Perfil</th><th>Alcance</th><th>Situação</th><th><span className="sr">Ações</span></th></tr></thead>
              <tbody>
                {list.map((u) => (
                  <tr key={u.id}>
                    <td><b>{u.name}</b><small>{u.email}</small></td><td>{u.roleName}</td><td>{names(u) || 'Toda a empresa'}</td>
                    <td><Status tone={u.status === 'ACTIVE' ? 'ok' : u.status === 'INVITED' ? 'warn' : 'off'}>{MEMBER_STATUS[u.status]}</Status></td>
                    <td className="row-actions">{u.self ? <span className="muted">Você</span> : can('USERS_MANAGE') && <>
                      {u.status === 'INVITED' && <Button kind="quiet" onClick={() => renew.mutate(u.id)}>Novo link</Button>}
                      <Button kind="quiet" aria-label={`Editar ${u.name}`} onClick={() => setEditing(u)}>Editar</Button></>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Loaded>
      {editing && <UserForm user={editing === 'new' ? undefined : editing} onClose={(t) => { setEditing(undefined); setToken(t) }} />}
      {token && <InviteDialog token={token} onClose={() => setToken(undefined)} />}
    </>
  )
}

function UserForm({ user, onClose }: { user?: User; onClose: (token?: string) => void }) {
  const roles = useApi<Role[]>('/roles')
  const structure = useStructure()
  const defaults = { name: user?.name ?? '', email: user?.email ?? '', roleId: user?.roleId ?? '', enabled: user ? user.status !== 'DISABLED' : true }
  const form = useForm({ defaultValues: defaults })
  const [departmentIds, setDepartments] = useState(user?.departmentIds ?? [])
  const [unitIds, setUnits] = useState(user?.unitIds ?? [])
  type Values = typeof defaults
  const save = useSave(({ email, enabled, ...v }: Values) => user
    ? api<undefined>('PUT', '/users/' + user.id, { ...v, enabled, departmentIds, unitIds })
    : api<{ token: string }>('POST', '/users', { ...v, email, departmentIds, unitIds }), user ? 'Acesso atualizado.' : undefined, (r) => onClose(r?.token))
  const role = roles.data?.find((r) => r.id === form.watch('roleId'))
  const options = (kind: StructureKind, chosen: string[]): [string, string][] => structure.data?.[kind].filter((i) => i.active || chosen.includes(i.id)).map((i) => [i.id, i.name]) ?? []
  return (
    <Dialog title={user ? 'Editar acesso' : 'Convidar usuário'} onClose={() => onClose()}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Input label="Nome" required {...form.register('name')} />
        <Input label="E-mail" type="email" required disabled={!!user} {...form.register('email')} />
        <Select label="Perfil" required empty="Escolha…" hint={role?.description} options={roles.data?.map((r) => [r.id, r.name]) ?? []} value={form.watch('roleId')} {...form.register('roleId')} />
        {options('DEPARTMENTS', departmentIds).length > 0 && <CheckList legend="Restringir a departamentos" hint="Sem marcação, vê todos." options={options('DEPARTMENTS', departmentIds)} value={departmentIds} onChange={setDepartments} />}
        {options('UNITS', unitIds).length > 0 && <CheckList legend="Restringir a unidades" hint="Sem marcação, vê todas." options={options('UNITS', unitIds)} value={unitIds} onChange={setUnits} />}
        {user && <label className="toggle"><input type="checkbox" {...form.register('enabled')} />Acesso liberado</label>}
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>{user ? 'Salvar' : 'Gerar convite'}</Button><Button kind="quiet" onClick={() => onClose()}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

export function Roles() {
  const can = useCan()
  const [editing, setEditing] = useState<Role | 'new'>()
  const remove = useSave((id: string) => api('DELETE', '/roles/' + id), 'Perfil excluído.')
  const permissions = useApi<{ code: Permission; group: string; label: string }[]>('/permissions')
  return (
    <>
      <PageHead title="Perfis de acesso" lead="Os perfis padrão são fixos. Para uma combinação diferente, crie um perfil próprio.">
        {can('ROLES_MANAGE') && <Button kind="primary" onClick={() => setEditing('new')}>Criar perfil</Button>}
      </PageHead>
      <ErrorNote error={remove.error} />
      <Loaded query={useApi<Role[]>('/roles')}>
        {(list) => (
          <div className="roles">
            {list.map((r) => (
              <article key={r.id} className="panel">
                <header><h2>{r.name}</h2><span className="muted">{plural(r.users, 'usuário', 'usuários')}</span></header>
                {r.description && <p>{r.description}</p>}
                <details><summary>{plural(r.permissions.length, 'permissão', 'permissões')}</summary>
                  <ul>{permissions.data?.filter((p) => r.permissions.includes(p.code)).map((p) => <li key={p.code}>{p.label}</li>)}</ul></details>
                {!r.system && can('ROLES_MANAGE') && <div className="actions"><Button onClick={() => setEditing(r)}>Editar</Button>
                  <Button kind="danger" onClick={() => confirm(`Excluir o perfil ${r.name}?`) && remove.mutate(r.id)}>Excluir</Button></div>}
              </article>
            ))}
          </div>
        )}
      </Loaded>
      {editing && permissions.data && <RoleForm role={editing === 'new' ? undefined : editing} permissions={permissions.data} onClose={() => setEditing(undefined)} />}
    </>
  )
}

function RoleForm({ role, permissions, onClose }: { role?: Role; permissions: { code: Permission; group: string; label: string }[]; onClose: () => void }) {
  const can = useCan()
  const form = useForm({ defaultValues: { name: role?.name ?? '', description: role?.description ?? '' } })
  const [chosen, setChosen] = useState<string[]>(role?.permissions ?? [])
  const save = useSave((v: { name: string; description: string }) => api(role ? 'PUT' : 'POST', '/roles' + (role ? '/' + role.id : ''), { ...v, permissions: chosen }), 'Perfil salvo.', onClose)
  const available = permissions.filter((p) => can(p.code))
  return (
    <Dialog title={role ? 'Editar perfil' : 'Criar perfil'} onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Input label="Nome" required maxLength={80} {...form.register('name')} />
        <Input label="Descrição" maxLength={300} {...form.register('description')} />
        {[...new Set(available.map((p) => p.group))].map((g) => <CheckList key={g} legend={g} options={available.filter((p) => p.group === g).map((p) => [p.code, p.label])} value={chosen} onChange={setChosen} />)}
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending} disabled={chosen.length === 0}>Salvar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

export function Structure() {
  return (
    <>
      <PageHead title="Estrutura" lead="Itens desativados deixam de aparecer em novos cadastros, mas continuam no histórico." />
      <Loaded query={useStructure()}>
        {(all) => <div className="structure">{(Object.keys(STRUCTURE) as StructureKind[]).map((k) => <StructureList key={k} kind={k} items={all[k]} />)}</div>}
      </Loaded>
    </>
  )
}

function StructureList({ kind, items }: { kind: StructureKind; items: StructureItem[] }) {
  const form = useForm({ defaultValues: { name: '', code: '' } })
  const [editing, setEditing] = useState<StructureItem>()
  const add = useSave((v: { name: string; code: string }) => api('POST', '/structure/' + kind, v), undefined, () => { form.reset(); form.setFocus('name') })
  return (
    <section className="panel">
      <h2>{STRUCTURE[kind]}</h2>
      <ul>
        {items.map((i) => <li key={i.id} className={i.active ? '' : 'inactive'}><span>{i.name}{i.code && <small>{i.code}</small>}{!i.active && <small>Desativado</small>}</span><Button kind="quiet" aria-label={`Editar ${i.name}`} onClick={() => setEditing(i)}>Editar</Button></li>)}
      </ul>
      <form className="inline" onSubmit={form.handleSubmit((v) => add.mutate(v))}>
        <Input label="Nome" required {...form.register('name')} /><Input label="Código" {...form.register('code')} />
        <Button type="submit" busy={add.isPending}>Adicionar</Button>
      </form>
      <ErrorNote error={add.error} />
      {editing && <StructureForm kind={kind} item={editing} onClose={() => setEditing(undefined)} />}
    </section>
  )
}

function StructureForm({ kind, item, onClose }: { kind: StructureKind; item: StructureItem; onClose: () => void }) {
  const form = useForm({ defaultValues: { name: item.name, code: item.code ?? '', active: item.active } })
  const save = useSave((v: { name: string; code: string; active: boolean }) => api('PUT', `/structure/${kind}/${item.id}`, v), 'Alteração salva.', onClose)
  return (
    <Dialog title={item.name} onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Input label="Nome" required {...form.register('name')} /><Input label="Código" {...form.register('code')} />
        <label className="toggle"><input type="checkbox" {...form.register('active')} />Em uso</label>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

export function Company() {
  return <><PageHead title="Empresa" /><Loaded query={useApi<{ id: string; name: string; taxId: string | null }>('/company')}>{(c) => <><CompanyForm key={c.id} company={c} /><AssistantSetting /></>}</Loaded></>
}

function AssistantSetting() {
  const query = useAssistant()
  const save = useSave((enabled: boolean) => api('PUT', '/assistant', { enabled }), 'Preferência salva.')
  if (!query.data?.available) return null
  return (
    <section className="panel narrow setting">
      <h2>Assistente</h2>
      <p>Responde perguntas sobre os números da empresa, sempre dentro do que cada pessoa já pode ver.</p>
      <p>Para responder, a plataforma envia à Anthropic, empresa dos Estados Unidos, o texto das perguntas, totais, nomes de departamentos, unidades, cargos e fontes, títulos de tarefas e processos e o nome de quem cuida de cada tarefa. A Anthropic guarda esse conteúdo por 30 dias, conforme os termos dela. Nomes, CPF e salários de colaboradores não são enviados, a menos que alguém os escreva em uma pergunta, tarefa ou processo.</p>
      <label className="toggle"><input type="checkbox" checked={query.data.enabled} disabled={save.isPending} onChange={(e) => save.mutate(e.target.checked)} />Assistente ligado nesta empresa</label>
      <ErrorNote error={save.error} />
    </section>
  )
}

function CompanyForm({ company }: { company: { name: string; taxId: string | null } }) {
  const form = useForm({ defaultValues: { name: company.name, taxId: company.taxId ? formatTaxId(company.taxId) : '' } })
  const save = useSave((v: { name: string; taxId: string }) => api('PUT', '/company', v), 'Dados da empresa salvos.')
  return (
    <form className="panel narrow" onSubmit={form.handleSubmit((v) => save.mutate(v))}>
      <Input label="Nome" required {...form.register('name')} /><Input label="CNPJ" {...form.register('taxId')} />
      <ErrorNote error={save.error} />
      <Button type="submit" kind="primary" busy={save.isPending}>Salvar</Button>
    </form>
  )
}

const ACTIONS: Record<string, string> = {
  LOGIN: 'Entrou', LOGIN_FAILED: 'Errou a senha', LOGOUT: 'Saiu', COMPANY_ENTERED: 'Entrou nesta empresa', PASSWORD_CHANGED: 'Alterou a própria senha', PASSWORD_CHANGE_FAILED: 'Errou a senha ao tentar alterá-la', AUDIT_EXPORTED: 'Exportou a auditoria',
  USER_INVITED: 'Convidou usuário', INVITATION_RENEWED: 'Gerou novo link de convite', INVITATION_ACCEPTED: 'Aceitou o convite', USER_ACCESS_CHANGED: 'Alterou acesso de usuário',
  ROLE_CREATED: 'Criou perfil', ROLE_CHANGED: 'Alterou perfil', ROLE_DELETED: 'Excluiu perfil',
  COMPANY_CREATED: 'Criou a empresa', COMPANY_CHANGED: 'Alterou dados da empresa', COMPANY_ACTIVATED: 'Reativou empresa', COMPANY_SUSPENDED: 'Suspendeu empresa',
  STRUCTURE_CREATED: 'Adicionou à estrutura', STRUCTURE_CHANGED: 'Alterou a estrutura',
  SOURCE_CREATED: 'Registrou fonte', SOURCE_CHANGED: 'Alterou fonte', AUTHORITY_CHANGED: 'Definiu fonte oficial',
  ASSISTANT_ENABLED: 'Ligou o assistente', ASSISTANT_DISABLED: 'Desligou o assistente', ASSISTANT_ASKED: 'Perguntou ao assistente',
  AUTOMATION_SAVED: 'Salvou automação', AUTOMATION_DELETED: 'Excluiu automação',
  CONNECTOR_SAVED: 'Salvou conexão por API', CONNECTOR_REMOVED: 'Removeu conexão por API',
  TASK_CREATED: 'Criou tarefa', TASK_UPDATED: 'Alterou tarefa', TASK_STATUS: 'Mudou situação de tarefa', APPROVAL_GRANTED: 'Aprovou', APPROVAL_REJECTED: 'Recusou',
  PROCESS_STARTED: 'Iniciou processo', PROCESS_DONE: 'Processo concluído', PROCESS_CANCELLED: 'Cancelou processo', PROCESS_LINKED: 'Ligou processo a colaborador', PROCESS_TEMPLATE_SAVED: 'Salvou modelo de processo',
  VIEW_SAVED: 'Salvou painel ou relatório', VIEW_DELETED: 'Excluiu painel ou relatório', REPORT_EXPORTED: 'Exportou relatório', REPORT_PRINTED: 'Imprimiu relatório', MONTH_CLOSED: 'Fechou o mês',
  IMPORT_DONE: 'Importou planilha', IMPORT_DISCARDED: 'Descartou importação',
  PERSON_CREATED: 'Cadastrou colaborador', PERSON_CHANGED: 'Atualizou colaborador', PERSON_MERGED: 'Juntou cadastros repetidos', SENSITIVE_VIEWED: 'Consultou dados sensíveis', CONFLICT_RESOLVED: 'Resolveu divergência',
  EXTERNAL_ID_LINKED: 'Vinculou matrícula', EXTERNAL_ID_UNLINKED: 'Desvinculou matrícula',
}
const MEMBER_STATUS = { ACTIVE: 'Ativo', INVITED: 'Convite enviado', DISABLED: 'Desativado' }
const CODES: Record<string, string> = { ...METHOD, ...MEMBER_STATUS, ...Object.fromEntries(FIELDS.map((f) => [f.field, f.label])) }
const DETAILS: Record<string, string> = {
  name: 'nome', email: 'e-mail', role: 'perfil', status: 'situação', previousStatus: 'situação anterior', departments: 'departamentos', units: 'unidades', permissions: 'permissões',
  user: 'usuário', previousRole: 'perfil anterior', reach: 'acesso a', previousReach: 'acesso anterior a', filters: 'filtros', merged: 'cadastro reunido', month: 'mês',
  before: 'antes', after: 'depois', active: 'em uso', method: 'forma', field: 'campo', fields: 'campos', source: 'fonte', externalId: 'matrícula', shared: 'compartilhado', title: 'título', host: 'servidor', schedule: 'agendamento', columns: 'colunas', consulted: 'consultou', rows: 'linhas', format: 'formato', file: 'arquivo', CREATE: 'novos', UPDATE: 'atualizados', UNCHANGED: 'sem mudança', PENDING: 'pendentes', SKIPPED: 'ignorados', FAILED: 'com erro',
}
interface Entry { id: number; at: string; actorName: string | null; action: string; entityType: string | null; entityId: string | null; detail: Record<string, unknown>; ip: string | null }

export function AuditLog({ path }: { path: string }) {
  const [params, setParams] = useSearchParams()
  const [f, setF] = useState({ action: '', from: '', to: '', actor: '' })
  const entity = params.get('entity')
  const change = (part: Partial<typeof f>) => { setF({ ...f, ...part }); setStack([]) }
  const search = new URLSearchParams(Object.entries({ ...f, entity: entity ?? '' }).filter(([, v]) => v)).toString()
  const file = useSave(() => download(`/audit/export?${search}`))
  const [stack, setStack] = useState<number[]>([])
  const before = stack.at(-1)
  const query = useApi<Entry[]>(`${path}?${search}${before ? '&before=' + before : ''}`)
  const can = useCan()
  const permissions = useApi<{ code: string; label: string }[]>('/permissions', can('USERS_VIEW'))
  const text = (v: unknown): string => (Array.isArray(v) ? v.map(text).join(', ') : v === true ? 'sim' : v === false ? 'não'
    : CODES[String(v)] ?? permissions.data?.find((p) => p.code === v)?.label ?? String(v))
  return (
    <>
      <PageHead title="Auditoria" lead="Registro permanente: ninguém pode alterar ou apagar estas linhas pelo sistema.">
        {path === '/audit' && <Button busy={file.isPending} onClick={() => file.mutate(undefined)}>Baixar CSV</Button>}
      </PageHead>
      <div className="filters">
        <Input label="Quem fez" type="search" placeholder="Parte do nome" value={f.actor} onChange={(e) => change({ actor: e.target.value })} />
        <Select label="Evento" empty="Todos" options={Object.entries(ACTIONS).sort((a, b) => a[1].localeCompare(b[1]))} value={f.action} onChange={(e) => change({ action: e.target.value })} />
        <Input label="De" type="date" value={f.from} max={f.to || undefined} onChange={(e) => change({ from: e.target.value })} />
        <Input label="Até" type="date" value={f.to} min={f.from || undefined} onChange={(e) => change({ to: e.target.value })} />
        {entity && <Button onClick={() => { setParams({}); setStack([]) }}>Só deste registro ×</Button>}
      </div>
      <ErrorNote error={file.error} />
      <Loaded query={query}>
        {(list) => list.length === 0 ? <Empty title="Nenhum registro" /> : (
          <div className="table-wrap">
            <table>
              <thead><tr><th>Quando</th><th>Quem</th><th>O quê</th><th>Detalhes</th><th>IP</th></tr></thead>
              <tbody>
                {list.map((e) => (
                  <tr key={e.id}><td className="nowrap">{formatDateTime(e.at)}</td><td>{e.actorName ?? 'Não identificado'}</td><td>{ACTIONS[e.action] ?? e.action}</td>
                    <td className="detail">{Object.entries(e.detail).map(([k, v]) => `${DETAILS[k] ?? k}: ${text(v)}`).join(' · ') || (e.entityType === 'PERSON' ? '' : '—')}
                      {e.entityType === 'PERSON' && can('PEOPLE_VIEW') && <> <Link to={'/pessoas/' + e.entityId}>Abrir colaborador</Link></>}</td><td className="nowrap">{e.ip ?? '—'}</td></tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Loaded>
      {(stack.length > 0 || query.data?.length === 50) && (
        <nav className="pager" aria-label="Páginas">
          <Button disabled={stack.length === 0} onClick={() => setStack(stack.slice(0, -1))}>Mais recentes</Button>
          <Button disabled={query.data?.length !== 50} onClick={() => setStack([...stack, query.data!.at(-1)!.id])}>Mais antigos</Button>
        </nav>
      )}
    </>
  )
}
