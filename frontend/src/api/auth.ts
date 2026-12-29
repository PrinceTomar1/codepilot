import { apiClient } from './client'
import type {
  AuthOptions,
  AuthResponse,
  LoginRequest,
  MessageResponse,
  RegisterRequest,
  RegisterResponse,
  User,
} from '../types'

export async function getAuthOptions(): Promise<AuthOptions> {
  const { data } = await apiClient.get<AuthOptions>('/auth/options')
  return data
}

export async function login(payload: LoginRequest): Promise<AuthResponse> {
  const { data } = await apiClient.post<AuthResponse>('/auth/login', payload)
  return data
}

export async function register(
  payload: RegisterRequest,
): Promise<RegisterResponse> {
  const { data } = await apiClient.post<RegisterResponse>(
    '/auth/register',
    payload,
  )
  return data
}

export async function verifyEmail(token: string): Promise<MessageResponse> {
  const { data } = await apiClient.get<MessageResponse>('/auth/verify', {
    params: { token },
  })
  return data
}

export async function resendVerification(
  email: string,
): Promise<MessageResponse> {
  const { data } = await apiClient.post<MessageResponse>(
    '/auth/resend-verification',
    { email },
  )
  return data
}

export async function verifyCode(
  email: string,
  code: string,
): Promise<MessageResponse> {
  const { data } = await apiClient.post<MessageResponse>('/auth/verify-code', {
    email,
    code,
  })
  return data
}

export async function getCurrentUser(): Promise<User> {
  const { data } = await apiClient.get<User>('/auth/me')
  return data
}

export async function requestLoginCode(email: string): Promise<MessageResponse> {
  const { data } = await apiClient.post<MessageResponse>('/auth/login-otp/request', {
    email,
  })
  return data
}

export async function verifyLoginCode(
  email: string,
  code: string,
): Promise<AuthResponse> {
  const { data } = await apiClient.post<AuthResponse>('/auth/login-otp/verify', {
    email,
    code,
  })
  return data
}

// Requesting the code reuses requestLoginCode() above -- reset-by-code shares that exact
// primitive (see the backend's matching comment on resetPasswordWithCode()); only spending the
// code differs.
export async function resetPasswordWithCode(
  email: string,
  code: string,
  newPassword: string,
): Promise<AuthResponse> {
  const { data } = await apiClient.post<AuthResponse>('/auth/reset-password', {
    email,
    code,
    newPassword,
  })
  return data
}
