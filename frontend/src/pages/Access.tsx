import { Pause, Play } from 'lucide-react'
import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useState, type ReactNode } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useNavigate } from 'react-router'
import { api, useApi, useSave, useSession, type Session } from '../api'
import { Engraving } from '../botany'
import { setPrefs, usePrefs } from '../prefs'
import { Button, Dialog, ErrorNote, Input, Logo, PageHead, Select } from '../ui'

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
  useEffect(() => { document.title = 'Entrar · NEXUS PEOPLE' }, [])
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
