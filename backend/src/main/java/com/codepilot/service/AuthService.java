package com.codepilot.service;

import com.codepilot.dto.auth.AuthResponse;
import com.codepilot.dto.auth.LoginRequest;
import com.codepilot.dto.auth.MessageResponse;
import com.codepilot.dto.auth.RegisterRequest;
import com.codepilot.dto.auth.RegisterResponse;
import com.codepilot.dto.auth.UserDto;
import com.codepilot.entity.SignupCode;
import com.codepilot.entity.User;
import com.codepilot.exception.ApiException;
import com.codepilot.repository.SignupCodeRepository;
import com.codepilot.repository.UserRepository;
import com.codepilot.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;
    private final EmailService emailService;
    private final SignupCodeRepository signupCodeRepository;

    /** A new code isn't emailed again this soon after the last one, so the request form can't be
     * used to flood someone's inbox from many addresses (the per-IP rate limit alone can't). */
    static final Duration RESEND_COOLDOWN = Duration.ofSeconds(60);

    /** Wrong guesses a new email's code survives; after that a fresh code must be requested. */
    static final int MAX_FAILED_ATTEMPTS = 5;

    @Value("${app.verification.token-expiration-ms}")
    private long verificationTokenExpirationMs;

    @Value("${app.verification.required:true}")
    private boolean verificationRequired = true;

    // Deliberately much shorter than the verification code's 24h -- a login code stands in for a
    // password on every use, not just once during signup/recovery, so it should be dead again
    // well before anyone but the requester has a realistic chance to use a copy of it (an email
    // forwarded, a shared inbox, a shoulder-surfed screen).
    @Value("${app.login-otp.token-expiration-ms}")
    private long loginCodeExpirationMs;

    public boolean isVerificationRequired() {
        return verificationRequired;
    }

    private static String generateVerificationCode() {
        return "%06d".formatted(RANDOM.nextInt(1_000_000));
    }

    @Transactional
    public RegisterResponse register(RegisterRequest request) {
        if (userRepository.existsByEmail(request.email().toLowerCase())) {
            throw new ApiException(HttpStatus.CONFLICT, "An account with this email already exists");
        }

        if (!verificationRequired) {
            User user = userRepository.save(User.builder()
                    .email(request.email().toLowerCase())
                    .passwordHash(passwordEncoder.encode(request.password()))
                    .name(request.name())
                    .emailVerified(true)
                    .build());
            return new RegisterResponse(toDto(user), "Account created. You can sign in now.", false);
        }

        String token = UUID.randomUUID().toString();
        String code = generateVerificationCode();
        User user = User.builder()
                .email(request.email().toLowerCase())
                .passwordHash(passwordEncoder.encode(request.password()))
                .name(request.name())
                .emailVerified(false)
                .verificationToken(token)
                .verificationCode(code)
                .verificationTokenExpiresAt(Instant.now().plusMillis(verificationTokenExpirationMs))
                .build();
        user = userRepository.save(user);

        boolean emailSent = emailService.sendVerificationEmail(user.getEmail(), token, code);
        // Registering reveals its own existence anyway (see the 409 check above), so unlike
        // resendVerification() there's no anti-enumeration reason to hide a genuine send failure
        // from the person who just typed in their own email address.
        String message = emailSent
                ? "Account created. Check your email to verify your address before signing in."
                : "Account created, but we couldn't send the verification email right now. "
                        + "Use \"Resend verification email\" in a moment to try again.";

        return new RegisterResponse(toDto(user), message, true);
    }

    public AuthResponse login(LoginRequest request) {
        try {
            authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(request.email().toLowerCase(), request.password()));
        } catch (DisabledException e) {
            throw new ApiException(HttpStatus.FORBIDDEN, "Please verify your email before signing in");
        } catch (BadCredentialsException e) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password");
        }

        User user = userRepository.findByEmail(request.email().toLowerCase())
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "Invalid email or password"));

        String token = jwtService.generateToken(user.getId(), user.getEmail());
        return new AuthResponse(token, toDto(user));
    }

    @Transactional
    public MessageResponse verifyEmail(String token) {
        User user = userRepository.findByVerificationToken(token)
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "Invalid or already-used verification link"));

        if (user.isEmailVerified()) {
            return new MessageResponse("Email already verified. You can sign in.");
        }

        if (user.getVerificationTokenExpiresAt() == null || user.getVerificationTokenExpiresAt().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Verification link expired. Request a new one.");
        }

        user.setEmailVerified(true);
        user.setVerificationToken(null);
        user.setVerificationCode(null);
        user.setVerificationTokenExpiresAt(null);
        userRepository.save(user);

        return new MessageResponse("Email verified. You can sign in now.");
    }

    @Transactional
    public MessageResponse verifyCode(String email, String code) {
        // One message for "no such account", "wrong code", and "expired code" alike -- same
        // reasoning as resendVerification()'s generic message, plus it denies an attacker any
        // signal about which of the ~1M six-digit codes is closer to correct.
        String invalidMessage = "Invalid or expired code.";

        User user = userRepository.findByEmail(email.toLowerCase())
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, invalidMessage));

        if (user.isEmailVerified()) {
            return new MessageResponse("Email already verified. You can sign in.");
        }

        if (user.getVerificationCode() == null || !user.getVerificationCode().equals(code)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, invalidMessage);
        }

        if (user.getVerificationTokenExpiresAt() == null || user.getVerificationTokenExpiresAt().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Code expired. Request a new one.");
        }

        user.setEmailVerified(true);
        user.setVerificationToken(null);
        user.setVerificationCode(null);
        user.setVerificationTokenExpiresAt(null);
        userRepository.save(user);

        return new MessageResponse("Email verified. You can sign in now.");
    }

    @Transactional
    public MessageResponse resendVerification(String email) {
        // Deliberately constant regardless of whether the account exists, is already verified,
        // or the send below actually succeeds -- varying this message would let someone probe
        // for which emails have accounts (a classic user-enumeration leak).
        String genericMessage = "If that account exists and isn't verified yet, we've sent a new verification email.";

        userRepository.findByEmail(email.toLowerCase()).ifPresent(user -> {
            if (user.isEmailVerified()) {
                return;
            }
            String token = UUID.randomUUID().toString();
            String code = generateVerificationCode();
            user.setVerificationToken(token);
            user.setVerificationCode(code);
            user.setVerificationTokenExpiresAt(Instant.now().plusMillis(verificationTokenExpirationMs));
            userRepository.save(user);
            emailService.sendVerificationEmail(user.getEmail(), token, code);
        });

        return new MessageResponse(genericMessage);
    }

    /**
     * Emails a one-time code that signs in, or creates the account when the email is new. Used by
     * "Sign in with a code" and by the password-reset form. The response is the same whatever
     * the address (existing, unverified or new) and whether or not the send succeeds, so it
     * can't be used to find out who has an account.
     */
    @Transactional
    public MessageResponse requestLoginCode(String rawEmail) {
        String email = rawEmail.trim().toLowerCase();
        String genericMessage = "Check your inbox for a 6-digit code. It expires in %d minutes."
                .formatted(Math.max(1, loginCodeExpirationMs / 60_000));
        Instant now = Instant.now();

        Optional<User> existing = userRepository.findByEmail(email);
        if (existing.isPresent()) {
            // Unverified accounts get a code too: entering it proves the owner controls this
            // inbox, which verifies the account (see verifyLoginCode()).
            User user = existing.get();
            Instant lastSent = user.getLoginCodeExpiresAt() == null ? null
                    : user.getLoginCodeExpiresAt().minusMillis(loginCodeExpirationMs);
            if (lastSent != null && lastSent.plus(RESEND_COOLDOWN).isAfter(now)) {
                return new MessageResponse(genericMessage);
            }
            String code = generateVerificationCode();
            user.setLoginCode(code);
            user.setLoginCodeExpiresAt(now.plusMillis(loginCodeExpirationMs));
            userRepository.save(user);
            emailService.sendLoginCodeEmail(user.getEmail(), code);
            return new MessageResponse(genericMessage);
        }

        // A new email: nothing is created until the code is entered, so a request can't claim an
        // address ahead of its owner's own sign-up.
        signupCodeRepository.deleteExpired(now);
        Optional<SignupCode> pending = signupCodeRepository.findById(email);
        if (pending.isPresent() && pending.get().getSentAt().plus(RESEND_COOLDOWN).isAfter(now)) {
            return new MessageResponse(genericMessage);
        }
        String code = generateVerificationCode();
        signupCodeRepository.save(SignupCode.builder()
                .email(email)
                .code(code)
                .expiresAt(now.plusMillis(loginCodeExpirationMs))
                .failedAttempts(0)
                .sentAt(now)
                .build());
        emailService.sendLoginCodeEmail(email, code);
        return new MessageResponse(genericMessage);
    }

    // noRollbackFor: a wrong guess at a new email's code must still be counted (and the code
    // retired after MAX_FAILED_ATTEMPTS) even though the request fails.
    @Transactional(noRollbackFor = ApiException.class)
    public AuthResponse verifyLoginCode(String rawEmail, String code) {
        // One message for "no such account", "wrong code", and "expired code" alike -- same
        // enumeration/brute-force reasoning as verifyCode()'s identical choice.
        String invalidMessage = "Invalid or expired code.";
        String email = rawEmail.trim().toLowerCase();

        Optional<User> existing = userRepository.findByEmail(email);
        if (existing.isEmpty()) {
            User created = createAccountWithSignupCode(email, code, null);
            return new AuthResponse(jwtService.generateToken(created.getId(), created.getEmail()), toDto(created));
        }
        User user = existing.get();

        if (user.getLoginCode() == null || !user.getLoginCode().equals(code)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, invalidMessage);
        }

        if (user.getLoginCodeExpiresAt() == null || user.getLoginCodeExpiresAt().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Code expired. Request a new one.");
        }

        // Single-use: clear it immediately so the same code can't sign in twice, and so a code
        // leaked after use (forwarded email, shared inbox) is already dead.
        user.setLoginCode(null);
        user.setLoginCodeExpiresAt(null);
        if (!user.isEmailVerified()) {
            // The code proves this person controls the inbox, so the account is verified now. Its
            // password was chosen before anyone proved that -- possibly by someone who registered
            // this address first -- so it is retired, or they could sign in to the now-verified
            // account with it. A new password can be set with "Forgot password".
            markVerified(user);
            user.setPasswordHash(passwordEncoder.encode(UUID.randomUUID().toString()));
        }
        userRepository.save(user);

        String token = jwtService.generateToken(user.getId(), user.getEmail());
        return new AuthResponse(token, toDto(user));
    }

    /**
     * Creates the account for a new email whose emailed code was just entered. The account is
     * verified (the code proves the inbox is theirs). Without a password it has an unusable one;
     * "Forgot password" sets a real one later.
     */
    private User createAccountWithSignupCode(String email, String code, String password) {
        String invalidMessage = "Invalid or expired code.";
        SignupCode pending = signupCodeRepository.findById(email)
                .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, invalidMessage));
        if (pending.getExpiresAt().isBefore(Instant.now())) {
            signupCodeRepository.delete(pending);
            throw new ApiException(HttpStatus.BAD_REQUEST, "Code expired. Request a new one.");
        }
        if (!pending.getCode().equals(code)) {
            pending.setFailedAttempts(pending.getFailedAttempts() + 1);
            if (pending.getFailedAttempts() >= MAX_FAILED_ATTEMPTS) {
                signupCodeRepository.delete(pending);
            } else {
                signupCodeRepository.save(pending);
            }
            throw new ApiException(HttpStatus.BAD_REQUEST, invalidMessage);
        }
        signupCodeRepository.delete(pending);
        return userRepository.save(User.builder()
                .email(email)
                .passwordHash(passwordEncoder.encode(password != null ? password : UUID.randomUUID().toString()))
                .emailVerified(true)
                .build());
    }

    private static void markVerified(User user) {
        user.setEmailVerified(true);
        user.setVerificationToken(null);
        user.setVerificationCode(null);
        user.setVerificationTokenExpiresAt(null);
    }

    // Reset-by-code is deliberately built on the SAME email-a-code primitive as passwordless
    // login (requestLoginCode() / login_code), not a separate reset_token+link mechanism (what
    // this project had before) -- both actions need exactly the same proof (current control of
    // the inbox), and a link-based reset email was the one that kept landing in spam even after
    // the plain-text-alternative fix, while the bare-code sign-in email consistently didn't. One
    // fewer moving part, one fewer thing to keep independently deliverable.
    @Transactional(noRollbackFor = ApiException.class)
    public AuthResponse resetPasswordWithCode(String rawEmail, String code, String newPassword) {
        // Same generic-message reasoning as verifyLoginCode() -- one message for "no such
        // account", "wrong code", and "expired code" alike.
        String invalidMessage = "Invalid or expired code.";
        String email = rawEmail.trim().toLowerCase();

        Optional<User> existing = userRepository.findByEmail(email);
        if (existing.isEmpty()) {
            // A new email's code with a password: the account is created with that password.
            User created = createAccountWithSignupCode(email, code, newPassword);
            return new AuthResponse(jwtService.generateToken(created.getId(), created.getEmail()), toDto(created));
        }
        User user = existing.get();

        if (user.getLoginCode() == null || !user.getLoginCode().equals(code)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, invalidMessage);
        }

        if (user.getLoginCodeExpiresAt() == null || user.getLoginCodeExpiresAt().isBefore(Instant.now())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "Code expired. Request a new one.");
        }

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        // Single-use, same as verifyLoginCode() -- the same code must not also still be usable
        // to sign in afterward, or usable to reset the password a second time.
        user.setLoginCode(null);
        user.setLoginCodeExpiresAt(null);
        // The code proves inbox ownership, and the new password was just chosen by that owner.
        markVerified(user);
        userRepository.save(user);

        // Sign the user in immediately with the new password rather than making them submit the
        // login form right after -- they've already just proven both email ownership (the code)
        // and account control (setting a new password) in this same request.
        String token = jwtService.generateToken(user.getId(), user.getEmail());
        return new AuthResponse(token, toDto(user));
    }

    @Transactional(readOnly = true)
    public UserDto me(UUID userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "User not found"));
        return toDto(user);
    }

    private UserDto toDto(User user) {
        return new UserDto(user.getId(), user.getEmail(), user.getName());
    }
}
