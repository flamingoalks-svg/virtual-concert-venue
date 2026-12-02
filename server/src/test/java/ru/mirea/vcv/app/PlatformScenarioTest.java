package ru.mirea.vcv.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import ru.mirea.vcv.app.ConcertPlatform.EnterResult;
import ru.mirea.vcv.app.ConcertPlatform.HallState;
import ru.mirea.vcv.app.db.Store;
import ru.mirea.vcv.app.model.EventListing;
import ru.mirea.vcv.oop.admission.AdmissionResult;
import ru.mirea.vcv.oop.playback.PlaybackPhase;
import ru.mirea.vcv.oop.refund.RefundRequest;
import ru.mirea.vcv.oop.sale.SaleException;
import ru.mirea.vcv.oop.ticket.Ticket;
import ru.mirea.vcv.oop.ticket.TicketState;

/**
 * Сценарии использования платформы целиком: службы предметной области, хранение
 * в PostgreSQL и сеансы клиентов работают вместе. Номера сценариев соответствуют
 * таблице тестовых сценариев главы 5 отчёта.
 */
public class PlatformScenarioTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");
    private static final long PRICE = 150_000;

    private Connection c;
    private MutableClock clock;
    private ConcertPlatform platform;

    @Before
    public void setUp() {
        c = TestDb.fresh();
        clock = new MutableClock(T0);
        platform = new ConcertPlatform(new Store(c), clock);
    }

    @After
    public void tearDown() throws SQLException {
        if (c != null) {
            c.close();
        }
    }

    private EventListing eventIn(Duration untilStart, int capacity) {
        return platform.createEvent(1, "Учебный концерт", T0.plus(untilStart), Duration.ofSeconds(180), capacity,
                PRICE, "/media/performance.mp4");
    }

    private Ticket paidTicket(EventListing e, String email) {
        Ticket t = platform.reserve(e.getEvent().getId(), email);
        return platform.confirmPayment(t.getCode());
    }

    /** С1. Основной сценарий: покупка, вход, присутствие, реакция, синхронизация, выход. */
    @Test
    public void s01FullPathFromPurchaseToLeavingTheHall() throws SQLException {
        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        Ticket a = paidTicket(e, "anna@example.org");
        Ticket b = paidTicket(e, "boris@example.org");
        assertEquals(TicketState.PAID, a.getState());

        EnterResult ra = platform.enter(e.getEvent().getId(), a.getCode(), "anna@example.org");
        EnterResult rb = platform.enter(e.getEvent().getId(), b.getCode(), "boris@example.org");
        assertEquals(AdmissionResult.ADMITTED, ra.result);
        assertEquals(1, ra.session.instanceNumber());
        assertEquals(1, rb.session.instanceNumber());

        HallState before = platform.state(ra.session.getToken(), 0);
        assertEquals(PlaybackPhase.BEFORE_START, before.phase);
        assertEquals(2, before.participants.size());

        platform.react(rb.session.getToken(), "APPLAUSE");
        HallState seenByAnna = platform.state(ra.session.getToken(), 0);
        assertEquals(1, seenByAnna.reactions.size());
        assertEquals("Зритель " + rb.session.getDbId(), seenByAnna.reactions.get(0).label);
        assertEquals(0, platform.state(ra.session.getToken(), seenByAnna.lastSeq).reactions.size());

        long secondViewpoint = e.getVenue().getViewpoints().get(1).getId();
        platform.moveTo(ra.session.getToken(), secondViewpoint);

        clock.advance(Duration.ofMinutes(10).plusSeconds(42));
        HallState playing = platform.state(ra.session.getToken(), 0);
        assertEquals(PlaybackPhase.PLAYING, playing.phase);
        assertEquals(42_000, playing.position.toMillis());
        assertEquals(Optional.of(Duration.ofSeconds(42)), platform.sync(ra.session.getToken(), Duration.ofSeconds(30)));
        assertEquals(Optional.empty(), platform.sync(ra.session.getToken(), Duration.ofMillis(41_000)));

        platform.leave(ra.session.getToken());
        assertFalse(platform.state(ra.session.getToken(), 0).open);
        assertEquals(1, platform.report(e.getEvent().getId()).totalViewers);

        assertEquals("USED", scalar("SELECT state FROM ticket WHERE ticket_code = '" + a.getCode() + "'"));
        assertEquals("2", scalar("SELECT COUNT(*) FROM ticket_transition WHERE ticket_code = '" + a.getCode() + "'"));
        assertEquals("1", scalar("SELECT viewer_count FROM hall_instance WHERE event_id = '" + e.getEvent().getId() + "'"));
        assertEquals(String.valueOf(secondViewpoint), scalar("SELECT viewpoint_id FROM hall_session WHERE session_id = "
                + ra.session.getDbId()));
        assertTrue(scalar("SELECT ended_at IS NOT NULL FROM hall_session WHERE session_id = "
                + ra.session.getDbId()).startsWith("t"));
    }

    /** С1а. Зритель, вошедший позже, не получает реакций, отправленных до его входа. */
    @Test
    public void s01aLateViewerDoesNotReplayOldReactions() {
        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        Ticket a = paidTicket(e, "anna@example.org");
        Ticket b = paidTicket(e, "boris@example.org");
        EnterResult ra = platform.enter(e.getEvent().getId(), a.getCode(), "anna@example.org");
        for (int i = 0; i < 5; i++) {
            platform.react(ra.session.getToken(), "APPLAUSE");
        }
        EnterResult rb = platform.enter(e.getEvent().getId(), b.getCode(), "boris@example.org");
        assertEquals(0, platform.state(rb.session.getToken(), 0).reactions.size());
        platform.react(ra.session.getToken(), "LIGHTSTICK");
        assertEquals(1, platform.state(rb.session.getToken(), 0).reactions.size());
    }

    /** С2. Билет на другое мероприятие не даёт входа и не меняется. */
    @Test
    public void s02TicketForAnotherEventIsRefused() {
        EventListing e1 = eventIn(Duration.ofMinutes(10), 50);
        EventListing e2 = eventIn(Duration.ofMinutes(15), 50);
        Ticket t = paidTicket(e1, "anna@example.org");
        EnterResult r = platform.enter(e2.getEvent().getId(), t.getCode(), "anna@example.org");
        assertEquals(AdmissionResult.WRONG_EVENT, r.result);
        assertNull(r.session);
        assertEquals(TicketState.PAID, t.getState());
        assertEquals(0, platform.report(e2.getEvent().getId()).totalViewers);
    }

    /** С3. Неоплаченная бронь не даёт входа и снимается через 15 минут; оплата после этого отклоняется. */
    @Test
    public void s03UnpaidReservationIsRefusedAndExpires() {
        EventListing e = eventIn(Duration.ofMinutes(25), 50);
        Ticket t = platform.reserve(e.getEvent().getId(), "anna@example.org");
        assertEquals(AdmissionResult.NOT_VALID, platform.enter(e.getEvent().getId(), t.getCode(), "anna@example.org").result);
        clock.advance(Duration.ofMinutes(14));
        assertEquals(0, platform.housekeeping().expiredReservations);
        clock.advance(Duration.ofMinutes(1));
        assertEquals(1, platform.housekeeping().expiredReservations);
        assertEquals(TicketState.CANCELLED, t.getState());
        try {
            platform.confirmPayment(t.getCode());
            fail("Оплата снятой брони должна быть отклонена");
        } catch (SaleException expected) {
            assertTrue(expected.getMessage().contains("Отменён"));
        }
        assertEquals(1, (int) platform.report(e.getEvent().getId()).ticketsByState.get(TicketState.CANCELLED));
    }

    /** С3а. Оплата пришла после истечения брони, но раньше обслуживания по таймеру: бронь снимается и в базе. */
    @Test
    public void s03aLatePaymentCancelsReservationInDatabase() throws SQLException {
        EventListing e = eventIn(Duration.ofMinutes(25), 50);
        Ticket t = platform.reserve(e.getEvent().getId(), "anna@example.org");
        clock.advance(Duration.ofMinutes(16));
        try {
            platform.confirmPayment(t.getCode());
            fail("Оплата просроченной брони должна быть отклонена");
        } catch (SaleException expected) {
            assertEquals("бронь истекла", expected.getMessage());
        }
        assertEquals("CANCELLED", scalar("SELECT state FROM ticket WHERE ticket_code = '" + t.getCode() + "'"));
        assertEquals("бронь истекла без оплаты", scalar("SELECT reason FROM ticket_transition WHERE ticket_code = '"
                + t.getCode() + "'"));
    }

    /** С4. Возврат по сроку до начала: 50 % за 7 суток, отказ за 2 суток; каждая заявка записана в базе. */
    @Test
    public void s04RefundsFollowTheStatuteAndAreJournaled() throws SQLException {
        EventListing e = eventIn(Duration.ofDays(9), 50);
        Ticket t1 = paidTicket(e, "anna@example.org");
        Ticket t2 = paidTicket(e, "boris@example.org");

        RefundRequest notBuyer = platform.requestRefund(t1.getCode(), "boris@example.org");
        assertFalse(notBuyer.isApproved());

        clock.advance(Duration.ofDays(2));          // до начала 7 суток
        RefundRequest half = platform.requestRefund(t1.getCode(), "anna@example.org");
        assertTrue(half.isApproved());
        assertEquals(50, half.getPercent());
        assertEquals(75_000, half.getAmountKop());
        assertEquals(TicketState.REFUNDED, t1.getState());

        clock.advance(Duration.ofDays(5));          // до начала 2 суток
        RefundRequest late = platform.requestRefund(t2.getCode(), "boris@example.org");
        assertFalse(late.isApproved());
        assertEquals(TicketState.PAID, t2.getState());

        assertEquals("3", scalar("SELECT COUNT(*) FROM refund_request"));
        assertEquals("1", scalar("SELECT COUNT(*) FROM refund_request WHERE approved"));
        assertEquals("75000", scalar("SELECT SUM(amount_kop) FROM refund_request"));
        assertEquals(75_000, platform.report(e.getEvent().getId()).refundedKop);
    }

    /** С5. Отмена мероприятия: зритель в зале отключается, билеты аннулируются, брони снимаются. */
    @Test
    public void s05CancellationAnnulsTicketsAndClosesSessions() throws SQLException {
        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        Ticket inHall = paidTicket(e, "anna@example.org");
        Ticket paid = paidTicket(e, "boris@example.org");
        Ticket reserved = platform.reserve(e.getEvent().getId(), "vera@example.org");
        EnterResult r = platform.enter(e.getEvent().getId(), inHall.getCode(), "anna@example.org");

        ConcertPlatform.CancelResult res = platform.cancelEvent(e.getEvent().getId());
        assertEquals(2, res.annulled);
        assertEquals(2 * PRICE, res.refundKop);
        assertEquals(1, res.closedSessions);
        assertEquals(TicketState.ANNULLED, inHall.getState());
        assertEquals(TicketState.ANNULLED, paid.getState());
        assertEquals(TicketState.CANCELLED, reserved.getState());

        HallState s = platform.state(r.session.getToken(), 0);
        assertFalse(s.open);
        assertEquals("мероприятие отменено организатором", s.closedReason);
        assertEquals(0, platform.report(e.getEvent().getId()).totalViewers);
        assertEquals("0", scalar("SELECT COUNT(*) FROM hall_session WHERE ended_at IS NULL"));
        assertEquals("0", scalar("SELECT viewer_count FROM hall_instance"));
        assertEquals("t", scalar("SELECT cancelled FROM event WHERE event_id = '" + e.getEvent().getId() + "'"));
        assertEquals("2", scalar("SELECT COUNT(*) FROM refund_request WHERE basis = 'EVENT_CANCELLATION'"
                + " AND organizer_id IS NOT NULL AND percent = 100"));
        assertEquals(AdmissionResult.EVENT_CANCELLED,
                platform.enter(e.getEvent().getId(), paid.getCode(), "boris@example.org").result);
        try {
            platform.reserve(e.getEvent().getId(), "gleb@example.org");
            fail("Продажа на отменённое мероприятие должна быть запрещена");
        } catch (SaleException expected) {
            assertEquals("мероприятие отменено", expected.getMessage());
        }
    }

    /** С6. Повторный вход того же зрителя закрывает прежний сеанс; чужой зритель по билету не входит. */
    @Test
    public void s06ReentryReplacesSessionAndOtherViewerIsRefused() throws SQLException {
        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        Ticket t = paidTicket(e, "anna@example.org");
        EnterResult first = platform.enter(e.getEvent().getId(), t.getCode(), "anna@example.org");
        assertEquals(AdmissionResult.OTHER_VIEWER,
                platform.enter(e.getEvent().getId(), t.getCode(), "boris@example.org").result);
        EnterResult second = platform.enter(e.getEvent().getId(), t.getCode(), "Anna@Example.org");
        assertEquals(AdmissionResult.READMITTED, second.result);
        assertFalse(platform.state(first.session.getToken(), 0).open);
        assertEquals(1, platform.report(e.getEvent().getId()).totalViewers);
        assertEquals("1", scalar("SELECT COUNT(*) FROM hall_session WHERE ended_at IS NULL"));
    }

    /** С7. Клиент перестал опрашивать сервер — сеанс закрывается, место освобождается, вход снова возможен. */
    @Test
    public void s07LostConnectionClosesSession() {
        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        Ticket t = paidTicket(e, "anna@example.org");
        EnterResult r = platform.enter(e.getEvent().getId(), t.getCode(), "anna@example.org");
        clock.advance(Duration.ofSeconds(15));
        platform.state(r.session.getToken(), 0);
        clock.advance(Duration.ofSeconds(20));
        assertEquals(0, platform.housekeeping().droppedSessions);
        clock.advance(Duration.ofSeconds(1));
        assertEquals(1, platform.housekeeping().droppedSessions);
        assertEquals("связь со зрителем потеряна", platform.state(r.session.getToken(), 0).closedReason);
        assertEquals(AdmissionResult.READMITTED,
                platform.enter(e.getEvent().getId(), t.getCode(), "anna@example.org").result);
    }

    /** С8. После перезапуска сервера состояния билетов и журнал восстанавливаются из базы. */
    @Test
    public void s08StateSurvivesServerRestart() throws SQLException {
        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        Ticket used = paidTicket(e, "anna@example.org");
        Ticket refunded = paidTicket(e, "boris@example.org");
        platform.enter(e.getEvent().getId(), used.getCode(), "anna@example.org");
        RefundRequest r = platform.requestRefund(refunded.getCode(), "boris@example.org");
        assertFalse("за 10 минут до начала возврат не положен", r.isApproved());

        ConcertPlatform restarted = new ConcertPlatform(new Store(c), clock);
        assertEquals(TicketState.USED, restarted.ticket(used.getCode()).ticket.getState());
        assertEquals(2, restarted.ticket(used.getCode()).ticket.getHistory().size());
        assertEquals("0", scalar("SELECT COUNT(*) FROM hall_session WHERE ended_at IS NULL"));
        assertEquals(1, restarted.report(e.getEvent().getId()).refunds.size());
        assertEquals(AdmissionResult.READMITTED,
                restarted.enter(e.getEvent().getId(), used.getCode(), "anna@example.org").result);
        assertEquals(AdmissionResult.OTHER_VIEWER,
                restarted.enter(e.getEvent().getId(), used.getCode(), "boris@example.org").result);
    }

    /** С9. Нагрузочный сценарий: 120 зрителей при вместимости 50 распределяются по трём экземплярам. */
    @Test
    public void s09HundredTwentyViewersFillThreeInstances() {
        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        List<EnterResult> entered = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            String email = "viewer" + i + "@example.org";
            entered.add(platform.enter(e.getEvent().getId(), paidTicket(e, email).getCode(), email));
        }
        ConcertPlatform.EventReport rep = platform.report(e.getEvent().getId());
        assertEquals(120, rep.totalViewers);
        assertEquals(3, rep.instances.size());
        assertEquals(50, rep.instances.get(0)[1]);
        assertEquals(50, rep.instances.get(1)[1]);
        assertEquals(20, rep.instances.get(2)[1]);
        HallState s = platform.state(entered.get(119).session.getToken(), 0);
        assertEquals(3, s.instanceNumber);
        assertEquals(20, s.participants.size());
        assertEquals(120, s.totalViewers);

        for (int i = 0; i < 10; i++) {
            platform.leave(entered.get(i).session.getToken());   // освобождаются места в экземпляре 1
        }
        String email = "late@example.org";
        EnterResult late = platform.enter(e.getEvent().getId(), paidTicket(e, email).getCode(), email);
        assertEquals("опоздавший попадает в самый заполненный экземпляр со свободным местом",
                1, late.session.instanceNumber());
        Map<Integer, Integer> open = platform.openSessionsInDb(e.getEvent().getId());
        List<int[]> inst = platform.report(e.getEvent().getId()).instances;
        for (int[] i : inst) {
            assertEquals("счётчик экземпляра " + i[0] + " совпадает с открытыми сеансами в базе",
                    (int) open.get(i[0]), i[1]);
        }
    }

    /** С10. Стоп-лист: заблокированный зритель не входит даже с оплаченным билетом. */
    @Test
    public void s10BlockedViewerIsRefused() {
        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        Ticket t = paidTicket(e, "anna@example.org");
        platform.blockViewer("anna@example.org");
        assertEquals(AdmissionResult.BLOCKED, platform.enter(e.getEvent().getId(), t.getCode(), "anna@example.org").result);
        assertEquals(TicketState.PAID, t.getState());
    }

    /** С11. Некорректные данные отклоняются, база при этом не меняется. */
    @Test
    public void s11InvalidInputIsRejectedWithoutChanges() throws SQLException {
        expectRejected(() -> platform.createEvent(1, "X", T0, Duration.ofSeconds(-1), 50, 100, "/m.mp4"));
        expectRejected(() -> platform.createEvent(1, "X", T0, Duration.ofSeconds(10), 0, 100, "/m.mp4"));
        expectRejected(() -> platform.createEvent(1, "X", T0, Duration.ofSeconds(10), 50, -5, "/m.mp4"));
        expectRejected(() -> platform.createEvent(1, " ", T0, Duration.ofSeconds(10), 50, 100, "/m.mp4"));
        expectRejected(() -> platform.createEvent(99, "X", T0, Duration.ofSeconds(10), 50, 100, "/m.mp4"));
        assertEquals("0", scalar("SELECT COUNT(*) FROM event"));

        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        expectRejected(() -> platform.reserve(e.getEvent().getId(), "не-почта"));
        expectRejected(() -> platform.reserve("E404", "anna@example.org"));
        expectRejected(() -> platform.confirmPayment("T-NOPE"));
        expectRejected(() -> platform.react("нет-такого-сеанса", "APPLAUSE"));
        Ticket t = paidTicket(e, "anna@example.org");
        EnterResult r = platform.enter(e.getEvent().getId(), t.getCode(), "anna@example.org");
        expectRejected(() -> platform.react(r.session.getToken(), "BOO"));
        expectRejected(() -> platform.moveTo(r.session.getToken(), 999));
        expectRejected(() -> platform.confirmPayment(t.getCode()));      // повторная оплата
        assertEquals(AdmissionResult.NOT_FOUND,
                platform.enter(e.getEvent().getId(), "T-NOPE", "anna@example.org").result);
        assertEquals("1", scalar("SELECT COUNT(*) FROM ticket"));
    }

    /** С12. Площадка по шаблону получает те же точки обзора, что и шаблон. */
    @Test
    public void s12VenueFromTemplateCopiesViewpoints() {
        long organizer = platform.venue(1).getOrganizerId();
        assertEquals(3, platform.createVenue(organizer, "Малый зал", 1).getViewpoints().size());
        assertEquals(2, platform.venues().size());
    }

    /** С13. Мероприятие в прошлом и данные сверх размеров полей отклоняются с понятной причиной. */
    @Test
    public void s13PastEventAndOversizedFieldsAreRejected() throws SQLException {
        String longTitle = "А".repeat(201);
        String longEmail = "a".repeat(250) + "@example.org";
        expectMessage("мероприятие уже завершилось",
                () -> platform.createEvent(1, "Прошлое", T0.minusSeconds(3600), Duration.ofSeconds(60), 50, 100, "/m.mp4"));
        expectMessage("не длиннее 200",
                () -> platform.createEvent(1, longTitle, T0.plusSeconds(600), Duration.ofSeconds(60), 50, 100, "/m.mp4"));
        expectMessage("не больше 24",
                () -> platform.createEvent(1, "X", T0.plusSeconds(600), Duration.ofSeconds(3_000_000_000L), 50, 100, "/m.mp4"));
        EventListing e = eventIn(Duration.ofMinutes(10), 50);
        expectMessage("некорректный email", () -> platform.reserve(e.getEvent().getId(), longEmail));
        assertEquals("1", scalar("SELECT COUNT(*) FROM event"));
    }

    private void expectMessage(String part, Runnable r) {
        try {
            r.run();
            fail("Операция должна быть отклонена");
        } catch (BusinessException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains(part));
        }
    }

    private void expectRejected(Runnable r) {
        try {
            r.run();
            fail("Операция должна быть отклонена");
        } catch (BusinessException | SaleException | IllegalArgumentException expected) {
            // ожидаемый отказ
        }
    }

    private String scalar(String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            rs.next();
            return rs.getString(1);
        }
    }
}
