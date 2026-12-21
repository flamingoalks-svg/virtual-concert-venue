package ru.mirea.vcv.app.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import ru.mirea.vcv.app.model.EventListing;
import ru.mirea.vcv.app.model.Venue;
import ru.mirea.vcv.app.model.Viewpoint;
import ru.mirea.vcv.oop.event.Event;
import ru.mirea.vcv.oop.refund.RefundBasis;
import ru.mirea.vcv.oop.refund.RefundRequest;
import ru.mirea.vcv.oop.ticket.StateTransition;
import ru.mirea.vcv.oop.ticket.Ticket;
import ru.mirea.vcv.oop.ticket.TicketState;

/**
 * Запись и чтение данных платформы в PostgreSQL. Все запросы параметризованы
 * (PreparedStatement), поэтому данные из запросов пользователя не попадают в текст SQL.
 * Фиксацию транзакции выполняет вызывающая сторона ({@link #commit()}).
 */
public class Store {

    private final Connection c;

    public Store(Connection c) {
        this.c = c;
    }

    public void commit() {
        try {
            c.commit();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public void rollback() {
        try {
            c.rollback();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    // ---------- площадки и точки обзора ----------

    public Optional<Venue> findVenue(long venueId) {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT venue_id, organizer_id, title FROM venue WHERE venue_id = ?")) {
            ps.setLong(1, venueId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                return Optional.of(new Venue(rs.getLong(1), rs.getLong(2), rs.getString(3), viewpoints(venueId)));
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public List<Venue> listVenues() {
        List<Long> ids = new ArrayList<>();
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT venue_id FROM venue ORDER BY venue_id")) {
            while (rs.next()) {
                ids.add(rs.getLong(1));
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
        List<Venue> result = new ArrayList<>();
        for (long id : ids) {
            findVenue(id).ifPresent(result::add);
        }
        return result;
    }

    /** Создание площадки по шаблону: копируются точки обзора шаблонной площадки. */
    public long createVenueFromTemplate(long organizerId, String title, long templateVenueId) {
        try {
            long id;
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO venue (organizer_id, title) VALUES (?, ?) RETURNING venue_id")) {
                ps.setLong(1, organizerId);
                ps.setString(2, title);
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    id = rs.getLong(1);
                }
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "INSERT INTO viewpoint (venue_id, title, panorama_file, sort_order, pos_x, pos_y, pos_z)"
                            + " SELECT ?, title, panorama_file, sort_order, pos_x, pos_y, pos_z"
                            + " FROM viewpoint WHERE venue_id = ?")) {
                ps.setLong(1, id);
                ps.setLong(2, templateVenueId);
                if (ps.executeUpdate() == 0) {
                    throw new IllegalArgumentException("У шаблона " + templateVenueId + " нет точек обзора");
                }
            }
            return id;
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    private List<Viewpoint> viewpoints(long venueId) throws SQLException {
        List<Viewpoint> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT viewpoint_id, title, panorama_file, sort_order, pos_x, pos_y, pos_z"
                        + " FROM viewpoint WHERE venue_id = ? ORDER BY sort_order")) {
            ps.setLong(1, venueId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Viewpoint(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4),
                            rs.getFloat(5), rs.getFloat(6), rs.getFloat(7)));
                }
            }
        }
        return list;
    }

    // ---------- мероприятия ----------

    public String nextEventId() {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT COALESCE(MAX(CAST(SUBSTRING(event_id FROM 2) AS INTEGER)), 0) + 1 FROM event"
                        + " WHERE event_id ~ '^E[0-9]+$'")) {
            rs.next();
            return "E" + rs.getInt(1);
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public void insertEvent(EventListing l) {
        Event e = l.getEvent();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO event (event_id, venue_id, title, starts_at, duration_sec, recording_url,"
                        + " instance_capacity, price_kop, cancelled, audio_url) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, e.getId());
            ps.setLong(2, l.getVenue().getId());
            ps.setString(3, e.getTitle());
            ps.setTimestamp(4, Timestamp.from(e.getStart()));
            ps.setLong(5, e.getDuration().getSeconds());
            ps.setString(6, l.getRecordingUrl());
            ps.setInt(7, e.getInstanceCapacity());
            ps.setLong(8, l.getPriceKop());
            ps.setBoolean(9, e.isCancelled());
            ps.setString(10, l.getAudioUrl());
            ps.executeUpdate();
        } catch (SQLException ex) {
            throw new StoreException(ex);
        }
    }

    /** Запись и звуковая дорожка мероприятия, выбранные организатором. */
    public void updateMedia(String eventId, String recordingUrl, String audioUrl) {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE event SET recording_url = ?, audio_url = ? WHERE event_id = ?")) {
            ps.setString(1, recordingUrl);
            ps.setString(2, audioUrl);
            ps.setString(3, eventId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public void markCancelled(String eventId) {
        try (PreparedStatement ps = c.prepareStatement("UPDATE event SET cancelled = TRUE WHERE event_id = ?")) {
            ps.setString(1, eventId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public List<EventListing> loadEvents() {
        List<EventListing> result = new ArrayList<>();
        Map<Long, Venue> venues = new LinkedHashMap<>();
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(
                "SELECT event_id, venue_id, title, starts_at, duration_sec, recording_url, instance_capacity,"
                        + " price_kop, cancelled, audio_url FROM event ORDER BY starts_at, event_id")) {
            List<Object[]> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(new Object[]{rs.getString(1), rs.getLong(2), rs.getString(3),
                        rs.getTimestamp(4).toInstant(), rs.getLong(5), rs.getString(6), rs.getInt(7),
                        rs.getLong(8), rs.getBoolean(9), rs.getString(10)});
            }
            for (Object[] r : rows) {
                long venueId = (Long) r[1];
                Venue v = venues.computeIfAbsent(venueId, id -> findVenue(id).orElseThrow());
                Event e = new Event((String) r[0], (String) r[2], (Instant) r[3],
                        Duration.ofSeconds((Long) r[4]), (Integer) r[6]);
                if ((Boolean) r[8]) {
                    e.cancel();
                }
                result.add(new EventListing(e, v, (Long) r[7], (String) r[5], (String) r[9]));
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
        return result;
    }

    // ---------- зрители ----------

    public long findOrCreateViewer(String email) {
        String normalized = email.trim().toLowerCase();
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO viewer (email) VALUES (?) ON CONFLICT (email) DO UPDATE SET email = EXCLUDED.email"
                        + " RETURNING viewer_id")) {
            ps.setString(1, normalized);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public Optional<String> viewerEmail(long viewerId) {
        try (PreparedStatement ps = c.prepareStatement("SELECT email FROM viewer WHERE viewer_id = ?")) {
            ps.setLong(1, viewerId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    // ---------- билеты и история состояний ----------

    /** Вставляет или обновляет строку билета. */
    public void upsertTicket(Ticket t) {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO ticket (ticket_code, event_id, buyer_id, viewer_id, price_kop, state, reserved_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)"
                        + " ON CONFLICT (ticket_code) DO UPDATE SET viewer_id = EXCLUDED.viewer_id,"
                        + " state = EXCLUDED.state")) {
            ps.setString(1, t.getCode());
            ps.setString(2, t.getEvent().getId());
            ps.setLong(3, Long.parseLong(t.getBuyerId()));
            if (t.getViewerId() == null) {
                ps.setNull(4, Types.BIGINT);
            } else {
                ps.setLong(4, Long.parseLong(t.getViewerId()));
            }
            ps.setLong(5, t.getPriceKop());
            ps.setString(6, t.getState().name());
            Instant reserved = t.getReservedAt() != null ? t.getReservedAt() : Instant.EPOCH;
            ps.setTimestamp(7, Timestamp.from(reserved));
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    /** Записывает переходы истории, начиная с номера fromIndex (нумерация в базе с 1). */
    public void insertTransitions(Ticket t, int fromIndex) {
        List<StateTransition> h = t.getHistory();
        if (fromIndex >= h.size()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO ticket_transition (ticket_code, seq_no, from_state, to_state, happened_at, reason)"
                        + " VALUES (?, ?, ?, ?, ?, ?)")) {
            for (int i = fromIndex; i < h.size(); i++) {
                StateTransition tr = h.get(i);
                ps.setString(1, t.getCode());
                ps.setInt(2, i + 1);
                ps.setString(3, tr.getFrom().name());
                ps.setString(4, tr.getTo().name());
                ps.setTimestamp(5, Timestamp.from(tr.getAt()));
                ps.setString(6, tr.getReason());
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public Optional<Ticket> loadTicket(String code, Map<String, Event> events) {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT ticket_code, event_id, buyer_id, viewer_id, price_kop, reserved_at"
                        + " FROM ticket WHERE ticket_code = ?")) {
            ps.setString(1, code);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                Event e = events.get(rs.getString(2));
                if (e == null) {
                    return Optional.empty();
                }
                long viewer = rs.getLong(4);
                String viewerId = rs.wasNull() ? null : String.valueOf(viewer);
                String buyer = String.valueOf(rs.getLong(3));
                long price = rs.getLong(5);
                Instant reserved = rs.getTimestamp(6).toInstant();
                return Optional.of(Ticket.restore(code, e, buyer, price, reserved, viewerId, transitions(code)));
            }
        } catch (SQLException ex) {
            throw new StoreException(ex);
        }
    }

    public List<String> ticketCodes(String eventId) {
        List<String> codes = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT ticket_code FROM ticket WHERE event_id = ? ORDER BY reserved_at, ticket_code")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    codes.add(rs.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
        return codes;
    }

    /** Коды билетов, купленных на указанную почту, — от новых к старым. */
    public List<String> ticketCodesOfBuyer(String email) {
        List<String> codes = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT t.ticket_code FROM ticket t JOIN viewer v ON v.viewer_id = t.buyer_id"
                        + " WHERE v.email = ? ORDER BY t.reserved_at DESC, t.ticket_code")) {
            ps.setString(1, email.trim().toLowerCase());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    codes.add(rs.getString(1));
                }
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
        return codes;
    }

    private List<StateTransition> transitions(String code) throws SQLException {
        List<StateTransition> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT from_state, to_state, happened_at, reason FROM ticket_transition"
                        + " WHERE ticket_code = ? ORDER BY seq_no")) {
            ps.setString(1, code);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new StateTransition(code, TicketState.valueOf(rs.getString(1)),
                            TicketState.valueOf(rs.getString(2)), rs.getTimestamp(3).toInstant(),
                            rs.getString(4)));
                }
            }
        }
        return list;
    }

    /** Число билетов мероприятия по состояниям. */
    public Map<TicketState, Integer> ticketCountsByState(String eventId) {
        Map<TicketState, Integer> counts = new LinkedHashMap<>();
        for (TicketState s : TicketState.values()) {
            counts.put(s, 0);
        }
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT state, COUNT(*) FROM ticket WHERE event_id = ? GROUP BY state")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    counts.put(TicketState.valueOf(rs.getString(1)), rs.getInt(2));
                }
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
        return counts;
    }

    // ---------- заявки на возврат ----------

    /**
     * Сохраняет заявку. Заявитель — зритель (id зрителя) или организатор мероприятия:
     * для заявок, созданных при отмене, передаётся organizerId.
     */
    public void insertRefund(RefundRequest r, Long viewerId, Long organizerId) {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO refund_request (ticket_code, viewer_id, organizer_id, requested_at, basis, approved,"
                        + " percent, amount_kop, reject_reason) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, r.getTicketCode());
            setNullableLong(ps, 2, viewerId);
            setNullableLong(ps, 3, organizerId);
            ps.setTimestamp(4, Timestamp.from(r.getRequestedAt()));
            ps.setString(5, r.getBasis().name());
            ps.setBoolean(6, r.isApproved());
            ps.setInt(7, r.getPercent());
            ps.setLong(8, r.getAmountKop());
            ps.setString(9, r.isApproved() ? null : r.getDecision());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    /** Журнал заявок на возврат по мероприятию. */
    public List<RefundRow> refunds(String eventId) {
        List<RefundRow> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT r.request_id, r.ticket_code, v.email, o.title, r.requested_at, r.basis, r.approved,"
                        + " r.percent, r.amount_kop, r.reject_reason FROM refund_request r"
                        + " JOIN ticket t ON t.ticket_code = r.ticket_code"
                        + " LEFT JOIN viewer v ON v.viewer_id = r.viewer_id"
                        + " LEFT JOIN organizer o ON o.organizer_id = r.organizer_id"
                        + " WHERE t.event_id = ? ORDER BY r.request_id")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String requester = rs.getString(3) != null ? rs.getString(3) : rs.getString(4);
                    list.add(new RefundRow(rs.getLong(1), rs.getString(2), requester,
                            rs.getTimestamp(5).toInstant(), RefundBasis.valueOf(rs.getString(6)),
                            rs.getBoolean(7), rs.getInt(8), rs.getLong(9), rs.getString(10)));
                }
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
        return list;
    }

    // ---------- экземпляры зала и сеансы ----------

    /** Записывает число зрителей в экземпляре и возвращает его идентификатор. */
    public long upsertInstance(String eventId, int number, int viewerCount) {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO hall_instance (event_id, number, viewer_count) VALUES (?, ?, ?)"
                        + " ON CONFLICT (event_id, number) DO UPDATE SET viewer_count = EXCLUDED.viewer_count"
                        + " RETURNING instance_id")) {
            ps.setString(1, eventId);
            ps.setInt(2, number);
            ps.setInt(3, viewerCount);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public long insertSession(String ticketCode, long instanceId, long viewpointId, Instant startedAt) {
        try (PreparedStatement ps = c.prepareStatement(
                "INSERT INTO hall_session (ticket_code, instance_id, viewpoint_id, started_at)"
                        + " VALUES (?, ?, ?, ?) RETURNING session_id")) {
            ps.setString(1, ticketCode);
            ps.setLong(2, instanceId);
            ps.setLong(3, viewpointId);
            ps.setTimestamp(4, Timestamp.from(startedAt));
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public void closeSession(long sessionId, Instant endedAt) {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE hall_session SET ended_at = ? WHERE session_id = ? AND ended_at IS NULL")) {
            ps.setTimestamp(1, Timestamp.from(endedAt));
            ps.setLong(2, sessionId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    public void updateSessionViewpoint(long sessionId, long viewpointId) {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE hall_session SET viewpoint_id = ? WHERE session_id = ?")) {
            ps.setLong(1, viewpointId);
            ps.setLong(2, sessionId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    /**
     * При запуске сервера сеансы, оставшиеся открытыми после остановки, закрываются,
     * а счётчики экземпляров обнуляются: соединения зрителей со старым процессом разорваны.
     *
     * @return число закрытых сеансов
     */
    public int closeStaleSessions(Instant now) {
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE hall_session SET ended_at = GREATEST(?, started_at) WHERE ended_at IS NULL");
             Statement st = c.createStatement()) {
            ps.setTimestamp(1, Timestamp.from(now));
            int n = ps.executeUpdate();
            st.executeUpdate("UPDATE hall_instance SET viewer_count = 0");
            return n;
        } catch (SQLException e) {
            throw new StoreException(e);
        }
    }

    /** Число открытых сеансов по данным базы — для сверки со счётчиками экземпляров. */
    public Map<Integer, Integer> openSessionsByInstance(String eventId) {
        Map<Integer, Integer> m = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT i.number, i.viewer_count, COUNT(s.session_id) FROM hall_instance i"
                        + " LEFT JOIN hall_session s ON s.instance_id = i.instance_id AND s.ended_at IS NULL"
                        + " WHERE i.event_id = ? GROUP BY i.number, i.viewer_count ORDER BY i.number")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    m.put(rs.getInt(1), rs.getInt(3));
                }
            }
        } catch (SQLException e) {
            throw new StoreException(e);
        }
        return m;
    }

    private static void setNullableLong(PreparedStatement ps, int i, Long v) throws SQLException {
        if (v == null) {
            ps.setNull(i, Types.BIGINT);
        } else {
            ps.setLong(i, v);
        }
    }

    /** Строка журнала заявок на возврат. */
    public static final class RefundRow {
        public final long id;
        public final String ticketCode;
        public final String requester;
        public final Instant requestedAt;
        public final RefundBasis basis;
        public final boolean approved;
        public final int percent;
        public final long amountKop;
        public final String rejectReason;

        RefundRow(long id, String ticketCode, String requester, Instant requestedAt, RefundBasis basis,
                  boolean approved, int percent, long amountKop, String rejectReason) {
            this.id = id;
            this.ticketCode = ticketCode;
            this.requester = requester;
            this.requestedAt = requestedAt;
            this.basis = basis;
            this.approved = approved;
            this.percent = percent;
            this.amountKop = amountKop;
            this.rejectReason = rejectReason;
        }
    }
}
