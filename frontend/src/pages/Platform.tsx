import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { api, useApi, useSave } from '../api'
import { formatDateTime, formatTaxId } from '../format'
import { Button, Dialog, Empty, ErrorNote, Input, Loaded, PageHead, Status } from '../ui'
import { InviteDialog } from './Admin'

interface CompanyRow { id: string; name: string; taxId: string | null; active: boolean; createdAt: string }

export function Platform() {
  const [creating, setCreating] = useState(false)
  const [token, setToken] = useState<string>()
  const toggle = useSave((c: CompanyRow) => api('PUT', '/platform/companies/' + c.id, { active: !c.active }), 'Situação da empresa alterada.')
  return (
    <>
      <PageHead title="Empresas" lead="Você administra as empresas, mas não vê os dados delas, a menos que receba um convite.">
        <Button kind="primary" onClick={() => setCreating(true)}>Criar empresa</Button>
      </PageHead>
      <ErrorNote error={toggle.error} />
      <Loaded query={useApi<CompanyRow[]>('/platform/companies')}>
        {(list) => list.length === 0 ? <Empty title="Nenhuma empresa ainda"><p>Crie a primeira para convidar quem vai administrá-la.</p></Empty> : (
          <div className="table-wrap">
            <table>
              <thead><tr><th>Empresa</th><th>CNPJ</th><th>Criada em</th><th>Situação</th><th><span className="sr">Ações</span></th></tr></thead>
              <tbody>
                {list.map((c) => (
                  <tr key={c.id}><td><b>{c.name}</b></td><td>{formatTaxId(c.taxId)}</td><td>{formatDateTime(c.createdAt)}</td>
                    <td><Status tone={c.active ? 'ok' : 'off'}>{c.active ? 'Ativa' : 'Suspensa'}</Status></td>
                    <td className="row-actions"><Button kind="quiet" onClick={() => (!c.active || confirm(`Suspender ${c.name}? Todos os usuários dela perdem o acesso imediatamente.`)) && toggle.mutate(c)}>{c.active ? 'Suspender' : 'Reativar'}</Button></td></tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </Loaded>
      {creating && <CreateCompany onClose={(t) => { setCreating(false); setToken(t) }} />}
      {token && <InviteDialog token={token} onClose={() => setToken(undefined)} />}
    </>
  )
}

function CreateCompany({ onClose }: { onClose: (token?: string) => void }) {
  const form = useForm({ defaultValues: { name: '', taxId: '', adminName: '', adminEmail: '' } })
  const save = useSave((v: Record<string, string>) => api<{ token: string }>('POST', '/platform/companies', v), undefined, (r) => onClose(r.token))
  return (
    <Dialog title="Criar empresa" onClose={() => onClose()}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Input label="Nome da empresa" required {...form.register('name')} />
        <Input label="CNPJ" hint="Opcional. Aceita o formato alfanumérico." {...form.register('taxId')} />
        <Input label="Nome de quem vai administrar" required {...form.register('adminName')} />
        <Input label="E-mail de quem vai administrar" type="email" required {...form.register('adminEmail')} />
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Criar e gerar convite</Button><Button kind="quiet" onClick={() => onClose()}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}
