package com.codepilot.dto.auth;

/**
 * @param verificationRequired false when the account is usable immediately (email verification is
 *                             switched off), so the client can skip the "enter your code" step.
 */
public record RegisterResponse(UserDto user, String message, boolean verificationRequired) {
}
