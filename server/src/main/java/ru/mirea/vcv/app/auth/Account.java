package ru.mirea.vcv.app.auth;

import java.time.Instant;

/** Учётная запись сайта без пароля: этот объект можно передавать в ответы API. */
public final class Account {
    private final long id;
    private final String email;
    private final String name;
    private final Role role;
    private final Instant createdAt;

    public Account(long id, String email, String name, Role role, Instant createdAt) {
        this.id = id;
        this.email = email;
        this.name = name;
        this.role = role;
        this.createdAt = createdAt;
    }

    public long getId() {
        return id;
    }

    public String getEmail() {
        return email;
    }

    public String getName() {
        return name;
    }

    public Role getRole() {
        return role;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
