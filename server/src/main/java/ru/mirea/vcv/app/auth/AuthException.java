package ru.mirea.vcv.app.auth;

/** Нет входа (401) или не хватает прав (403). */
public class AuthException extends RuntimeException {
    private final boolean forbidden;

    public AuthException(String message, boolean forbidden) {
        super(message);
        this.forbidden = forbidden;
    }

    public static AuthException loginRequired() {
        return new AuthException("войдите в аккаунт", false);
    }

    public static AuthException forbidden() {
        return new AuthException("недостаточно прав", true);
    }

    public boolean isForbidden() {
        return forbidden;
    }
}
