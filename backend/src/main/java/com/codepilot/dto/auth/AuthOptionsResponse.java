package com.codepilot.dto.auth;

/**
 * Which sign-in methods this deployment actually supports, so the frontend only offers ones that
 * work (e.g. a demo with no mail provider hides "sign in with a code" and password reset).
 *
 * @param emailEnabled              verification / sign-in-code / password-reset emails are delivered
 * @param githubEnabled             "Continue with GitHub" is configured
 * @param emailVerificationRequired new email/password accounts must verify their address first
 */
public record AuthOptionsResponse(boolean emailEnabled, boolean githubEnabled, boolean emailVerificationRequired) {
}
