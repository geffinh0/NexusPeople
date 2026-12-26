import '@fontsource-variable/hanken-grotesk'
import './styles.css'
import { MutationCache, QueryCache, QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import { ApiError } from './api'
import { App } from './App'
import { Toaster } from './ui'

// Sessão encerrada no servidor: reconsulta a sessão, o que leva à tela de entrada.
const onError = (error: unknown) => { if (error instanceof ApiError && error.status === 401) client.invalidateQueries({ queryKey: ['/session'] }) }
const client: QueryClient = new QueryClient({
  queryCache: new QueryCache({ onError }),
  mutationCache: new MutationCache({ onError }),
  // Sem rede, falha e avisa, em vez de esperar em silêncio.
  defaultOptions: { mutations: { networkMode: 'always' }, queries: { networkMode: 'always', staleTime: 15_000, retry: (count, e) => !(e instanceof ApiError && e.status >= 400 && e.status < 500) && count < 2 } },
})

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={client}>
      <BrowserRouter><App /></BrowserRouter>
      <Toaster />
    </QueryClientProvider>
  </StrictMode>,
)
