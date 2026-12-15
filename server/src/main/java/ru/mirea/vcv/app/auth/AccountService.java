package ru.mirea.vcv.app.auth;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import ru.mirea.vcv.app.BusinessException;
import ru.mirea.vcv.app.NotFoundException;
import ru.mirea.vcv.app.db.StoreException;

/**
 * Учётные записи сайта: регистрация, вход, сеансы и роли.
 *
 * <p>Владельцем (OWNER) становится первый зарегистрированный пользователь базы. Если задана
 * почта владельца (переменная VCV_OWNER_EMAIL), владельцем может стать только этот адрес —
 * так сайт защищён, если его когда-нибудь откроют в интернет на пустой базе. Остальные
 * пользователи регистрируются зрителями; роль организатора им выдаёт владелец.
 *
 * <p>Сервис работает со своим подключением к базе, отдельным от подключения платформы,
 * поэтому вход на сайт не ждёт операций зала. Все методы синхронизированы.
 */
public class AccountService {

    public static final Duration SESSION_TTL = Duration.ofDays(30);
    public static final int MIN_PASSWORD = 8;
    static final int MAX_FAILURES = 5;
    static final Duration LOCKOUT = Duration.ofMinutes(1);

    private static final String DUMMY_HASH = Passwords.hash("dummy-password-for-timing");

    private final Connection c;
    private final Clock clock;
    private final String ownerEmail;
    private final Map<String, int[]> failures = new HashMap<>();
    private final Map<String, Instant> lockedUntil = new HashMap<>();

    /** Результат входа или регистрации: токен для cookie и учётная запись. */
    public static final class Login {
        public final String token;
        public final Account account;

        Login(String token, Account account) {
            this.token = token;
            this.account = account;
        }
    }

    public AccountService(Connection c, Clock clock, String ownerEmail) {
        this.c = c;
        this.clock = clock;
        this.ownerEmail = ownerEmail == null || ownerEmail.trim().isEmpty() ? null
                : ownerEmail.trim().toLowerCase();
    }

    public synchronized Login register(String rawEmail, String rawName, String password) {
        String email = normalizeEmail(rawEmail);
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty() || name.length() > 100) {
            throw new BusinessException("имя: от 1 до 100 символов");
        }
        checkPassword(password);
        return tx(() -> {
            if (find(email).isPresent()) {
                throw new BusinessException("аккаунт с такой почтой уже есть — войдите");
            }
            boolean ownerFree = !hasOwner();
            boolean owner = ownerFree && (ownerEmail == null || ownerEmail.equals(email));
            Role role = owner ? Role.OWNER : Role.VIEWER;
            Instant now = clock.instant();
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO app_user (email, display_name, password_hash, role, created_at)"
                            + " VALUES (?, ?, ?, ?, ?) RETURNING user_id")) {
                ps.setString(1, email);
                ps.setString(2, name);
                ps.setString(3, Passwords.hash(password));
                ps.setString(4, role.name());
                ps.setTimestamp(5, Timestamp.from(now));
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    id = rs.getLong(1);
                }
            }
            Account a = new Account(id, email, name, role, now);
            return new Login(openSession(id), a);
        });
    }

    public synchronized Login login(String rawEmail, String password) {
        String email = rawEmail == null ? "" : rawEmail.trim().toLowerCase();
        Instant now = clock.instant();
        Instant until = lockedUntil.get(email);
        if (until != null && now.isBefore(until)) {
            throw new BusinessException("слишком много неудачных попыток — подождите минуту");
        }
        return tx(() -> {
            Optional<Object[]> row = findWithHash(email);
            // при неизвестной почте хеш всё равно вычисляется: время ответа не выдаёт, есть ли такой аккаунт
            boolean ok = Passwords.verify(password == null ? "" : password,
                    row.isPresent() ? (String) row.get()[1] : DUMMY_HASH) && row.isPresent();
            if (!ok) {
                int[] n = failures.computeIfAbsent(email, k -> new int[1]);
                if (++n[0] >= MAX_FAILURES) {
                    lockedUntil.put(email, now.plus(LOCKOUT));
                    n[0] = 0;
                }
                throw new BusinessException("неверная почта или пароль");
            }
            failures.remove(email);
            lockedUntil.remove(email);
            Account a = (Account) row.get()[0];
            return new Login(openSession(a.getId()), a);
        });
    }

    public synchronized void logout(String token) {
        if (token == null || token.isEmpty()) {
            return;
        }
        tx(() -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM user_session WHERE token_hash = ?")) {
                ps.setString(1, Passwords.sha256Hex(token));
                ps.executeUpdate();
            }
            return null;
        });
    }

    /** Учётная запись по токену из cookie; пусто, если токена нет или сеанс истёк. */
    public synchronized Optional<Account> authenticate(String token) {
        if (token == null || token.isEmpty() || token.length() > 100) {
            return Optional.empty();
        }
        return tx(() -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT u.user_id, u.email, u.display_name, u.role, u.created_at FROM user_session s"
                            + " JOIN app_user u ON u.user_id = s.user_id"
                            + " WHERE s.token_hash = ? AND s.expires_at > ?")) {
                ps.setString(1, Passwords.sha256Hex(token));
                ps.setTimestamp(2, Timestamp.from(clock.instant()));
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(account(rs)) : Optional.<Account>empty();
                }
            }
        });
    }

    /** Смена пароля. Остальные сеансы пользователя закрываются, текущий остаётся. */
    public synchronized void changePassword(Account who, String currentToken, String oldPassword, String newPassword) {
        checkPassword(newPassword);
        tx(() -> {
            Object[] row = findWithHash(who.getEmail()).orElseThrow(() -> new NotFoundException("аккаунт"));
            if (!Passwords.verify(oldPassword == null ? "" : oldPassword, (String) row[1])) {
                throw new BusinessException("текущий пароль указан неверно");
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE app_user SET password_hash = ? WHERE user_id = ?")) {
                ps.setString(1, Passwords.hash(newPassword));
                ps.setLong(2, who.getId());
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "DELETE FROM user_session WHERE user_id = ? AND token_hash <> ?")) {
                ps.setLong(1, who.getId());
                ps.setString(2, Passwords.sha256Hex(currentToken == null ? "" : currentToken));
                ps.executeUpdate();
            }
            return null;
        });
    }

    public synchronized Account rename(Account who, String rawName) {
        String name = rawName == null ? "" : rawName.trim();
        if (name.isEmpty() || name.length() > 100) {
            throw new BusinessException("имя: от 1 до 100 символов");
        }
        return tx(() -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE app_user SET display_name = ? WHERE user_id = ?")) {
                ps.setString(1, name);
                ps.setLong(2, who.getId());
                ps.executeUpdate();
            }
            return new Account(who.getId(), who.getEmail(), name, who.getRole(), who.getCreatedAt());
        });
    }

    public synchronized List<Account> users() {
        return tx(() -> {
            List<Account> list = new ArrayList<>();
            try (PreparedStatement ps = c.prepareStatement(
                    "SELECT user_id, email, display_name, role, created_at FROM app_user ORDER BY user_id");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(account(rs));
                }
            }
            return list;
        });
    }

    /** Назначение роли. Только владелец; себе роль не меняет; второго владельца быть не может. */
    public synchronized Account setRole(Account actor, long userId, Role role) {
        if (actor.getRole() != Role.OWNER) {
            throw AuthException.forbidden();
        }
        if (role == Role.OWNER) {
            throw new BusinessException("владелец у сайта один");
        }
        if (actor.getId() == userId) {
            throw new BusinessException("свою роль владелец не меняет");
        }
        return tx(() -> {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE app_user SET role = ? WHERE user_id = ? AND role <> 'OWNER'"
                            + " RETURNING user_id, email, display_name, role, created_at")) {
                ps.setString(1, role.name());
                ps.setLong(2, userId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new NotFoundException("пользователь " + userId);
                    }
                    return account(rs);
                }
            }
        });
    }

    /** Удаляет истёкшие сеансы. Вызывается таймером обслуживания. */
    public synchronized int purgeExpired() {
        return tx(() -> {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM user_session WHERE expires_at <= ?")) {
                ps.setTimestamp(1, Timestamp.from(clock.instant()));
                return ps.executeUpdate();
            }
        });
    }

    // ---------- внутреннее ----------

    private String openSession(long userId) throws SQLException {
        String token = Passwords.newToken();
        Instant now = clock.instant();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO user_session (token_hash, user_id, created_at, expires_at) VALUES (?, ?, ?, ?)")) {
            ps.setString(1, Passwords.sha256Hex(token));
            ps.setLong(2, userId);
            ps.setTimestamp(3, Timestamp.from(now));
            ps.setTimestamp(4, Timestamp.from(now.plus(SESSION_TTL)));
            ps.executeUpdate();
        }
        return token;
    }

    private boolean hasOwner() throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM app_user WHERE role = 'OWNER'");
             ResultSet rs = ps.executeQuery()) {
            return rs.next();
        }
    }

    private Optional<Account> find(String email) throws SQLException {
        return findWithHash(email).map(r -> (Account) r[0]);
    }

    private Optional<Object[]> findWithHash(String email) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT user_id, email, display_name, role, created_at, password_hash FROM app_user WHERE email = ?")) {
            ps.setString(1, email);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Object[] {account(rs), rs.getString(6)}) : Optional.empty();
            }
        }
    }

    private static Account account(ResultSet rs) throws SQLException {
        return new Account(rs.getLong(1), rs.getString(2), rs.getString(3), Role.valueOf(rs.getString(4)),
                rs.getTimestamp(5).toInstant());
    }

    private static String normalizeEmail(String raw) {
        String email = raw == null ? "" : raw.trim().toLowerCase();
        if (email.length() > 254 || !email.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw new BusinessException("некорректный email");
        }
        return email;
    }

    private static void checkPassword(String password) {
        if (password == null || password.length() < MIN_PASSWORD) {
            throw new BusinessException("пароль: не короче " + MIN_PASSWORD + " символов");
        }
        if (password.length() > 128) {
            throw new BusinessException("пароль: не длиннее 128 символов");
        }
    }

    private interface SqlOp<T> {
        T run() throws SQLException;
    }

    private <T> T tx(SqlOp<T> op) {
        try {
            T r = op.run();
            c.commit();
            return r;
        } catch (SQLException e) {
            rollbackQuietly();
            throw new StoreException(e);
        } catch (RuntimeException e) {
            rollbackQuietly();
            throw e;
        }
    }

    private void rollbackQuietly() {
        try {
            c.rollback();
        } catch (SQLException ignored) {
            // соединение будет проверено следующим запросом
        }
    }
}
