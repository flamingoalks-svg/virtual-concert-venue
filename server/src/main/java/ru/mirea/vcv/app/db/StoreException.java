package ru.mirea.vcv.app.db;

import java.sql.SQLException;

/** Ошибка обращения к базе данных; исходное SQLException сохраняется как причина. */
public class StoreException extends RuntimeException {

    public StoreException(SQLException cause) {
        super("Ошибка базы данных: " + cause.getMessage(), cause);
    }

    /** Код SQLSTATE PostgreSQL, например 23505 — нарушение уникальности. */
    public String sqlState() {
        return ((SQLException) getCause()).getSQLState();
    }
}
