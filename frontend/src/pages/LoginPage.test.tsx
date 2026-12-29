import { render, screen, waitFor } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, describe, expect, it, vi } from 'vitest'
import * as authApi from '../api/auth'
import { AuthProvider } from '../context/AuthContext'
import { resetAuthOptionsCache } from '../lib/authOptions'
import LoginPage from './LoginPage'
import LoginWithCodePage from './LoginWithCodePage'

function renderPage(page: React.ReactElement) {
  return render(
    <MemoryRouter>
      <AuthProvider>{page}</AuthProvider>
    </MemoryRouter>,
  )
}

afterEach(() => {
  resetAuthOptionsCache()
})

describe('sign-in options', () => {
  it('offers only the password form when the deployment has no email and no GitHub sign-in', async () => {
    const options = vi.spyOn(authApi, 'getAuthOptions').mockResolvedValue({
      emailEnabled: false,
      githubEnabled: false,
      emailVerificationRequired: false,
    })

    renderPage(<LoginPage />)
    await waitFor(() => expect(options).toHaveBeenCalled())

    expect(screen.getByRole('button', { name: 'Sign in' })).toBeInTheDocument()
    expect(screen.queryByText('Forgot password?')).not.toBeInTheDocument()
    expect(screen.queryByText(/one-time code/i)).not.toBeInTheDocument()
    expect(screen.queryByText('Continue with GitHub')).not.toBeInTheDocument()
  })

  it('offers codes, password reset and GitHub once the server says they work', async () => {
    vi.spyOn(authApi, 'getAuthOptions').mockResolvedValue({
      emailEnabled: true,
      githubEnabled: true,
      emailVerificationRequired: true,
    })

    renderPage(<LoginPage />)

    expect(await screen.findByText('Forgot password?')).toBeInTheDocument()
    expect(screen.getByText(/one-time code/i)).toBeInTheDocument()
    expect(screen.getByText('Continue with GitHub')).toBeInTheDocument()
  })

  it('explains instead of sending a code that can never arrive', async () => {
    vi.spyOn(authApi, 'getAuthOptions').mockResolvedValue({
      emailEnabled: false,
      githubEnabled: false,
      emailVerificationRequired: false,
    })
    const requestCode = vi.spyOn(authApi, 'requestLoginCode')

    renderPage(<LoginWithCodePage />)

    expect(await screen.findByText(/doesn.t send email/i)).toBeInTheDocument()
    expect(screen.getByText('Back to sign in')).toBeInTheDocument()
    expect(requestCode).not.toHaveBeenCalled()
  })
})
