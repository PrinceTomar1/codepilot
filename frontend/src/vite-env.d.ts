/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_API_BASE_URL: string
  /** Optional: the AI service's public URL, pinged on page load so it wakes up in parallel. */
  readonly VITE_AI_SERVICE_URL?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}
