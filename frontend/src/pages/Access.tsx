import { Pause, Play } from 'lucide-react'
import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useState, type ReactNode } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate } from 'react-router'
import { api, useApi, useSave, useSession, type Permission, type Session } from '../api'
import { Engraving } from '../botany'
import { setPrefs, usePrefs } from '../prefs'
import { ago } from '../format'
import { SubstituteOf } from './Tasks'
import { Button, Dialog, ErrorNote, Field, Input, Loaded, Logo, PageHead, Select, Status, toast } from '../ui'

const Gate = ({ children }: { children: ReactNode }) => {
  const quiet = usePrefs().motion === 'reduzido'
  return (
    <div className="gate">
      <div className="gate-brand" onPointerMove={quiet ? undefined : (e) => {
        const box = e.currentTarget.getBoundingClientRect()
        e.currentTarget.style.setProperty('--x', ((e.clientX - box.left) / box.width - .5).toFixed(3))
        e.currentTarget.style.setProperty('--y', ((e.clientY - box.top) / box.height - .5).toFixed(3))
      }}>
        <div className="house" aria-hidden="true"><img src="/imagens/estufa.webp" alt="" /><img src="/imagens/folhas.webp" alt="" /></div>
        <Logo />
        <p>Folha, ponto, benefícios e planilhas continuam onde estão. Aqui eles crescem juntos.</p>
        <button type="button" className="icon" onClick={() => setPrefs({ motion: quiet ? 'completo' : 'reduzido' })}>{quiet ? <Play size={15} aria-hidden="true" /> : <Pause size={15} aria-hidden="true" />}{quiet ? 'Animar' : 'Parar animações'}</button>
      </div>
      <main><Engraving plant="samambaia" />{children}</main>
    </div>
  )
}

export function Login() {
  const client = useQueryClient()
  const form = useForm({ defaultValues: { email: '', password: '' } })
  const [error, setError] = useState<unknown>()
  const [forgot, setForgot] = useState(false)
  const byEmail = useSession().data?.passwordByEmail
  useEffect(() => { document.title = 'Entrar · NEXUS PEOPLE' }, [])
  if (forgot) return <Forgot byEmail={!!byEmail} email={form.getValues('email')} onClose={() => setForgot(false)} />
  return (
    <Gate>
      <form onSubmit={form.handleSubmit(async (v) => {
        setError(undefined)
        try { await api('POST', '/session', v); await client.resetQueries() } catch (e) { setError(e) }
      })}>
        <h1>Entrar</h1>
        <Input label="E-mail" type="email" autoComplete="username" autoFocus required {...form.register('email')} />
        <Input label="Senha" type="password" autoComplete="current-password" required {...form.register('password')} />
        <ErrorNote error={error} />
        <Button type="submit" kind="primary" busy={form.formState.isSubmitting}>Entrar</Button>
        <Button kind="quiet" onClick={() => setForgot(true)}>Esqueci a senha</Button>
      </form>
    </Gate>
  )
}

function Forgot({ byEmail, email, onClose }: { byEmail: boolean; email: string; onClose: () => void }) {
  const [address, setAddress] = useState(email)
  const [sent, setSent] = useState(false)
  const [error, setError] = useState<unknown>()
  const [busy, setBusy] = useState(false)
  if (!byEmail || sent) return (
    <Gate>
      <h1>{sent ? 'Confira o seu e-mail' : 'Nova senha'}</h1>
      <p role="status">{sent ? <>Se <b>{address}</b> tiver uma conta aqui, um link para criar outra senha chega em alguns minutos. Ele vale por 1 hora.</> : 'Peça a quem administra o sistema na sua empresa um link de nova senha. Ele funciona uma única vez e só você escolhe a senha.'}</p>
      <Button onClick={onClose}>Voltar para a entrada</Button>
    </Gate>
  )
  return (
    <Gate>
      <form onSubmit={async (e) => {
        e.preventDefault()
        setError(undefined)
        setBusy(true)
        try { await api('POST', '/password-resets', { email: address }); setSent(true) } catch (x) { setError(x) } finally { setBusy(false) }
      }}>
        <h1>Nova senha</h1>
        <p>Enviamos um link para o seu e-mail.</p>
        <Input label="E-mail" type="email" autoComplete="username" autoFocus required value={address} onChange={(e) => setAddress(e.target.value)} />
        <ErrorNote error={error} />
        <Button type="submit" kind="primary" busy={busy}>Enviar link</Button>
        <Button kind="quiet" onClick={onClose}>Voltar</Button>
      </form>
    </Gate>
  )
}

export function ResetPassword() {
  const [token] = useState(() => location.hash.slice(1))
  const client = useQueryClient()
  const navigate = useNavigate()
  const [email, setEmail] = useState<string>()
  const [error, setError] = useState<unknown>()
  const form = useForm({ defaultValues: { password: '' } })
  useEffect(() => {
    document.title = 'Nova senha · NEXUS PEOPLE'
    if (!token) return setError(new Error('Este endereço está incompleto. Abra o link inteiro, como você o recebeu.'))
    api('GET', '/session').then(() => api<{ email: string }>('POST', '/password-resets/preview', { token })).then((r) => setEmail(r.email), setError)
  }, [token])
  if (!email) return <Gate><h1>Nova senha</h1>{error ? <><ErrorNote error={error} /><Link to="/">Ir para a entrada</Link></> : <p role="status">Carregando…</p>}</Gate>
  return (
    <Gate>
      <form onSubmit={form.handleSubmit(async ({ password }) => {
        setError(undefined)
        try { await api('POST', '/password-resets/accept', { token, password }); client.clear(); toast('Senha criada. Entre com ela.'); navigate('/', { replace: true }) } catch (e) { setError(e) }
      })}>
        <h1>Nova senha</h1>
        <p>Para a conta <b>{email}</b>. Ao salvar, ela sai de todos os aparelhos em que estiver aberta.</p>
        <input type="hidden" autoComplete="username" value={email} readOnly />
        <Input label="Nova senha" type="password" autoComplete="new-password" autoFocus required minLength={10} hint="Pelo menos 10 caracteres. Três ou quatro palavras juntas funcionam bem." {...form.register('password')} />
        <ErrorNote error={error} />
        <Button type="submit" kind="primary" busy={form.formState.isSubmitting}>Salvar senha</Button>
      </form>
    </Gate>
  )
}

/** A sessão terminou com a página aberta: entra de novo por cima dela, sem perder o que estava sendo preenchido. */
export function SignInAgain({ session }: { session: Session }) {
  const client = useQueryClient()
  const [password, setPassword] = useState('')
  const enter = useSave(async (secret: string) => {
    await api('GET', '/session') // garante o cookie CSRF
    await api('POST', '/session', { email: session.user!.email, password: secret })
    if (session.tenantId && session.companies.length > 1) await api('PUT', '/session/company', { tenantId: session.tenantId })
  }, undefined, () => client.invalidateQueries())
  return (
    <Dialog title="A sua sessão terminou" onClose={() => {}}>
      <form onSubmit={(e) => { e.preventDefault(); enter.mutate(password) }}>
        <p>Entre de novo para continuar de onde parou. O que está na página não se perdeu.</p>
        <Input label="E-mail" type="email" autoComplete="username" readOnly value={session.user!.email} />
        <Input label="Senha" type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} />
        <ErrorNote error={enter.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={enter.isPending}>Continuar</Button><Button kind="quiet" onClick={() => location.assign('/')}>Entrar com outra conta</Button></div>
      </form>
    </Dialog>
  )
}

export function AcceptInvitation() {
  // O token vem no fragmento da URL, que o navegador não envia ao servidor nem a outros sites.
  const [token] = useState(() => location.hash.slice(1))
  const client = useQueryClient()
  const navigate = useNavigate()
  const [invite, setInvite] = useState<{ company: string; email: string; name: string }>()
  const [error, setError] = useState<unknown>()
  const form = useForm({ defaultValues: { password: '' } })
  useEffect(() => {
    document.title = 'Convite · NEXUS PEOPLE'
    if (!token) return setError(new Error('Este endereço está incompleto. Abra o link do convite inteiro, como você o recebeu.'))
    // A consulta da sessão garante o cookie CSRF antes do primeiro envio.
    api('GET', '/session').then(() => api<typeof invite>('POST', '/invitations/preview', { token })).then(setInvite, setError)
  }, [token])
  if (!invite) return <Gate><h1>Convite</h1>{error ? <><ErrorNote error={error} /><Link to="/">Ir para a entrada</Link></> : <p role="status">Carregando…</p>}</Gate>
  return (
    <Gate>
      <form onSubmit={form.handleSubmit(async ({ password }) => {
        setError(undefined)
        try { await api('POST', '/invitations/accept', { token, password }); client.clear(); navigate('/', { replace: true }) } catch (e) { setError(e) }
      })}>
        <h1>Olá, {invite.name}</h1>
        <p>Você foi convidado(a) para acessar <b>{invite.company}</b> com o e-mail {invite.email}.</p>
        <input type="hidden" autoComplete="username" value={invite.email} readOnly />
        <Input label="Senha" type="password" autoComplete="new-password" autoFocus required
          hint="Crie uma senha com pelo menos 10 caracteres. Se você já usa o NEXUS PEOPLE em outra empresa, informe a senha que já tem." {...form.register('password')} />
        <ErrorNote error={error} />
        <Button type="submit" kind="primary" busy={form.formState.isSubmitting}>Aceitar convite</Button>
      </form>
    </Gate>
  )
}

export function Account() {
  const { data } = useSession()
  const form = useForm({ defaultValues: { current: '', next: '' } })
  const save = useSave((v: { current: string; next: string }) => api('PUT', '/session/password', v), 'Senha alterada. As outras sessões foram encerradas.', () => form.reset())
  return (
    <>
      <PageHead title="Minha conta" lead={data?.user?.email} />
      <form className="panel narrow" onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <h2>Alterar senha</h2>
        <Input label="Senha atual" type="password" autoComplete="current-password" required {...form.register('current')} />
        <Input label="Nova senha" type="password" autoComplete="new-password" minLength={10} required hint="Pelo menos 10 caracteres." {...form.register('next')} />
        <ErrorNote error={save.error} />
        <Button type="submit" kind="primary" busy={save.isPending}>Alterar senha</Button>
      </form>
      {data?.tenantId && <EmailNotices />}
      {data?.permissions.includes('APPROVALS_DECIDE') && data.permissions.includes('TASKS_USE') && <section className="panel narrow setting"><h2>Substituto para aprovações</h2><SubstituteOf user={data.user!.id} /></section>}
      {data?.tenantId && <MyAccess role={data.roleName} />}
    </>
  )
}

function EmailNotices() {
  const query = useApi<{ available: boolean; mode: string }>('/notifications/email')
  const save = useSave((mode: string) => api('PUT', '/notifications/email', { mode }), 'Preferência salva.')
  if (!query.data?.available) return null
  return (
    <section className="panel narrow setting">
      <h2>Avisos por e-mail</h2>
      <Select label="Quando enviar" options={[['DAILY', 'Um resumo por dia'], ['NOW', 'A cada aviso'], ['OFF', 'Não enviar']]} value={query.data.mode} disabled={save.isPending} onChange={(e) => save.mutate(e.target.value)}
        hint="Só vai o que você ainda não leu aqui. O e-mail não traz nome de colaborador." />
      <ErrorNote error={save.error} />
    </section>
  )
}

/** O perfil da pessoa, os pedidos que ela fez e o botão para pedir mais. */
function MyAccess({ role }: { role: string | null }) {
  const [asking, setAsking] = useState(false)
  const query = useApi<MyRequests>('/access-requests/mine')
  return (
    <section className="panel narrow setting">
      <h2>Meu acesso</h2>
      {role && <p>O seu perfil é <b>{role}</b>.</p>}
      <Loaded query={query}>
        {({ requests, missing }) => (
          <>
            {requests.length > 0 && <ul className="history">{requests.map((r) => <li key={r.id}><b>{r.label}</b> <Status tone={r.status === 'GRANTED' ? 'ok' : r.status === 'OPEN' ? 'warn' : 'off'}>{REQUEST[r.status]}</Status><small>Pedido {ago(r.createdAt)}{r.answer && `. Resposta: ${r.answer}`}</small></li>)}</ul>}
            {missing.length > 0 && <div className="actions"><Button onClick={() => setAsking(true)}>Pedir acesso</Button></div>}
          </>
        )}
      </Loaded>
      {asking && <AskAccess onClose={() => setAsking(false)} />}
    </section>
  )
}
const REQUEST = { OPEN: 'Aguardando', GRANTED: 'Liberado', REFUSED: 'Recusado' }
interface MyRequests { requests: { id: string; permission: Permission; label: string; status: keyof typeof REQUEST; answer: string; createdAt: string }[]; missing: { code: Permission; group: string; label: string }[] }

/** @param permission o que faltou para abrir a página; sem isso, a pessoa escolhe */
export function AskAccess({ permission, onClose }: { permission?: Permission; onClose: () => void }) {
  const query = useApi<MyRequests>('/access-requests/mine')
  const [chosen, setChosen] = useState<string>(permission ?? '')
  const [reason, setReason] = useState('')
  const save = useSave(() => api('POST', '/access-requests', { permission: chosen, reason }), 'Pedido enviado a quem administra a empresa.', onClose)
  return (
    <Dialog title="Pedir acesso" onClose={onClose}>
      <form onSubmit={(e) => { e.preventDefault(); save.mutate(undefined) }}>
        <Select label="O que você precisa fazer" required empty="Escolha…" options={query.data?.missing.map((m) => [m.code, m.label]) ?? []} value={chosen} onChange={(e) => setChosen(e.target.value)} />
        <Field label="Para que você precisa">{(ids) => <textarea rows={3} required maxLength={1000} value={reason} onChange={(e) => setReason(e.target.value)} {...ids} />}</Field>
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Enviar pedido</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}
