package com.platform.api.auth;

import org.springframework.http.HttpStatus;

/** A password-login failure, already mapped to the public {@code /auth/login} error contract. */
public class LoginFailedException extends RuntimeException {

    public enum Kind {
        /** Wrong password, unknown user, disabled user, SSO-only user, or locked out — deliberately indistinguishable. */
        INVALID_CREDENTIALS(HttpStatus.UNAUTHORIZED, "invalid_credentials", "Invalid username or password."),
        /** Reserved: no MFA support yet, never thrown today. */
        MFA_REQUIRED(HttpStatus.CONFLICT, "mfa_required",
                "This account requires multi-factor authentication, which is not supported yet.");

        final HttpStatus status;
        final String code;
        final String message;

        Kind(HttpStatus status, String code, String message) {
            this.status = status;
            this.code = code;
            this.message = message;
        }
    }

    private final Kind kind;

    public LoginFailedException(Kind kind) {
        super(kind.code);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
