package ru.mirea.vcv.app;

import static org.junit.Assume.assumeTrue;

import java.sql.Connection;
import java.sql.SQLException;
import ru.mirea.vcv.app.db.Database;

/**
 * Подключение к отдельной тестовой базе PostgreSQL. Параметры: VCV_TEST_DB_URL
 * (jdbc:postgresql://localhost:5432/vcv_test), VCV_TEST_DB_USER (postgres),
 * VCV_TEST_DB_PASSWORD (пусто). Перед каждым тестом таблицы удаляются и создаются
 * заново скриптами db/schema.sql и db/seed.sql. Если база недоступна, тесты
 * с базой пропускаются (JUnit Assume), а модульные тесты выполняются как обычно.
 */
public final class TestDb {

    private TestDb() {
    }

    public static Connection fresh() {
        String url = env("VCV_TEST_DB_URL", "jdbc:postgresql://localhost:5432/vcv_test");
        Connection c;
        try {
            c = Database.connect(url, env("VCV_TEST_DB_USER", "postgres"), env("VCV_TEST_DB_PASSWORD", ""));
        } catch (SQLException e) {
            assumeTrue("Тестовая база недоступна (" + url + "): " + e.getMessage(), false);
            return null;
        }
        try {
            Database.dropAll(c);
            Database.migrate(c);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return c;
    }

    /** Ещё одно подключение к той же тестовой базе (без пересоздания таблиц). */
    public static Connection connect() throws SQLException {
        return Database.connect(env("VCV_TEST_DB_URL", "jdbc:postgresql://localhost:5432/vcv_test"),
                env("VCV_TEST_DB_USER", "postgres"), env("VCV_TEST_DB_PASSWORD", ""));
    }

    private static String env(String name, String def) {
        String v = System.getenv(name);
        return v == null || v.isEmpty() ? def : v;
    }
}
