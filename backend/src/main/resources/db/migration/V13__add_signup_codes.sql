-- Sign-in codes requested for an email that has no account yet ("Sign in with a code" and the
-- password-reset form both work for new emails). Entering the code proves the person owns the
-- address, so that is when the account is created (see AuthService). Until then nothing exists:
-- a request alone can't claim an address ahead of its owner's own sign-up.
CREATE TABLE signup_codes (
    email           VARCHAR(255) PRIMARY KEY,
    code            VARCHAR(6)   NOT NULL,
    expires_at      TIMESTAMPTZ  NOT NULL,
    -- Wrong guesses so far; the code stops working after a few (AuthService.MAX_FAILED_ATTEMPTS).
    failed_attempts INT          NOT NULL DEFAULT 0,
    sent_at         TIMESTAMPTZ  NOT NULL
);
