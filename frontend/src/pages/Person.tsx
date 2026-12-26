import { useState } from 'react'
import { useForm } from 'react-hook-form'
import { Link, useParams } from 'react-router'
import { api, useApi, useCan, useSave, type Person, type PersonField, type Source } from '../api'
import { ago, formatDateTime, formatValue, METHOD, STATUS } from '../format'
import { Button, Dialog, ErrorNote, Input, Loaded, PageHead, Select, SourceTag, Status } from '../ui'
import { PersonWork } from './Tasks'
import { SourceSelect, toApi, ValueInput } from './People'

type Revealed = Record<string, Record<string, string>>

export function PersonPage() {
  const { id } = useParams()
  return <Loaded query={useApi<Person>('/people/' + id)}>{(p) => <Detail key={p.id} person={p} />}</Loaded>
}

function Detail({ person }: { person: Person }) {
  const can = useCan()
  const [editing, setEditing] = useState<PersonField>()
  const [linking, setLinking] = useState(false)
  const [revealed, setRevealed] = useState<Revealed>()
  const reveal = useSave(() => api<Revealed>('POST', `/people/${person.id}/sensitive`), undefined, setRevealed)
  const resolve = useSave((v: { field: string; sourceId: string }) => api('POST', `/people/${person.id}/fields/${v.field}/resolve`, { sourceId: v.sourceId }), 'Divergência resolvida.')
  const unlink = useSave((v: { sourceId: string; externalId: string }) => api('POST', `/people/${person.id}/external-ids/remove`, v), 'Matrícula desvinculada.')
  const sources = useApi<Source[]>('/sources', can('PEOPLE_EDIT'))
  const hasSensitive = person.fields.some((f) => f.sensitive && f.claims.length > 0)
  const conflicts = person.fields.filter((f) => f.conflict).length
  const show = (f: PersonField, c: PersonField['claims'][number]) => formatValue(f.type, revealed?.[f.field]?.[c.sourceId] ?? c.display)

  return (
    <>
      <Link className="back" to="/pessoas">← Pessoas</Link>
      <PageHead title={person.fullName} lead={<><Status tone={person.status === 'ACTIVE' ? 'ok' : person.status === 'ON_LEAVE' ? 'warn' : 'off'}>{STATUS[person.status]}</Status> Atualizado {ago(person.updatedAt)}</>}>
        {can('PEOPLE_SENSITIVE') && hasSensitive && (revealed
          ? <Button onClick={() => setRevealed(undefined)}>Ocultar dados sensíveis</Button>
          : <Button busy={reveal.isPending} onClick={() => reveal.mutate(undefined)} title="A consulta fica registrada na auditoria">Mostrar dados sensíveis</Button>)}
      </PageHead>
      <ErrorNote error={reveal.error ?? resolve.error ?? unlink.error} />
      {conflicts > 0 && <p className="note note-warn">{conflicts === 1 ? 'Há um campo em que as fontes discordam.' : `Há ${conflicts} campos em que as fontes discordam.`} {can('PEOPLE_RESOLVE') ? 'Escolha abaixo o valor que vale.' : ''}</p>}
      <div className="split">
        <section aria-label="Dados" className="panel facts">
          {person.fields.map((f) => {
            const current = f.claims.find((c) => c.selected)
            const others = f.claims.filter((c) => !c.selected)
            return (
              <div key={f.field} className={f.conflict ? 'fact conflict' : 'fact'}>
                <h3>{f.label}</h3>
                <div>
                  {current ? <p className="value">{show(f, current)}</p> : <p className="value missing">Não informado</p>}
                  {current && <Origin claim={current} official={f.officialSourceId === current.sourceId} />}
                  {others.length > 0 && (
                    <ul className="claims">
                      {others.map((c) => (
                        <li key={c.sourceId}>
                          <span className="other">{show(f, c)}</span>
                          <Origin claim={c} official={false} />
                          {f.conflict && can('PEOPLE_RESOLVE') && (!f.sensitive || can('PEOPLE_SENSITIVE')) && <Button onClick={() => resolve.mutate({ field: f.field, sourceId: c.sourceId })} busy={resolve.isPending}>Usar este</Button>}
                        </li>
                      ))}
                      {f.conflict && current && can('PEOPLE_RESOLVE') && (!f.sensitive || can('PEOPLE_SENSITIVE')) && <li><Button onClick={() => resolve.mutate({ field: f.field, sourceId: current.sourceId })} busy={resolve.isPending}>Manter o valor atual</Button></li>}
                    </ul>
                  )}
                </div>
                {can('PEOPLE_EDIT') && (!f.sensitive || can('PEOPLE_SENSITIVE')) && <Button kind="quiet" aria-label={`Informar ${f.label}`} onClick={() => setEditing(f)}>Informar</Button>}
              </div>
            )
          })}
        </section>
        <div>
          {can('TASKS_USE') && <PersonWork person={{ id: person.id, name: person.fullName }} />}
          <section className="panel">
            <h2>Matrículas nos sistemas</h2>
            {person.externalIds.length === 0 && <p className="muted">Nenhum sistema ligado a este cadastro.</p>}
            <ul className="links">
              {person.externalIds.map((x) => (
                <li key={x.sourceId + x.externalId}><SourceTag id={x.sourceId} name={x.sourceName} /><b>{x.externalId}</b>
                  {can('PEOPLE_EDIT') && <Button kind="quiet" aria-label={`Desvincular ${x.externalId}`} onClick={() => confirm(`Desvincular a matrícula ${x.externalId} de ${x.sourceName}?`) && unlink.mutate({ sourceId: x.sourceId, externalId: x.externalId })}>Desvincular</Button>}</li>
              ))}
            </ul>
            {can('PEOPLE_EDIT') && <Button onClick={() => setLinking(true)}>Vincular matrícula</Button>}
          </section>
          <History id={person.id} />
        </div>
      </div>
      {editing && sources.data && <EditField person={person} field={editing} sources={sources.data} revealed={revealed} onClose={() => setEditing(undefined)} onSaved={() => setRevealed(undefined)} />}
      {linking && sources.data && <LinkDialog person={person} sources={sources.data} onClose={() => setLinking(false)} />}
    </>
  )
}

function Origin({ claim, official }: { claim: PersonField['claims'][number]; official: boolean }) {
  return (
    <p className="origin">
      <SourceTag id={claim.sourceId} name={claim.sourceName} />
      <span title={formatDateTime(claim.receivedAt)}>{METHOD[claim.method]} {ago(claim.receivedAt)}</span>
      {official && <span>Fonte oficial</span>}
      {claim.decided && <span>Escolhido por uma pessoa</span>}
      {claim.transformation && <span>{claim.transformation}</span>}
      {claim.stale && <span className="late">Desatualizado</span>}
    </p>
  )
}

function EditField({ person, field, sources, revealed, onClose, onSaved }: { person: Person; field: PersonField; sources: Source[]; revealed?: Revealed; onClose: () => void; onSaved: () => void }) {
  const manual = sources.find((s) => s.builtin)!.id
  const valueOf = (source: string) => {
    const raw = revealed?.[field.field]?.[source] ?? field.claims.find((c) => c.sourceId === source)?.value ?? ''
    return field.type === 'MONEY' ? raw.replace('.', ',') : raw
  }
  const initial = (field.claims.find((c) => c.selected && sources.some((s) => s.id === c.sourceId && s.active))?.sourceId) ?? manual
  const form = useForm({ defaultValues: { sourceId: initial, value: valueOf(initial) } })
  const source = form.watch('sourceId')
  const hidden = field.sensitive && !revealed && field.claims.some((c) => c.sourceId === source)
  const save = useSave((v: { sourceId: string; value: string }) => api('PUT', `/people/${person.id}/values`, { sourceId: v.sourceId, values: { [field.field]: toApi(field.field, v.value) } }), 'Informação registrada.', () => { onSaved(); onClose() })
  const official = field.officialSourceId && field.officialSourceId !== source && sources.find((s) => s.id === field.officialSourceId)
  return (
    <Dialog title={field.label} onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <SourceSelect sources={sources} {...form.register('sourceId', { onChange: (e) => form.setValue('value', valueOf(e.target.value)) })} />
        <ValueInput field={field.field} value={form.watch('value')} {...form.register('value')} required={hidden} />
        {hidden ? <p className="field-hint">O valor atual está oculto. O que você digitar vai substituí-lo nesta fonte.</p> : <p className="field-hint">Deixe em branco para retirar o que esta fonte informou.</p>}
        {official && <p className="note">A fonte oficial deste campo é {official.name}. Se ela já informou um valor, ele continua valendo.</p>}
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Registrar</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

function LinkDialog({ person, sources, onClose }: { person: Person; sources: Source[]; onClose: () => void }) {
  const form = useForm({ defaultValues: { sourceId: sources.find((s) => !s.builtin && s.active)?.id ?? sources[0]?.id ?? '', externalId: '' } })
  const save = useSave((v: { sourceId: string; externalId: string }) => api('POST', `/people/${person.id}/external-ids`, v), 'Matrícula vinculada.', onClose)
  return (
    <Dialog title="Vincular matrícula" onClose={onClose}>
      <form onSubmit={form.handleSubmit((v) => save.mutate(v))}>
        <Select label="Sistema" options={sources.filter((s) => s.active).map((s) => [s.id, s.name])} {...form.register('sourceId')} />
        <Input label="Matrícula" required autoComplete="off" hint={`Como ${person.fullName} é identificado(a) nesse sistema.`} {...form.register('externalId')} />
        <ErrorNote error={save.error} />
        <div className="form-actions"><Button type="submit" kind="primary" busy={save.isPending}>Vincular</Button><Button kind="quiet" onClick={onClose}>Cancelar</Button></div>
      </form>
    </Dialog>
  )
}

interface Change { id: number; at: string; label: string; source: string; kind: string; display: string | null; applied: boolean; actor: string | null; file: string | null }

function History({ id }: { id: string }) {
  const [pages, setPages] = useState<Change[]>([])
  const query = useApi<Change[]>(`/people/${id}/history`)
  const older = useSave(async (before: number) => setPages([...pages, ...(await api<Change[]>('GET', `/people/${id}/history?before=${before}`))]))
  return (
    <section className="panel">
      <h2>Histórico</h2>
      <Loaded query={query}>
        {(first) => {
          const all = [...first, ...pages.filter((p) => p.id < (first.at(-1)?.id ?? 0))]
          const type = (c: Change) => (/^\d{4}-\d\d-\d\d$/.test(c.display ?? '') ? 'DATE' : c.display && STATUS[c.display] ? 'STATUS' : 'TEXT')
          return (
            <>
              <ol className="history">
                {all.map((c) => (
                  <li key={c.id}>
                    <p><b>{c.label}</b> {c.kind === 'REMOVED' ? <>retirado de {c.source}</> : <>{formatValue(type(c), c.display!)} <span className="muted">{c.kind === 'RESOLVED' ? 'passou a valer, de' : 'informado por'}</span> {c.source}</>}</p>
                    <small><time title={formatDateTime(c.at)}>{ago(c.at)}</time>{c.actor && ` · ${c.actor}`}{c.file && ` · ${c.file}`}{c.kind === 'REPORTED' && !c.applied && ' · não alterou o valor em uso'}</small>
                  </li>
                ))}
              </ol>
              {all.length > 0 && all.length % 50 === 0 && <Button busy={older.isPending} onClick={() => older.mutate(all.at(-1)!.id)}>Ver anteriores</Button>}
            </>
          )
        }}
      </Loaded>
    </section>
  )
}
