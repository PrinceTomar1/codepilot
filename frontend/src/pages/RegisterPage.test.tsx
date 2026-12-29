import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { describe, expect, it, vi } from 'vitest'
import * as authApi from '../api/auth'
import { AuthProvider } from '../context/AuthContext'
import { resetAuthOptionsCache } from '../lib/authOptions'
import RegisterPage from './RegisterPage'

const user = { id: 'u1', email: 'dev@example.com', name: 'Dev' }

async function signUp() {
  vi.spyOn(authApi, 'getAuthOptions').mockResolvedValue({
    emailEnabled: true,
    githubEnabled: false,
    emailVerificationRequired: true,
  })
  resetAuthOptionsCache()
  const ui = userEvent.setup()
  render(
    <MemoryRouter>
      <AuthProvider>
        <RegisterPage />
      </AuthProvider>
    </MemoryRouter>,
  )
  await ui.type(screen.getByLabelText(/name/i), 'Dev')
  await ui.type(screen.getByLabelText(/email/i), 'dev@example.com')
  const passwords = screen.getAllByLabelText(/password/i)
  await ui.type(passwords[0], 'password123')
  await ui.type(passwords[1], 'password123')
  await ui.click(screen.getByRole('button', { name: /create account/i }))
}

describe('RegisterPage', () => {
  it('asks for the emailed code when the server requires verification', async () => {
    vi.spyOn(authApi, 'register').mockResolvedValue({
      user,
      message: 'Account created. Check your email to verify your address before signing in.',
      verificationRequired: true,
    })

    await signUp()

    expect(await screen.findByText('Check your email')).toBeInTheDocument()
    expect(screen.getByPlaceholderText('123456')).toBeInTheDocument()
  })

  it('goes straight to "sign in" when the server has verification switched off', async () => {
    vi.spyOn(authApi, 'register').mockResolvedValue({
      user,
      message: 'Account created. You can sign in now.',
      verificationRequired: false,
    })

    await signUp()

    expect(await screen.findByText('Account created')).toBeInTheDocument()
    expect(screen.getByText('You can sign in now.')).toBeInTheDocument()
    expect(screen.queryByPlaceholderText('123456')).not.toBeInTheDocument()
  })
})
