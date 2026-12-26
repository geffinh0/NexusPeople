import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

export default defineConfig({
  plugins: [react()],
  // Sem arquivos embutidos como data:, que a política de segurança (nginx.conf) bloqueia.
  build: { assetsInlineLimit: 0 },
  server: { proxy: { '/api': process.env.NEXUS_API_URL ?? 'http://localhost:8080' } },
})
