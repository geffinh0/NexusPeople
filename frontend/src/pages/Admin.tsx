import { useAssistant } from './Assistant'
import { Fragment, useState } from 'react'
import { useForm } from 'react-hook-form'
import { api, download, useApi, useCan, useSave, useStructure, type Permission, type StructureItem, type StructureKind } from '../api'
import { Link } from 'react-router'
import { useAddress } from '../params'
import { ago, formatDate, formatDateTime, formatTaxId, METHOD, plural, STRUCTURE } from '../format'
import { Button, CheckList, CopyLink, Dialog, Empty, ErrorNote, Field, Input, Loaded, PageHead, Select, Status } from '../ui'
import { FIELDS } from './People'

interface User { id: string; email: string; name: string; roleId: string; roleName: string; status: 'INVITED' | 'ACTIVE' | 'DISABLED'; departmentIds: string[]; unitIds: string[]; self: boolean }
interface Role { id: string; name: string; description: string; system: boolean; permissions: Permission[]; users: number }

interface Invite { token: string; emailed: boolean }

export const inviteUrl = (token: string) => `${location.origin}/convite#${token}`

export function InviteDialog({ token, emailed, onClose }: { token: string; emailed?: boolean; onClose: () => void }) {
  return (
    <Dialog title="Convite pronto" onClose={onClose}>
      <p>{emailed ? 'O convite também foi enviado por e-mail. Se não chegar, passe este link à pessoa.' : 'Envie este link à pessoa convidada.'} Ele vale por 7 dias, funciona uma única vez e não será mostrado de novo.</p>
      <CopyLink url={inviteUrl(token)} />
    </Dialog>
  )
}

export function Users() {
  const can = useCan()
  const [editing, setEditing] = useState<User | 'new'>()
  const [invite, setInvite] = useState<Invite>()
  const structure = useStructure()
  const users = useApi<User[]>('/users')
  const renew = useSave((id: string) => api<Invite>('POST', `/users/${id}/invitation`), undefined, setInvite)
  const [link, setLink] = useState<{ token: string | null; name: string }>()
  const password = useSave((u: User) => api<{ token: string | null }>('POST', `/users/${u.id}/password-link`).then((r) => ({ ...r, name: u.name })), undefined, setLink)
  const names = (u: User) => [...u.departmentIds, ...u.unitIds].map((id) => [...(structure.data?.DEPARTMENTS ?? []), ...(structure.data?.UNITS ?? [])].find((i) => i.id === id)?.name).filter(Boolean).join(', ')
  return (
    <>
      <PageHead title="Usuários">{can('USERS_MANAGE') && <Button kind="primary" onClick={() => setEditing('new')}>Convidar usuário</Button>}</PageHead>
      <ErrorNote error={renew.error ?? password.error} />
      {can('USERS_MANAGE') && <AccessRequests onEdit={(id) => setEditing(users.data?.find((u) => u.id === id))} />}
      <Loaded query={users}>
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
                      {u.status === 'ACTIVE' && <Button kind="quiet" aria-label={`Nova senha para ${u.name}`} onClick={() => confirm(`Gerar um link para ${u.name} criar outra senha? A senha atual continua valendo até o link ser usado.`) && password.mutate(u)}>Nova senha</Button>}
                      <Button kind="quiet" aria-label={`Editar ${u.name}`} onClick={() => setEditing(u)}>Editar</Button></>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Loaded>
      {editing && <UserForm user={editing === 'new' ? undefined : editing} onClose={(i) => { setEditing(undefined); setInvite(i) }} />}
      {invite && <InviteDialog {...invite} onClose={() => setInvite(undefined)} />}
      {link && <PasswordLink {...link} onClose={() => setLink(undefined)} />}
    </>
  )
}

/** @param token nulo quando o link foi só por e-mail */
export function PasswordLink({ token, name, onClose }: { token: string | null; name: string; onClose: () => void }) {
  return (
    <Dialog title="Link de nova senha" onClose={onClose}>
      <p>{token ? `Envie este link só para ${name}, por um canal em que você tenha certeza de quem está do outro lado.` : `O link foi para o e-mail de ${name}.`} Ele vale por 24 horas e funciona uma única vez. Ninguém além da pessoa vê a senha.</p>
      {token && <CopyLink url={`${location.origin}/senha#${token}`} />}
    </Dialog>
  )
}

interface AccessRequest { id: string; membershipId: string; name: string; roleName: string; label: string; reason: string; createdAt: string; has: boolean }

function AccessRequests({ onEdit }: { onEdit: (membershipId: string) => void }) {
  const query = useApi<AccessRequest[]>('/access-requests')
  const [refusing, setRefusing] = useState<AccessRequest>()
  const [why, setWhy] = useState('')
  const answer = useSave(({ id, ...body }: { id: string; granted: boolean; answer?: string }) => api('POST', '/access-requests/' + id, body), 'Resposta enviada.', () => { setRefusing(undefined); setWhy('') })
  if (!query.data?.length) return null
  return (
    <section className="panel">
      <h2>Pedidos de acesso</h2>
      <ul className="history">
        {query.data.map((r) => (
          <li key={r.id}>
            <p><b>{r.name}</b> ({r.roleName}) quer: {r.label}</p><p className="prose">{r.reason}</p><small>{ago(r.createdAt)}</small>
            <div className="actions">{r.has ? <Button kind="primary" busy={answer.isPending} onClick={() => answer.mutate({ id: r.id, granted: true })}>Avisar que foi liberado</Button> : <Button onClick={() => onEdit(r.membershipId)}>Ajustar acesso</Button>}
              <Button kind="quiet" onClick={() => setRefusing(r)}>Recusar</Button></div>
          </li>
        ))}
      </ul>
      <ErrorNote error={!refusing && answer.error} />
      {refusing && (
        <Dialog title="Recusar pedido de acesso" onClose={() => setRefusing(undefined)}>
          <form onSubmit={(e) => { e.preventDefault(); answer.mutate({ id: refusing.id, granted: false, answer: why }) }}>
            <Field label={`Motivo, que ${refusing.name} vai ler`}>{(ids) => <textarea rows={3} required maxLength={1000} value={why} onChange={(e) => setWhy(e.target.value)} {...ids} />}</Field>
            <ErrorNote error={answer.error} />
            <div className="form-actions"><Button type="submit" kind="danger" busy={answer.isPending}>Recusar</Button><Button kind="quiet" onClick={() => setRefusing(undefined)}>Cancelar</Button></div>
          </form>
        </Dialog>
      )}
    </section>
  )
}

function UserForm({ user, onClose }: { user?: User; onClose: (invite?: Invite) => void }) {
  const roles = useApi<Role[]>('/roles')
  const structure = useStructure()
  const defaults = { name: user?.name ?? '', email: user?.email ?? '', roleId: user?.roleId ?? '', enabled: user ? user.status !== 'DISABLED' : true }
  const form = useForm({ defaultValues: defaults })
  const [departmentIds, setDepartments] = useState(user?.departmentIds ?? [])
  const [unitIds, setUnits] = useState(user?.unitIds ?? [])
  type Values = typeof defaults
  const save = useSave(({ email, enabled, ...v }: Values) => user
    ? api<undefined>('PUT', '/users/' + user.id, { ...v, enabled, departmentIds, unitIds })
    : api<Invite>('POST', '/users', { ...v, email, departmentIds, unitIds }), user ? 'Acesso atualizado.' : undefined, (r) => onClose(r))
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
        {(all) => <div className="structure">{(Object.keys(STRUCTURE) as StructureKind[]).map((k) => <Fragment key={k}><StructureList kind={k} items={all[k]} />{k === 'DEPARTMENTS' && <Holidays />}</Fragment>)}</div>}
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

interface Settings { calculateDeadlines: boolean; trialFirstDays: number; trialTotalDays: number; blockSelfApproval: boolean; retentionEmployeeYears: number; retentionCandidateMonths: number; confirmErasure: boolean }

function RulesForm({ settings }: { settings: Settings }) {
  const form = useForm({ defaultValues: settings })
  const save = useSave((v: Settings) => api('PUT', '/company/settings', v), 'Regras salvas.')
  const number = { valueAsNumber: true }
  return (
    <form className="panel narrow" onSubmit={form.handleSubmit((v) => save.mutate(v))}>
      <h2>Regras</h2>
      <p className="muted">São pontos de partida. Confirme com o jurídico e com a convenção coletiva.</p>
      <label className="toggle"><input type="checkbox" {...form.register('calculateDeadlines')} />Calcular prazos pela admissão quando nenhuma fonte informar</label>
      <div className="grid"><Input label="1º período de experiência, em dias" type="number" min={0} max={90} required {...form.register('trialFirstDays', number)} />
        <Input label="Experiência total, em dias" type="number" min={0} max={90} required {...form.register('trialTotalDays', number)} /></div>
      <p className="field-hint">O limite para tirar férias é calculado só no primeiro ciclo; os seguintes dependem de quando a pessoa tirou férias.</p>
      <label className="toggle"><input type="checkbox" {...form.register('blockSelfApproval')} />Quem faz um pedido não pode aprová-lo</label>
      <div className="grid"><Input label="Guardar dados de desligados, em anos" type="number" min={1} max={100} required {...form.register('retentionEmployeeYears', number)} />
        <Input label="Guardar dados de candidatos, em meses" type="number" min={1} max={120} required {...form.register('retentionCandidateMonths', number)} /></div>
      <label className="toggle"><input type="checkbox" {...form.register('confirmErasure')} />Eliminar dados só com a confirmação de uma segunda pessoa</label>
      <p className="field-hint">Nada é apagado sozinho: depois do prazo, os nomes aparecem em Privacidade para alguém confirmar.</p>
      <ErrorNote error={save.error} />
      <Button type="submit" kind="primary" busy={save.isPending}>Salvar regras</Button>
    </form>
  )
}

interface Holiday { id: string; day: string; name: string; unitId: string | null; unit: string | null; yearly: boolean }

function Holidays() {
  const units = useStructure().data?.UNITS.filter((u) => u.active) ?? []
  const form = useForm({ defaultValues: { day: '', name: '', unitId: '', yearly: true } })
  const add = useSave((v: { day: string; name: string; unitId: string; yearly: boolean }) => api('POST', '/holidays', { ...v, unitId: v.unitId || null }), 'Feriado adicionado.', () => form.reset())
  const remove = useSave((id: string) => api('DELETE', '/holidays/' + id), 'Feriado removido.')
  return (
    <section className="panel holidays">
      <h2>Feriados locais</h2>
      <p className="muted">Os nacionais já são considerados. Inclua os estaduais, os municipais e as folgas da empresa. Vale para os prazos calculados daqui em diante.</p>
      <Loaded query={useApi<Holiday[]>('/holidays')}>{(list) => <ul>{list.map((h) => <li key={h.id}><span>{h.name}<small>{h.yearly ? `Todo ano, ${formatDate(h.day).slice(0, 5)}` : formatDate(h.day)} · {h.unit ?? 'todas as unidades'}</small></span>
        <Button kind="quiet" aria-label={`Remover ${h.name}`} onClick={() => confirm(`Remover ${h.name}?`) && remove.mutate(h.id)}>Remover</Button></li>)}</ul>}</Loaded>
      <form onSubmit={form.handleSubmit((v) => add.mutate(v))}>
        <div className="grid"><Input label="Dia" type="date" required {...form.register('day')} /><Input label="Nome" required maxLength={100} {...form.register('name')} />
          <Select label="Onde vale" empty="Todas as unidades" options={units.map((u) => [u.id, u.name])} value={form.watch('unitId')} {...form.register('unitId')} /></div>
        <label className="toggle"><input type="checkbox" {...form.register('yearly')} />Repete todo ano no mesmo dia</label>
        <ErrorNote error={add.error ?? remove.error} />
        <div className="form-actions"><Button type="submit" busy={add.isPending}>Adicionar feriado</Button></div>
      </form>
    </section>
  )
}

export function Company() {
  const rules = useApi<Settings>('/company/settings')
  return <><PageHead title="Empresa" /><Loaded query={useApi<{ id: string; name: string; taxId: string | null }>('/company')}>{(c) => <><CompanyForm key={c.id} company={c} /><Loaded query={rules}>{(s) => <RulesForm settings={s} />}</Loaded><AssistantSetting /></>}</Loaded></>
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
  LOGIN: 'Entrou', LOGIN_FAILED: 'Errou a senha', LOGOUT: 'Saiu', COMPANY_ENTERED: 'Entrou nesta empresa', PASSWORD_CHANGED: 'Alterou a própria senha', PASSWORD_CHANGE_FAILED: 'Errou a senha ao tentar alterá-la', PASSWORD_LINK_ISSUED: 'Gerou link de nova senha', PASSWORD_LINK_ASKED: 'Pediu nova senha por e-mail', PASSWORD_LINK_BY_PLATFORM: 'Recebeu link de nova senha da plataforma', PASSWORD_RESET: 'Criou nova senha pelo link', AUDIT_EXPORTED: 'Exportou a auditoria',
  USER_INVITED: 'Convidou usuário', INVITATION_RENEWED: 'Gerou novo link de convite', INVITATION_ACCEPTED: 'Aceitou o convite', USER_ACCESS_CHANGED: 'Alterou acesso de usuário', ACCESS_REQUESTED: 'Pediu acesso', ACCESS_ANSWERED: 'Respondeu a pedido de acesso', SUBSTITUTE_SET: 'Indicou substituto para aprovações', SUBSTITUTE_REMOVED: 'Encerrou substituição',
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
  PERSON_EXPORTED: 'Baixou os dados de uma pessoa', PERSON_ANONYMIZED: 'Anonimizou cadastro', PRIVACY_REQUEST_SAVED: 'Salvou pedido de titular', ERASURE_REQUESTED: 'Pediu eliminação de dados', ERASURE_CONFIRMED: 'Confirmou eliminação de dados', ERASURE_REFUSED: 'Recusou eliminação de dados',
  DOCUMENT_ADDED: 'Anexou documento', DOCUMENT_VERSION_ADDED: 'Enviou nova versão de documento', DOCUMENT_CHANGED: 'Alterou documento', DOCUMENT_DOWNLOADED: 'Baixou documento', DOCUMENT_DELETED: 'Excluiu documento', DOCUMENT_CATEGORY_SAVED: 'Salvou categoria de documento',
  VACANCY_SAVED: 'Salvou vaga', CANDIDATE_ADDED: 'Adicionou candidato', CANDIDATE_CHANGED: 'Alterou candidato', CHANGE_SCHEDULED: 'Marcou mudança para data futura', CHANGE_UNSCHEDULED: 'Retirou mudança marcada', VACATION_ADDED: 'Registrou férias', VACATION_REMOVED: 'Retirou férias', VACATION_PERIOD_CHANGED: 'Ajustou período de férias', LEAVE_ADDED: 'Registrou afastamento', LEAVE_CHANGED: 'Mudou volta prevista', LEAVE_ENDED: 'Registrou volta de afastamento', LEAVE_REMOVED: 'Retirou afastamento', CANDIDATE_MESSAGED: 'Escreveu a candidato', CANDIDATE_TEMPLATE_SAVED: 'Salvou texto para candidatos', CANDIDATE_TEMPLATE_REMOVED: 'Excluiu texto para candidatos', CANDIDATE_HIRED: 'Contratou candidato', CANDIDATE_DELETED: 'Excluiu candidato', HIRE_UNDONE: 'Desfez contratação', CANDIDATE_EXPORTED: 'Baixou os dados de um candidato',
  SETTINGS_CHANGED: 'Alterou regras da empresa', HOLIDAY_ADDED: 'Adicionou feriado', HOLIDAY_REMOVED: 'Removeu feriado', LOGIN_LINKED: 'Ligou conta externa', LOGIN_UNLINKED: 'Desligou conta externa',
  EXTERNAL_ID_LINKED: 'Vinculou matrícula', EXTERNAL_ID_UNLINKED: 'Desvinculou matrícula',
}
const MEMBER_STATUS = { ACTIVE: 'Ativo', INVITED: 'Convite enviado', DISABLED: 'Desativado' }
const CODES: Record<string, string> = { OPEN: 'Em aberto', PAUSED: 'Pausada', FILLED: 'Preenchida', CANCELLED: 'Cancelada', DONE: 'Atendido', REFUSED: 'Negado', MICROSOFT: 'Microsoft 365', ...METHOD, ...MEMBER_STATUS, ...Object.fromEntries(FIELDS.map((f) => [f.field, f.label])) }
const DETAILS: Record<string, string> = {
  category: 'categoria', startsOn: 'início', days: 'dias', number: 'período', settled: 'quitado', retentionYears: 'guarda', version: 'versão', restricted: 'restrita', required: 'obrigatória', vacancy: 'vaga', day: 'dia', calculateDeadlines: 'calcular prazos', trialFirstDays: '1º período de experiência', trialTotalDays: 'experiência total',
  blockSelfApproval: 'impedir aprovação própria', retentionEmployeeYears: 'anos de guarda de desligados', retentionCandidateMonths: 'meses de guarda de candidatos', confirmErasure: 'segunda pessoa na eliminação', count: 'quantidade', insteadOf: 'no lugar de', substitute: 'substituto', granted: 'liberado',
  name: 'nome', email: 'e-mail', role: 'perfil', status: 'situação', previousStatus: 'situação anterior', departments: 'departamentos', units: 'unidades', permissions: 'permissões',
  user: 'usuário', previousRole: 'perfil anterior', reach: 'acesso a', previousReach: 'acesso anterior a', filters: 'filtros', merged: 'cadastro reunido', month: 'mês',
  before: 'antes', after: 'depois', active: 'em uso', method: 'forma', field: 'campo', fields: 'campos', source: 'fonte', externalId: 'matrícula', shared: 'compartilhado', title: 'título', host: 'servidor', schedule: 'agendamento', columns: 'colunas', consulted: 'consultou', rows: 'linhas', format: 'formato', file: 'arquivo', CREATE: 'novos', UPDATE: 'atualizados', UNCHANGED: 'sem mudança', PENDING: 'pendentes', SKIPPED: 'ignorados', FAILED: 'com erro',
}
interface Entry { id: number; at: string; actorName: string | null; action: string; entityType: string | null; entityId: string | null; detail: Record<string, unknown>; ip: string | null }

export function AuditLog({ path }: { path: string }) {
  const [params, setParams] = useAddress()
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
