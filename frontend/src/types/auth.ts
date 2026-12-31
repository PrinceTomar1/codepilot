export interface User {
  id: string
  email: string
  /** Can be missing: e.g. an account created via GitHub whose profile has no display name. */
  name: string | null
}

export interface AuthResponse {
  token: string
  user: User
}

export interface LoginRequest {
  email: string
  password: string
}

export interface RegisterRequest {
  email: string
  password: string
  name: string
}

export interface RegisterResponse {
  user: User
  message: string
  /** false when the account is usable immediately (the server has email verification switched off). */
  verificationRequired?: boolean
}

/** Which sign-in methods this deployment supports (GET /api/auth/options). */
export interface AuthOptions {
  emailEnabled: boolean
  githubEnabled: boolean
  emailVerificationRequired: boolean
}

export interface MessageResponse {
  message: string
}
