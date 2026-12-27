import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import { existsSync, readFileSync } from 'node:fs'

// Ports and the public (ngrok) address come from config/app-urls.env, which backend/start.sh reads too.
const urlsFile = new URL('../config/app-urls.env', import.meta.url)
const urls: Record<string, string> = {}
if (existsSync(urlsFile)) {
  for (const line of readFileSync(urlsFile, 'utf8').split('\n')) {
    const m = /^\s*([A-Z_]+)=\s*(.*?)\s*$/.exec(line)
    if (m) urls[m[1]] = m[2].replace(/^(["'])(.*)\1$/, '$2')
  }
}
const publicHost = urls.PUBLIC_URL ? [new URL(urls.PUBLIC_URL).hostname] : []

export default defineConfig({
  plugins: [react()],
  server: {
    // Allow any ngrok-free.app subdomain so a rotated tunnel URL doesn't need
    // this file edited each time; add the exact host too as a fast path.
    allowedHosts: ['.ngrok-free.app', '.ngrok-free.dev', '.ngrok.app', ...publicHost],
    port: Number(urls.FRONTEND_PORT || 5173),
    proxy: {
      '/api': {
        // Overridable so the UI can be pointed at a second backend (e.g. a scratch database).
        target: process.env.VITE_API_TARGET ?? `http://localhost:${urls.BACKEND_PORT || 8089}`,
        changeOrigin: true,
      },
    },
  },
})
