package ru.mirea.vcv.oop.sale;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import ru.mirea.vcv.oop.event.Event;
import ru.mirea.vcv.oop.ticket.Ticket;
import ru.mirea.vcv.oop.ticket.TicketRepository;
import ru.mirea.vcv.oop.ticket.TicketState;

/**
 * Продажа доступа на мероприятие: бронь билета, подтверждение оплаты от платёжного
 * сервиса и снятие неоплаченных броней (таблица 1.4: место удерживается 15 минут).
 * Сам платёж выполняет внешний платёжный сервис (подраздел 2.2), служба получает
 * только подтверждение.
 */
public class SalesService {

    public static final Duration RESERVATION_HOLD = Duration.ofMinutes(15);

    /** Алфавит кода без похожих символов (0/O, 1/I), чтобы код было легко ввести вручную. */
    private static final char[] ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final int CODE_LENGTH = 8;

    private final TicketRepository tickets;
    private final SecureRandom random = new SecureRandom();

    public SalesService(TicketRepository tickets) {
        this.tickets = tickets;
    }

    /** Бронь билета. Код билета случайный: подобрать чужой код перебором практически невозможно. */
    public Ticket reserve(Event event, String buyerId, long priceKop, Instant now) {
        if (event.isCancelled()) {
            throw new SaleException("мероприятие отменено");
        }
        if (event.hasFinished(now)) {
            throw new SaleException("мероприятие завершено");
        }
        String code;
        do {
            code = newCode();
        } while (tickets.findByCode(code).isPresent());
        Ticket t = new Ticket(code, event, buyerId, priceKop, now);
        tickets.save(t);
        return t;
    }

    /** Подтверждение оплаты. Оплата после снятия брони или отмены мероприятия не принимается. */
    public void confirmPayment(Ticket t, Instant now) {
        if (t.getState() != TicketState.RESERVED) {
            throw new SaleException("билет в состоянии «" + t.getState().getTitle() + "», оплата невозможна");
        }
        if (isExpired(t, now)) {
            t.cancelReservation(now, "бронь истекла без оплаты");
            tickets.save(t);
            throw new SaleException("бронь истекла");
        }
        t.pay(now);
        tickets.save(t);
    }

    /** Снятие просроченных броней мероприятия. Сложность O(n) по числу билетов мероприятия. */
    public List<Ticket> expireReservations(Event event, Instant now) {
        List<Ticket> expired = new ArrayList<>();
        for (Ticket t : tickets.findByEvent(event)) {
            if (t.getState() == TicketState.RESERVED && isExpired(t, now)) {
                t.cancelReservation(now, "бронь истекла без оплаты");
                tickets.save(t);
                expired.add(t);
            }
        }
        return expired;
    }

    private static boolean isExpired(Ticket t, Instant now) {
        return t.getReservedAt() != null && !now.isBefore(t.getReservedAt().plus(RESERVATION_HOLD));
    }

    private String newCode() {
        StringBuilder sb = new StringBuilder("T-");
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(ALPHABET[random.nextInt(ALPHABET.length)]);
        }
        return sb.toString();
    }
}
