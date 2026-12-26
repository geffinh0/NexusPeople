import { useLocation } from 'react-router'
import { Engraving, plantOf } from './botany'
import { useEffect, useId, useLayoutEffect, useRef, useState, type ButtonHTMLAttributes, type InputHTMLAttributes, type ReactNode, type SelectHTMLAttributes } from 'react'

export function Button({ kind = 'plain', busy, children, ...rest }: ButtonHTMLAttributes<HTMLButtonElement> & { kind?: 'primary' | 'plain' | 'quiet' | 'danger'; busy?: boolean }) {
  // Enquanto grava, o botão continua recebendo o foco: desabilitá-lo jogaria quem usa o teclado para o começo da página.
  return (
    <button type="button" {...rest} className={`btn btn-${kind} ${rest.className ?? ''}`} aria-disabled={busy || undefined} aria-busy={busy} onClick={busy ? (e) => e.preventDefault() : rest.onClick}>
      {children}
    </button>
  )
}

interface FieldProps { label: string; hint?: ReactNode; error?: string }

export function Field({ label, hint, error, children }: FieldProps & { children: (ids: { id: string; 'aria-describedby'?: string; 'aria-invalid'?: boolean }) => ReactNode }) {
  const id = useId()
  const note = error ?? hint
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      {children({ id, 'aria-describedby': note ? id + 'n' : undefined, 'aria-invalid': error ? true : undefined })}
      {note && <p id={id + 'n'} className={error ? 'field-error' : 'field-hint'}>{note}</p>}
    </div>
  )
}

export function Input({ label, hint, error, ...rest }: FieldProps & InputHTMLAttributes<HTMLInputElement>) {
  return <Field {...{ label, hint, error }}>{(ids) => <input {...(rest.type === 'date' ? { max: '2200-12-31' } : {})} {...rest} {...ids} />}</Field>
}

export function Select({ label, hint, error, options, empty, ...rest }: FieldProps & SelectHTMLAttributes<HTMLSelectElement> & { options: [string, string][]; empty?: string }) {
  return (
    <Field {...{ label, hint, error }}>
      {(ids) => (
        <select {...rest} {...ids}>
          {empty !== undefined && <option value="">{empty}</option>}
          {options.map(([value, text]) => <option key={value} value={value}>{text}</option>)}
        </select>
      )}
    </Field>
  )
}

export function CheckList({ legend, hint, options, value, onChange }: { legend: string; hint?: string; options: [string, string][]; value: string[]; onChange: (v: string[]) => void }) {
  return (
    <fieldset className="checklist">
      <legend>{legend}</legend>
      {hint && <p className="field-hint">{hint}</p>}
      {options.map(([id, text]) => (
        <label key={id}>
          <input type="checkbox" checked={value.includes(id)} onChange={(e) => onChange(e.target.checked ? [...value, id] : value.filter((v) => v !== id))} />
          {text}
        </label>
      ))}
    </fieldset>
  )
}

export function Dialog({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null)
  const typed = useRef(false)
  const id = useId()
  const leave = () => {
    if (ref.current!.querySelector('[aria-busy=true]')) return // ainda gravando
    if (!typed.current || confirm('Descartar o que foi digitado?')) onClose()
  }
  // Antes da pintura na entrada e antes de sair da página no fim: assim o foco volta a quem abriu.
  useLayoutEffect(() => {
    const dialog = ref.current!, opener = document.activeElement
    dialog.showModal()
    dialog.querySelector<HTMLElement>('form input, form select, form textarea')?.focus()
    return () => { dialog.close(); if (opener instanceof HTMLElement) opener.focus() }
  }, [])
  return (
    <dialog ref={ref} aria-labelledby={id} onInput={() => { typed.current = true }} onCancel={(e) => { if (e.target !== e.currentTarget) return; e.preventDefault(); leave() }}>
      <header>
        <h2 id={id}>{title}</h2>
        <button type="button" className="close" aria-label="Fechar" onClick={leave}>×</button>
      </header>
      {children}
    </dialog>
  )
}

export const ErrorNote = ({ error }: { error: unknown }) =>
  error ? <p role="alert" className="note note-error">{error instanceof Error ? error.message : String(error)}</p> : null

export function Loaded<T>({ query, children }: { query: { data?: T; error: unknown; refetch: () => void }; children: (data: T) => ReactNode }) {
  if (query.data !== undefined) return <>{children(query.data)}</>
  if (query.error) return <div className="empty"><ErrorNote error={query.error} /><Button onClick={() => query.refetch()}>Tentar de novo</Button></div>
  return <p className="loading" role="status">Carregando…</p>
}

export function Empty({ title, children }: { title: string; children?: ReactNode }) {
  return <div className="empty"><Engraving plant="broto" /><h3>{title}</h3>{children}</div>
}

export const Status = ({ tone, children }: { tone: 'ok' | 'warn' | 'off'; children: ReactNode }) => <span className={`status status-${tone}`}>{children}</span>

/** Marca de origem: cada fonte tem sempre a mesma cor em todo o produto. */
const slot = (id: string) => { let hash = 0; for (const c of id) hash = (hash * 31 + c.charCodeAt(0)) >>> 0; return `--source-${hash % 6}` }
export const sourceColour = (id: string) => getComputedStyle(document.documentElement).getPropertyValue(slot(id)).trim()
export function SourceTag({ id, name }: { id: string; name: string }) {
  return <span className="source-tag"><i style={{ background: `var(${slot(id)})` }} />{name}</span>
}

export function PageHead({ title, lead, mark, children }: { title: string; lead?: ReactNode; mark?: ReactNode; children?: ReactNode }) {
  const { pathname } = useLocation()
  useEffect(() => { document.title = `${title} · NEXUS PEOPLE` }, [title])
  return (
    <div className="page-head">
      {pathname !== '/' && <Engraving plant={plantOf(pathname)} />}
      <div className={mark ? 'portrait' : undefined}>{mark}<div><h1>{title}</h1>{lead && <p>{lead}</p>}</div></div>
      {children && <div className="actions">{children}</div>}
    </div>
  )
}

export function CopyLink({ url }: { url: string }) {
  const [copied, setCopied] = useState(false)
  return (
    <div className="copy">
      <input readOnly value={url} aria-label="Link do convite" onFocus={(e) => e.target.select()} />
      <Button kind="primary" onClick={() => navigator.clipboard.writeText(url).then(() => setCopied(true))}>{copied ? 'Copiado' : 'Copiar link'}</Button>
    </div>
  )
}

let show: (message: string) => void = () => {}
export const toast = (message: string) => show(message)
export function Toaster() {
  const [message, setMessage] = useState('')
  useEffect(() => { show = setMessage }, [])
  useEffect(() => {
    if (!message) return
    const timer = setTimeout(() => setMessage(''), 3500)
    return () => clearTimeout(timer)
  }, [message])
  return <div className="toast" role="status">{message && <span>{message}</span>}</div>
}

export const Logo = () => (
  <span className="logo">
    <svg viewBox="0 0 32 32" width="30" height="30" aria-hidden="true" fill="none" stroke="currentColor" strokeWidth="1.5" strokeLinecap="round" strokeLinejoin="round">
      <path d="M16 29V9M16 20C9 20 5 15.500 4.500 9 11 9.500 15.500 13 16 20M16 20c7 0 11-4.500 11.500-11C21 9.500 16.500 13 16 20M16 12c-3-2.500-3-6.500 0-9.500 3 3 3 7 0 9.500" />
      <circle cx="16" cy="29" r="1.700" fill="var(--gold)" stroke="none" />
    </svg>
    <span>Nexus People</span>
  </span>
)
