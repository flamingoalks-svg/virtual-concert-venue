package ru.mirea.vcv.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import ru.mirea.vcv.app.db.Database;

/**
 * Проверка ограничений целостности физической модели (db/schema.sql) прямыми
 * SQL-командами: база должна сама отклонять недопустимые данные, даже если их
 * попытается записать не платформа, а другая программа.
 */
public class PhysicalModelTest {

    private Connection c;

    @Before
    public void setUp() throws SQLException {
        c = TestDb.fresh();
        c.setAutoCommit(true);
        exec("INSERT INTO event (event_id, venue_id, title, starts_at, duration_sec, recording_url,"
                + " instance_capacity, price_kop) VALUES ('E1', 1, 'Концерт', now(), 180, '/media/p.mp4', 50, 150000)");
        exec("INSERT INTO viewer (email) VALUES ('a@example.org'), ('b@example.org')");
        exec("INSERT INTO ticket (ticket_code, event_id, buyer_id, price_kop, state, reserved_at)"
                + " VALUES ('T-1', 'E1', 1, 150000, 'PAID', now())");
        exec("INSERT INTO hall_instance (event_id, number) VALUES ('E1', 1)");
    }

    @After
    public void tearDown() throws SQLException {
        if (c != null) {
            c.close();
        }
    }

    @Test
    public void seedCreatesTemplateVenueWithThreeViewpointsAndIsIdempotent() throws SQLException {
        Database.migrate(withAutoCommitOff());
        assertEquals(3, count("SELECT COUNT(*) FROM viewpoint"));
        assertEquals(1, count("SELECT COUNT(*) FROM venue"));
    }

    @Test
    public void rejectsNegativePrice() {
        expectViolation("23514", "INSERT INTO ticket (ticket_code, event_id, buyer_id, price_kop, state, reserved_at)"
                + " VALUES ('T-2', 'E1', 1, -1, 'PAID', now())");
    }

    @Test
    public void rejectsUnknownTicketState() {
        expectViolation("23514", "UPDATE ticket SET state = 'LOST' WHERE ticket_code = 'T-1'");
    }

    @Test
    public void rejectsUsedTicketWithoutViewer() {
        expectViolation("23514", "UPDATE ticket SET state = 'USED' WHERE ticket_code = 'T-1'");
    }

    @Test
    public void rejectsTicketForUnknownEvent() {
        expectViolation("23503", "INSERT INTO ticket (ticket_code, event_id, buyer_id, price_kop, state, reserved_at)"
                + " VALUES ('T-3', 'E9', 1, 100, 'PAID', now())");
    }

    @Test
    public void allowsOnlyOneOpenSessionPerTicket() throws SQLException {
        exec("INSERT INTO hall_session (ticket_code, instance_id, started_at) VALUES ('T-1', 1, now())");
        expectViolation("23505", "INSERT INTO hall_session (ticket_code, instance_id, started_at) VALUES ('T-1', 1, now())");
        exec("UPDATE hall_session SET ended_at = now()");
        exec("INSERT INTO hall_session (ticket_code, instance_id, started_at) VALUES ('T-1', 1, now())");
        assertEquals(2, count("SELECT COUNT(*) FROM hall_session"));
    }

    @Test
    public void refundHasExactlyOneRequester() {
        expectViolation("23514", "INSERT INTO refund_request (ticket_code, viewer_id, organizer_id, requested_at, basis,"
                + " approved, percent, amount_kop) VALUES ('T-1', 1, 1, now(), 'VIEWER_REFUSAL', TRUE, 50, 75000)");
        expectViolation("23514", "INSERT INTO refund_request (ticket_code, requested_at, basis, approved, percent,"
                + " amount_kop) VALUES ('T-1', now(), 'VIEWER_REFUSAL', TRUE, 50, 75000)");
    }

    @Test
    public void rejectedRefundNeedsReasonAndZeroAmount() {
        expectViolation("23514", "INSERT INTO refund_request (ticket_code, viewer_id, requested_at, basis, approved,"
                + " percent, amount_kop) VALUES ('T-1', 1, now(), 'VIEWER_REFUSAL', FALSE, 0, 0)");
        expectViolation("23514", "INSERT INTO refund_request (ticket_code, viewer_id, requested_at, basis, approved,"
                + " percent, amount_kop) VALUES ('T-1', 1, now(), 'VIEWER_REFUSAL', TRUE, 150, 0)");
    }

    @Test
    public void rejectsDuplicateInstanceNumberAndNonPositiveCapacity() {
        expectViolation("23505", "INSERT INTO hall_instance (event_id, number) VALUES ('E1', 1)");
        expectViolation("23514", "INSERT INTO event (event_id, venue_id, title, starts_at, duration_sec, recording_url,"
                + " instance_capacity, price_kop) VALUES ('E2', 1, 'X', now(), 10, 'u', 0, 0)");
    }

    private Connection withAutoCommitOff() throws SQLException {
        c.setAutoCommit(false);
        return c;
    }

    private void exec(String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }

    private int count(String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private void expectViolation(String sqlState, String sql) {
        try {
            exec(sql);
            fail("Команда должна быть отклонена: " + sql);
        } catch (SQLException e) {
            assertEquals(e.getMessage(), sqlState, e.getSQLState());
        }
    }
}
