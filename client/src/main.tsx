import '@fontsource-variable/inter';
import '@fontsource-variable/jetbrains-mono';
import React from 'react'
import ReactDOM from 'react-dom/client'
import { BrowserRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { Toaster } from 'sonner'
import { AuthProvider } from './contexts/AuthContext'
import App from './App'
import './index.css'
import { registerServiceWorker } from './sw-register'

registerServiceWorker()

const queryClient = new QueryClient({
  defaultOptions: {
    queries: { retry: 1, staleTime: 30_000 },
  },
})

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <BrowserRouter>
      <QueryClientProvider client={queryClient}>
        <AuthProvider>
          <App />
        </AuthProvider>
        <Toaster position="bottom-right" theme="system" visibleToasts={3} duration={5000} />
      </QueryClientProvider>
    </BrowserRouter>
  </React.StrictMode>,
)
