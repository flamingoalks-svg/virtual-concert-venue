package ru.mirea.vcv.app.auth;

/** Роль учётной записи. Права растут сверху вниз: организатор умеет всё, что зритель, владелец — всё. */
public enum Role {
    VIEWER("Зритель"),
    ORGANIZER("Организатор"),
    OWNER("Владелец");

    private final String title;

    Role(String title) {
        this.title = title;
    }

    public String getTitle() {
        return title;
    }

    /** Может ли роль управлять концертами и залами. */
    public boolean canOrganize() {
        return this == ORGANIZER || this == OWNER;
    }
}
