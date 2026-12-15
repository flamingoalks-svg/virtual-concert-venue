package ru.mirea.vcv.app.db;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import ru.mirea.vcv.oop.event.Event;
import ru.mirea.vcv.oop.ticket.Ticket;
import ru.mirea.vcv.oop.ticket.TicketRepository;

/**
 * Хранилище билетов в PostgreSQL — второй вариант интерфейса {@link TicketRepository},
 * предусмотренный в главе 3. Службы допуска, возвратов и продажи работают с ним
 * без изменений.
 *
 * <p>Каждый билет загружается из базы один раз и дальше хранится в карте объектов
 * (identity map): так у одного кода билета в памяти всегда один объект, и правила
 * допуска видят признак открытого сеанса. При сохранении записывается текущее
 * состояние и только новые переходы истории.</p>
 */
public class JdbcTicketRepository implements TicketRepository {

    private final Store store;
    private final Map<String, Event> events;
    private final Map<String, Ticket> loaded = new HashMap<>();
    private final Map<String, Integer> savedHistory = new HashMap<>();

    /** @param events мероприятия по идентификатору; нужны, чтобы связать билет с объектом мероприятия */
    public JdbcTicketRepository(Store store, Map<String, Event> events) {
        this.store = store;
        this.events = events;
    }

    @Override
    public void save(Ticket ticket) {
        store.upsertTicket(ticket);
        int saved = savedHistory.getOrDefault(ticket.getCode(), 0);
        store.insertTransitions(ticket, saved);
        savedHistory.put(ticket.getCode(), ticket.getHistory().size());
        loaded.put(ticket.getCode(), ticket);
    }

    @Override
    public Optional<Ticket> findByCode(String code) {
        Ticket t = loaded.get(code);
        if (t != null) {
            return Optional.of(t);
        }
        Optional<Ticket> fromDb = store.loadTicket(code, events);
        fromDb.ifPresent(x -> {
            loaded.put(code, x);
            savedHistory.put(code, x.getHistory().size());
        });
        return fromDb;
    }

    @Override
    public List<Ticket> findByEvent(Event event) {
        List<Ticket> result = new ArrayList<>();
        for (String code : store.ticketCodes(event.getId())) {
            findByCode(code).ifPresent(result::add);
        }
        return result;
    }

    /** Сброс карты объектов после отката транзакции: объекты в памяти могли разойтись с базой. */
    public void forgetAll() {
        loaded.clear();
        savedHistory.clear();
    }
}
