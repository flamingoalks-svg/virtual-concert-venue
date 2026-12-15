package ru.mirea.vcv.oop.ticket;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import ru.mirea.vcv.oop.event.Event;

/**
 * Билет на мероприятие. Состояние меняется только методами билета, каждый из которых
 * проверяет допустимость перехода по {@link TicketState} и записывает переход
 * в собственную историю билета.
 */
public class Ticket {

    private final String code;
    private final Event event;
    private final String buyerId;
    private final long priceKop;
    private final Instant reservedAt;
    private TicketState state = TicketState.RESERVED;
    private String viewerId;
    private boolean sessionActive;
    private Consumer<Instant> sessionCloser;
    private final List<StateTransition> history = new ArrayList<>();

    public Ticket(String code, Event event, String buyerId, long priceKop) {
        this(code, event, buyerId, priceKop, null);
    }

    /** Билет с отметкой времени брони: по ней снимается неоплаченная бронь. */
    public Ticket(String code, Event event, String buyerId, long priceKop, Instant reservedAt) {
        if (priceKop < 0) {
            throw new IllegalArgumentException("Цена билета не может быть отрицательной");
        }
        this.code = Objects.requireNonNull(code);
        this.event = Objects.requireNonNull(event);
        this.buyerId = Objects.requireNonNull(buyerId);
        this.priceKop = priceKop;
        this.reservedAt = reservedAt;
    }

    /**
     * Восстановление билета из базы данных при запуске сервера. История проверяется
     * по таблице переходов: восстановить билет в состоянии, недостижимом по истории, нельзя.
     */
    public static Ticket restore(String code, Event event, String buyerId, long priceKop, Instant reservedAt,
                                 String viewerId, List<StateTransition> history) {
        Ticket t = new Ticket(code, event, buyerId, priceKop, reservedAt);
        for (StateTransition tr : history) {
            if (tr.getFrom() != t.state || !t.state.canMoveTo(tr.getTo())) {
                throw new IllegalTicketStateException(code, t.state, tr.getTo());
            }
            t.history.add(tr);
            t.state = tr.getTo();
        }
        if (t.state == TicketState.USED && viewerId == null) {
            throw new IllegalArgumentException("Билет " + code + ": погашенный билет без зрителя");
        }
        t.viewerId = viewerId;
        return t;
    }

    public String getCode() {
        return code;
    }

    public Event getEvent() {
        return event;
    }

    public String getBuyerId() {
        return buyerId;
    }

    public long getPriceKop() {
        return priceKop;
    }

    /** Время брони или null, если билет создан без него. */
    public Instant getReservedAt() {
        return reservedAt;
    }

    public TicketState getState() {
        return state;
    }

    public String getViewerId() {
        return viewerId;
    }

    public boolean isSessionActive() {
        return sessionActive;
    }

    public List<StateTransition> getHistory() {
        return Collections.unmodifiableList(history);
    }

    public boolean isFor(Event e) {
        return event.equals(e);
    }

    public boolean isBoughtBy(String personId) {
        return buyerId.equals(personId);
    }

    public void pay(Instant now) {
        moveTo(TicketState.PAID, now, "оплата");
    }

    /** Гашение при первом входе: билет закрепляется за зрителем, открывается сеанс. */
    public void redeem(String viewer, Instant now) {
        moveTo(TicketState.USED, now, "гашение при входе");
        this.viewerId = viewer;
        this.sessionActive = true;
    }

    /** Повторный вход по уже погашенному билету. */
    public void resumeSession() {
        if (state != TicketState.USED || sessionActive) {
            throw new IllegalStateException("Билет " + code + ": повторный вход невозможен");
        }
        sessionActive = true;
    }

    /** После допуска зал привязывает освобождение занятого места к текущему сеансу. */
    public void bindSessionCloser(Consumer<Instant> closer) {
        if (!sessionActive || sessionCloser != null) {
            throw new IllegalStateException("Билет " + code + ": невозможно привязать сеанс");
        }
        sessionCloser = Objects.requireNonNull(closer);
    }

    public void endSession(Instant now) {
        Objects.requireNonNull(now);
        if (sessionCloser != null) {
            sessionCloser.accept(now);
            sessionCloser = null;
        }
        sessionActive = false;
    }

    public void endSession() {
        endSession(Instant.now());
    }

    public void refund(int percent, Instant now) {
        moveTo(TicketState.REFUNDED, now, "возврат по заявке, " + percent + " %");
    }

    public void annul(Instant now) {
        moveTo(TicketState.ANNULLED, now, "отмена мероприятия, 100 %");
        endSession(now);
    }

    public void cancelReservation(Instant now, String reason) {
        moveTo(TicketState.CANCELLED, now, reason);
    }

    private void moveTo(TicketState target, Instant now, String reason) {
        if (!state.canMoveTo(target)) {
            throw new IllegalTicketStateException(code, state, target);
        }
        history.add(new StateTransition(code, state, target, now, reason));
        state = target;
    }
}
