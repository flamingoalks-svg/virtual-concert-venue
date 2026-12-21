package ru.mirea.vcv.app.db;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Подключение к PostgreSQL и создание структуры базы данных.
 * Скрипты db/schema.sql и db/seed.sql попадают в сборку как ресурсы (см. pom.xml),
 * поэтому сервер и ручной запуск через psql используют один и тот же скрипт.
 */
public final class Database {

    private Database() {
    }

    public static Connection connect(String url, String user, String password) throws SQLException {
        Connection c = DriverManager.getConnection(url, user, password);
        c.setAutoCommit(false);
        return c;
    }

    /** Создаёт таблицы и начальные данные, если их ещё нет. */
    public static void migrate(Connection c) throws SQLException {
        runScript(c, "/db/schema.sql");
        runScript(c, "/db/seed.sql");
        c.commit();
    }

    /**
     * Концерты для афиши сайта: если впереди нет ни одного неотменённого концерта,
     * добавляются три учебных концерта клуба ORBIT (через 2, 7 и 14 дней, в 20:00 по Москве).
     * Вызывается только при запуске сервера, тесты работают с пустой афишей.
     */
    public static int seedConcerts(Connection c) throws SQLException {
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM event WHERE NOT cancelled AND starts_at > now()")) {
            rs.next();
            if (rs.getInt(1) > 0) {
                return 0;
            }
        }
        // у каждого концерта своя звуковая дорожка, чтобы показы различались на слух
        String[][] concerts = {{"LUMA — Orbit", "2", "150000", "/media/performance_audio.mp3"},
            {"FORMA — Silk", "7", "110000", "/media/forma_silk.mp3"},
            {"NAMI — Tide", "14", "90000", "/media/nami_tide.mp3"}};
        int added = 0;
        for (String[] k : concerts) {
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO event (event_id, venue_id, title, starts_at, duration_sec, recording_url,"
                            + " instance_capacity, price_kop, audio_url)"
                            + " SELECT 'E' || (COALESCE((SELECT MAX(CAST(SUBSTRING(event_id FROM 2) AS INTEGER))"
                            + " FROM event WHERE event_id ~ '^E[0-9]+$'), 0) + 1), MIN(venue_id), ?,"
                            + " date_trunc('day', now() AT TIME ZONE 'Europe/Moscow') AT TIME ZONE 'Europe/Moscow'"
                            + " + make_interval(days => ?, hours => 20), 180, '/media/performance.mp4', 50, ?, ?"
                            + " FROM venue")) {
                ps.setString(1, k[0]);
                ps.setInt(2, Integer.parseInt(k[1]));
                ps.setLong(3, Long.parseLong(k[2]));
                ps.setString(4, k[3]);
                added += ps.executeUpdate();
            }
        }
        c.commit();
        return added;
    }

    /** Удаляет все таблицы проекта. Используется только тестами на отдельной тестовой базе. */
    public static void dropAll(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("DROP TABLE IF EXISTS user_session, app_user, hall_session, hall_instance, refund_request, ticket_transition,"
                    + " ticket, viewer, event, viewpoint, venue, organizer CASCADE");
        }
        c.commit();
    }

    static void runScript(Connection c, String resource) throws SQLException {
        String sql;
        try (InputStream in = Database.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("Не найден скрипт " + resource);
            }
            sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Не удалось прочитать " + resource, e);
        }
        try (Statement st = c.createStatement()) {
            for (String statement : split(sql)) {
                st.execute(statement);
            }
        }
    }

    /** Делит скрипт на команды по «;», пропуская комментарии «--» и не трогая текст в кавычках. */
    static List<String> split(String sql) {
        List<String> result = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < sql.length(); i++) {
            char ch = sql.charAt(i);
            if (!inQuote && ch == '-' && i + 1 < sql.length() && sql.charAt(i + 1) == '-') {
                while (i < sql.length() && sql.charAt(i) != '\n') {
                    i++;
                }
                cur.append('\n');
                continue;
            }
            if (ch == '\'') {
                inQuote = !inQuote;
            }
            if (ch == ';' && !inQuote) {
                addIfNotBlank(result, cur);
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        addIfNotBlank(result, cur);
        return result;
    }

    private static void addIfNotBlank(List<String> result, StringBuilder sb) {
        String s = sb.toString().trim();
        if (!s.isEmpty()) {
            result.add(s);
        }
    }
}
