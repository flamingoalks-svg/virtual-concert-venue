package ru.mirea.vcv.app;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import ru.mirea.vcv.app.db.JdbcTicketRepository;
import ru.mirea.vcv.app.db.Store;
import ru.mirea.vcv.app.model.EventListing;
import ru.mirea.vcv.app.model.Venue;
import ru.mirea.vcv.oop.admission.AdmissionResult;
import ru.mirea.vcv.oop.admission.AdmissionRules;
import ru.mirea.vcv.oop.admission.AdmissionService;
import ru.mirea.vcv.oop.admission.BlockedViewerRule;
import ru.mirea.vcv.oop.event.Event;
import ru.mirea.vcv.oop.hall.Entry;
import ru.mirea.vcv.oop.hall.HallEntrance;
import ru.mirea.vcv.oop.hall.HallInstance;
import ru.mirea.vcv.oop.hall.Session;
import ru.mirea.vcv.oop.playback.DriftCorrector;
import ru.mirea.vcv.oop.playback.PlaybackSchedule;
import ru.mirea.vcv.oop.refund.RefundRequest;
import ru.mirea.vcv.oop.refund.RefundService;
import ru.mirea.vcv.oop.sale.SaleException;
import ru.mirea.vcv.oop.sale.SalesService;
import ru.mirea.vcv.oop.ticket.Ticket;

/**
 * Платформа виртуальной концертной площадки — прикладной слой между HTTP-интерфейсом
 * и объектами предметной области из главы 3. Службы допуска, возвратов, продажи
 * и объекты зала используются без изменений; платформа добавляет к ним
 * хранение в PostgreSQL, сеансы клиентов, реакции и обслуживание по таймеру.
 *
 * <p>Каждая операция выполняется под общей блокировкой и в одной транзакции: при
 * ошибке базы данных изменения откатываются целиком. Для учебного масштаба
 * (одно мероприятие, сотни зрителей) этого достаточно.</p>
 */
public class ConcertPlatform {

    /** Наибольшая длительность записи; ограничение также защищает поле duration_sec базы данных. */
    public static final Duration MAX_DURATION = Duration.ofHours(24);

    /** Если клиент не опрашивает сервер дольше этого времени, связь считается потерянной. */
    public static final Duration CLIENT_TIMEOUT = Duration.ofSeconds(20);
    /** Сколько последних реакций хранится для каждого экземпляра зала. */
    static final int REACTIONS_KEPT = 200;

    private final Store store;
    private final Clock clock;
    private final Map<String, Event> events = new LinkedHashMap<>();
    private final Map<String, EventRuntime> runtimes = new LinkedHashMap<>();
    private final JdbcTicketRepository tickets;
    private final AdmissionService admission;
    private final BlockedViewerRule stopList = new BlockedViewerRule();
    private final RefundService refunds = RefundService.statutory();
    private final SalesService sales;
    private final Map<String, LiveSession> sessions = new HashMap<>();
    private int journalSaved;

    public ConcertPlatform(Store store, Clock clock) {
        this.store = store;
        this.clock = clock;
        this.tickets = new JdbcTicketRepository(store, events);
        this.admission = new AdmissionService(tickets, AdmissionRules.standard());
        this.admission.addRule(stopList);
        this.sales = new SalesService(tickets);
        tx(() -> {
            for (EventListing l : store.loadEvents()) {
                register(l);
            }
            store.closeStaleSessions(clock.instant());
            return null;
        });
    }

    // ---------- площадки и мероприятия (организатор) ----------

    public synchronized List<Venue> venues() {
        return tx(store::listVenues);
    }

    public synchronized Venue venue(long id) {
        return tx(() -> store.findVenue(id).orElseThrow(() -> new NotFoundException("площадка " + id)));
    }

    public synchronized Venue createVenue(long organizerId, String title, long templateVenueId) {
        requireText(title, "название площадки");
        requireLength(title, 200, "название площадки");
        return tx(() -> {
            venueOrThrow(templateVenueId);
            long id = store.createVenueFromTemplate(organizerId, title.trim(), templateVenueId);
            return venueOrThrow(id);
        });
    }

    public synchronized EventListing createEvent(long venueId, String title, Instant start, Duration duration,
                                                 int instanceCapacity, long priceKop, String recordingUrl) {
        return createEvent(venueId, title, start, duration, instanceCapacity, priceKop, recordingUrl, null);
    }

    public synchronized EventListing createEvent(long venueId, String title, Instant start, Duration duration,
                                                 int instanceCapacity, long priceKop, String recordingUrl,
                                                 String audioUrl) {
        requireText(title, "название мероприятия");
        requireText(recordingUrl, "ссылка на запись");
        requireLength(title, 200, "название мероприятия");
        requireLength(recordingUrl, 500, "ссылка на запись");
        String audio = audioUrl == null || audioUrl.trim().isEmpty() ? null : audioUrl.trim();
        if (audio != null) {
            requireLength(audio, 500, "ссылка на звуковую дорожку");
        }
        if (duration.compareTo(MAX_DURATION) > 0) {
            throw new BusinessException("длительность записи должна быть не больше 24 ч");
        }
        if (!start.plus(duration).isAfter(clock.instant())) {
            throw new BusinessException("мероприятие уже завершилось к моменту создания: проверьте дату начала");
        }
        return tx(() -> {
            Venue v = venueOrThrow(venueId);
            Event e = new Event(store.nextEventId(), title.trim(), start, duration, instanceCapacity);
            EventListing l = new EventListing(e, v, priceKop, recordingUrl.trim(), audio);
            store.insertEvent(l);
            register(l);
            return l;
        });
    }

    /**
     * Организатор заменяет запись выступления ({@code kind = video}) или её звуковую дорожку
     * ({@code kind = audio}) файлом, загруженным в кабинете. После начала показа зрители уже
     * смотрят запись, поэтому замена запрещена; отменённое мероприятие тоже не меняется.
     */
    public synchronized EventListing attachMedia(String eventId, String kind, String url) {
        EventRuntime rt = runtime(eventId);
        EventListing l = rt.listing;
        Event e = l.getEvent();
        requireText(url, "ссылка на файл");
        requireLength(url, 500, "ссылка на файл");
        if (e.isCancelled()) {
            throw new BusinessException("мероприятие отменено: запись не меняется");
        }
        if (!clock.instant().isBefore(e.getStart())) {
            throw new BusinessException("показ уже начался: запись и звук можно заменить только до начала");
        }
        String video = l.getRecordingUrl();
        String audio = l.getAudioUrl();
        if ("video".equals(kind)) {
            video = url.trim();
            audio = null; // у новой записи своя дорожка: прежняя к ней не относится
        } else if ("audio".equals(kind)) {
            audio = url.trim();
        } else {
            throw new BusinessException("вид файла: video или audio");
        }
        String v = video, a = audio;
        return tx(() -> {
            store.updateMedia(eventId, v, a);
            EventListing.replaceMedia(l, v, a);
            return l;
        });
    }

    public synchronized List<EventListing> listEvents() {
        List<EventListing> list = new ArrayList<>();
        for (EventRuntime rt : runtimes.values()) {
            list.add(rt.listing);
        }
        return list;
    }

    public synchronized EventReport report(String eventId) {
        EventRuntime rt = runtime(eventId);
        return tx(() -> {
            List<Store.RefundRow> rows = store.refunds(eventId);
            long refunded = 0;
            for (Store.RefundRow r : rows) {
                refunded += r.amountKop;
            }
            return new EventReport(rt.listing, store.ticketCountsByState(eventId), occupancy(rt),
                    rt.entrance.getHall().totalViewers(), rows, refunded);
        });
    }

    /** Отмена мероприятия организатором (операция А2). */
    public synchronized CancelResult cancelEvent(String eventId) {
        EventRuntime rt = runtime(eventId);
        if (rt.listing.getEvent().isCancelled()) {
            throw new BusinessException("мероприятие уже отменено");
        }
        return tx(() -> {
            Instant now = clock.instant();
            int before = journalSaved;
            long total = refunds.cancelEvent(rt.listing.getEvent(), tickets, now);
            store.markCancelled(eventId);
            for (Ticket t : tickets.findByEvent(rt.listing.getEvent())) {
                tickets.save(t);
            }
            int annulled = refunds.getJournal().size() - before;
            saveJournal();
            int closed = persistClosedSessions(rt, now, "мероприятие отменено организатором");
            return new CancelResult(annulled, total, closed);
        });
    }

    /** Стоп-лист: запрет входа зрителю, нарушившему правила (правило из подраздела 3.3). */
    public synchronized void blockViewer(String email) {
        requireText(email, "email");
        long id = tx(() -> store.findOrCreateViewer(email));
        stopList.block(String.valueOf(id));
    }

    // ---------- продажа и возврат (зритель) ----------

    public synchronized Ticket reserve(String eventId, String email) {
        requireEmail(email);
        EventRuntime rt = runtime(eventId);
        return tx(() -> {
            long buyer = store.findOrCreateViewer(email);
            return sales.reserve(rt.listing.getEvent(), String.valueOf(buyer), rt.listing.getPriceKop(),
                    clock.instant());
        });
    }

    /** Подтверждение оплаты. В учебной версии его отправляет тестовая заглушка платёжного сервиса. */
    public synchronized Ticket confirmPayment(String code) {
        return tx(() -> {
            Ticket t = ticketOrThrow(code);
            sales.confirmPayment(t, clock.instant());
            return t;
        });
    }

    public synchronized TicketView ticket(String code) {
        return tx(() -> {
            Ticket t = ticketOrThrow(code);
            return new TicketView(t, store.viewerEmail(Long.parseLong(t.getBuyerId())).orElse(""),
                    t.getReservedAt() == null ? null : t.getReservedAt().plus(SalesService.RESERVATION_HOLD));
        });
    }

    /** Билеты, купленные на почту зрителя: для личного кабинета. */
    public synchronized List<TicketView> ticketsOf(String email) {
        requireEmail(email);
        List<String> codes = tx(() -> store.ticketCodesOfBuyer(email));
        List<TicketView> list = new ArrayList<>();
        for (String code : codes) {
            list.add(ticket(code));
        }
        return list;
    }

    /** Заявка зрителя на возврат (операция А2). Сохраняется и удовлетворённая, и отклонённая заявка. */
    public synchronized RefundRequest requestRefund(String code, String email) {
        requireEmail(email);
        return tx(() -> {
            Ticket t = ticketOrThrow(code);
            long requester = store.findOrCreateViewer(email);
            RefundRequest r = refunds.requestRefund(t, String.valueOf(requester), clock.instant());
            tickets.save(t);
            saveJournal();
            return r;
        });
    }

    // ---------- зал (клиент) ----------

    /**
     * Вход в зал (операции А1 и А3). Если по билету уже открыт сеанс того же зрителя,
     * например после перезагрузки страницы, старый сеанс закрывается и вход повторяется:
     * одновременно по билету по-прежнему открыт только один сеанс.
     */
    public synchronized EnterResult enter(String eventId, String rawCode, String email) {
        requireEmail(email);
        requireText(rawCode, "код билета");
        String code = rawCode.trim().toUpperCase();
        EventRuntime rt = runtime(eventId);
        return tx(() -> {
            Instant now = clock.instant();
            String viewer = String.valueOf(store.findOrCreateViewer(email));
            Entry entry = rt.entrance.enter(code, viewer, now);
            if (entry.getResult() == AdmissionResult.SESSION_ACTIVE) {
                LiveSession old = openSessionOf(code);
                if (old != null && viewer.equals(old.session.getTicket().getViewerId())) {
                    closeLive(old, now, "выполнен вход с другого устройства");
                    entry = rt.entrance.enter(code, viewer, now);
                }
            }
            if (!entry.getResult().isAdmitted()) {
                return EnterResult.refused(entry.getResult());
            }
            Session s = entry.getSession().get();
            tickets.save(s.getTicket());
            HallInstance inst = s.getInstance();
            long instanceId = saveInstance(rt, inst);
            long viewpointId = rt.listing.getVenue().firstViewpoint().getId();
            long dbId = store.insertSession(code, instanceId, viewpointId, now);
            LiveSession live = new LiveSession(UUID.randomUUID().toString(), s, dbId, rt, viewpointId, now);
            live.joinedSeq = rt.reactionSeq;
            sessions.put(live.token, live);
            return EnterResult.admitted(entry.getResult(), live);
        });
    }

    public synchronized void leave(String token) {
        LiveSession live = live(token);
        if (live.isOpen()) {
            tx(() -> {
                closeLive(live, clock.instant(), "зритель вышел из зала");
                return null;
            });
        }
    }

    /** Переход в другую точку обзора площадки. */
    public synchronized void moveTo(String token, long viewpointId) {
        LiveSession live = openLive(token);
        if (!live.rt.listing.getVenue().hasViewpoint(viewpointId)) {
            throw new BusinessException("у площадки нет точки обзора " + viewpointId);
        }
        tx(() -> {
            store.updateSessionViewpoint(live.dbId, viewpointId);
            live.viewpointId = viewpointId;
            live.lastSeen = clock.instant();
            return null;
        });
    }

    /** Реакция зрителя. Реакции не хранятся в базе (подраздел 2.3): они нужны только во время показа. */
    public synchronized Reaction react(String token, String type) {
        LiveSession live = openLive(token);
        Reaction.Type t;
        try {
            t = Reaction.Type.valueOf(type);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new BusinessException("неизвестный тип реакции: " + type);
        }
        EventRuntime rt = live.rt;
        Reaction r = new Reaction(++rt.reactionSeq, live.label(), live.viewpointId, t, clock.instant());
        Deque<Reaction> q = rt.reactions.computeIfAbsent(live.instanceNumber(), n -> new ArrayDeque<>());
        q.addLast(r);
        while (q.size() > REACTIONS_KEPT) {
            q.removeFirst();
        }
        live.lastSeen = clock.instant();
        return r;
    }

    /** Состояние зала для клиента; одновременно служит сигналом «клиент на связи». */
    public synchronized HallState state(String token, long sinceSeq) {
        LiveSession live = live(token);
        Instant now = clock.instant();
        EventRuntime rt = live.rt;
        if (live.isOpen()) {
            live.lastSeen = now;
        }
        List<Participant> participants = new ArrayList<>();
        List<Reaction> recent = new ArrayList<>();
        if (live.isOpen()) {
            for (LiveSession other : sessions.values()) {
                if (other.isOpen() && other.rt == rt && other.instanceNumber() == live.instanceNumber()) {
                    participants.add(new Participant(other.label(), other.viewpointId, other == live));
                }
            }
            for (Reaction r : rt.reactions.getOrDefault(live.instanceNumber(), new ArrayDeque<>())) {
                // реакции, отправленные до входа зрителя, ему не показываются
                if (r.seq > Math.max(sinceSeq, live.joinedSeq)) {
                    recent.add(r);
                }
            }
        }
        return new HallState(now, rt.schedule.phaseAt(now), rt.schedule.positionAt(now),
                rt.listing.getEvent().getDuration(), live.instanceNumber(), live.session.getInstance().getViewers(),
                rt.entrance.getHall().totalViewers(), participants, recent, rt.reactionSeq, live.isOpen(),
                live.closedReason);
    }

    /** Проверка синхронности показа (операция А4): позиция для перемотки или пустое значение. */
    public synchronized Optional<Duration> sync(String token, Duration clientPosition) {
        LiveSession live = openLive(token);
        live.lastSeen = clock.instant();
        return live.rt.drift.seekTarget(clientPosition, clock.instant());
    }

    public Instant now() {
        return clock.instant();
    }

    /**
     * Обслуживание по таймеру: снятие просроченных броней и закрытие сеансов клиентов,
     * переставших выходить на связь.
     */
    public synchronized HousekeepingResult housekeeping() {
        return tx(() -> {
            Instant now = clock.instant();
            int expired = 0;
            for (EventRuntime rt : runtimes.values()) {
                if (!rt.listing.getEvent().isCancelled()) {
                    expired += sales.expireReservations(rt.listing.getEvent(), now).size();
                }
            }
            int dropped = 0;
            for (LiveSession s : new ArrayList<>(sessions.values())) {
                if (s.isOpen() && Duration.between(s.lastSeen, now).compareTo(CLIENT_TIMEOUT) > 0) {
                    closeLive(s, now, "связь со зрителем потеряна");
                    dropped++;
                }
            }
            return new HousekeepingResult(expired, dropped);
        });
    }

    /** Сверка счётчиков экземпляров в базе с открытыми сеансами (используется тестами). */
    public synchronized Map<Integer, Integer> openSessionsInDb(String eventId) {
        return tx(() -> store.openSessionsByInstance(eventId));
    }

    // ---------- внутреннее ----------

    private void register(EventListing l) {
        events.put(l.getEvent().getId(), l.getEvent());
        runtimes.put(l.getEvent().getId(), new EventRuntime(l, tickets, admission));
    }

    private EventRuntime runtime(String eventId) {
        EventRuntime rt = runtimes.get(eventId);
        if (rt == null) {
            throw new NotFoundException("мероприятие " + eventId);
        }
        return rt;
    }

    private Venue venueOrThrow(long id) {
        return store.findVenue(id).orElseThrow(() -> new NotFoundException("площадка " + id));
    }

    private Ticket ticketOrThrow(String code) {
        if (code == null || code.isEmpty()) {
            throw new BusinessException("не указан код билета");
        }
        return tickets.findByCode(code.trim().toUpperCase()).orElseThrow(() -> new NotFoundException("билет " + code));
    }

    private LiveSession live(String token) {
        LiveSession s = token == null ? null : sessions.get(token);
        if (s == null) {
            throw new NotFoundException("сеанс");
        }
        return s;
    }

    private LiveSession openLive(String token) {
        LiveSession s = live(token);
        if (!s.isOpen()) {
            throw new BusinessException("сеанс закрыт: " + s.closedReason);
        }
        return s;
    }

    private LiveSession openSessionOf(String code) {
        for (LiveSession s : sessions.values()) {
            if (s.isOpen() && s.session.getTicket().getCode().equals(code)) {
                return s;
            }
        }
        return null;
    }

    private void closeLive(LiveSession s, Instant now, String reason) {
        s.session.close(now);
        s.closedReason = reason;
        store.closeSession(s.dbId, now);
        saveInstance(s.rt, s.session.getInstance());
    }

    /** Сеансы, закрытые объектами предметной области (например, при аннулировании билета). */
    private int persistClosedSessions(EventRuntime rt, Instant now, String reason) {
        int n = 0;
        for (LiveSession s : sessions.values()) {
            if (s.rt == rt && !s.session.isOpen() && s.closedReason == null) {
                s.closedReason = reason;
                store.closeSession(s.dbId, s.session.getEndedAt() != null ? s.session.getEndedAt() : now);
                n++;
            }
        }
        for (HallInstance inst : rt.entrance.getHall().getInstances()) {
            saveInstance(rt, inst);
        }
        return n;
    }

    private long saveInstance(EventRuntime rt, HallInstance inst) {
        long id = store.upsertInstance(rt.listing.getEvent().getId(), inst.getNumber(), inst.getViewers());
        rt.instanceIds.put(inst.getNumber(), id);
        return id;
    }

    private void saveJournal() {
        List<RefundRequest> journal = refunds.getJournal();
        for (int i = journalSaved; i < journal.size(); i++) {
            RefundRequest r = journal.get(i);
            if (RefundService.ORGANIZER.equals(r.getRequesterId())) {
                String eventId = ticketOrThrow(r.getTicketCode()).getEvent().getId();
                store.insertRefund(r, null, runtime(eventId).listing.getVenue().getOrganizerId());
            } else {
                store.insertRefund(r, Long.parseLong(r.getRequesterId()), null);
            }
        }
        journalSaved = journal.size();
    }

    private static List<int[]> occupancy(EventRuntime rt) {
        List<int[]> list = new ArrayList<>();
        for (HallInstance h : rt.entrance.getHall().getInstances()) {
            list.add(new int[]{h.getNumber(), h.getViewers(), h.getCapacity()});
        }
        return list;
    }

    /**
     * Выполнение операции в транзакции. Отказ по правилам предметной области
     * ({@link BusinessException}, {@link SaleException}) фиксирует уже сделанные
     * допустимые изменения, например снятие просроченной брони; любая другая ошибка
     * откатывает транзакцию.
     */
    private <T> T tx(Supplier<T> op) {
        try {
            T result = op.get();
            store.commit();
            return result;
        } catch (BusinessException | SaleException e) {
            store.commit();
            throw e;
        } catch (RuntimeException e) {
            store.rollback();
            tickets.forgetAll();
            journalSaved = refunds.getJournal().size();
            throw e;
        }
    }

    private static void requireText(String s, String what) {
        if (s == null || s.trim().isEmpty()) {
            throw new BusinessException("не указано: " + what);
        }
    }

    /** Длина строк проверяется до записи: иначе база отклонит значение и пользователь получит ошибку сервера. */
    private static void requireLength(String s, int max, String what) {
        if (s.trim().length() > max) {
            throw new BusinessException(what + ": не длиннее " + max + " символов");
        }
    }

    private static void requireEmail(String email) {
        if (email == null || email.trim().length() > 254
                || !email.trim().matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw new BusinessException("некорректный email");
        }
    }

    // ---------- вспомогательные типы ----------

    /** Объекты одного мероприятия, живущие в памяти сервера. */
    static final class EventRuntime {
        final EventListing listing;
        final HallEntrance entrance;
        final PlaybackSchedule schedule;
        final DriftCorrector drift;
        final Map<Integer, Long> instanceIds = new HashMap<>();
        final Map<Integer, Deque<Reaction>> reactions = new HashMap<>();
        long reactionSeq;

        EventRuntime(EventListing listing, JdbcTicketRepository tickets, AdmissionService admission) {
            this.listing = listing;
            this.entrance = new HallEntrance(listing.getEvent(), tickets, admission);
            this.schedule = new PlaybackSchedule(listing.getEvent());
            this.drift = new DriftCorrector(schedule, DriftCorrector.DEFAULT_THRESHOLD);
        }
    }

    /** Сеанс клиента: объект Session предметной области плюс сведения для сетевого обмена. */
    public static final class LiveSession {
        final String token;
        final Session session;
        final long dbId;
        final EventRuntime rt;
        long viewpointId;
        /** Номер последней реакции мероприятия на момент входа. */
        long joinedSeq;
        Instant lastSeen;
        String closedReason;

        LiveSession(String token, Session session, long dbId, EventRuntime rt, long viewpointId, Instant now) {
            this.token = token;
            this.session = session;
            this.dbId = dbId;
            this.rt = rt;
            this.viewpointId = viewpointId;
            this.lastSeen = now;
        }

        public String getToken() {
            return token;
        }

        public long getDbId() {
            return dbId;
        }

        public long getViewpointId() {
            return viewpointId;
        }

        public EventListing getListing() {
            return rt.listing;
        }

        public int instanceNumber() {
            return session.getInstance().getNumber();
        }

        public String label() {
            return "Зритель " + dbId;
        }

        public boolean isOpen() {
            return session.isOpen() && closedReason == null;
        }
    }

    public static final class EnterResult {
        public final AdmissionResult result;
        public final LiveSession session;

        private EnterResult(AdmissionResult result, LiveSession session) {
            this.result = result;
            this.session = session;
        }

        static EnterResult refused(AdmissionResult r) {
            return new EnterResult(r, null);
        }

        static EnterResult admitted(AdmissionResult r, LiveSession s) {
            return new EnterResult(r, s);
        }
    }

    public static final class Participant {
        public final String label;
        public final long viewpointId;
        public final boolean self;

        Participant(String label, long viewpointId, boolean self) {
            this.label = label;
            this.viewpointId = viewpointId;
            this.self = self;
        }
    }

    public static final class Reaction {
        /** Аплодисменты и световой жезл (таблица 1.3). */
        public enum Type { APPLAUSE, LIGHTSTICK }

        public final long seq;
        public final String label;
        public final long viewpointId;
        public final Type type;
        public final Instant at;

        Reaction(long seq, String label, long viewpointId, Type type, Instant at) {
            this.seq = seq;
            this.label = label;
            this.viewpointId = viewpointId;
            this.type = type;
            this.at = at;
        }
    }

    public static final class HallState {
        public final Instant serverTime;
        public final ru.mirea.vcv.oop.playback.PlaybackPhase phase;
        public final Duration position;
        public final Duration duration;
        public final int instanceNumber;
        public final int instanceViewers;
        public final int totalViewers;
        public final List<Participant> participants;
        public final List<Reaction> reactions;
        public final long lastSeq;
        public final boolean open;
        public final String closedReason;

        HallState(Instant serverTime, ru.mirea.vcv.oop.playback.PlaybackPhase phase, Duration position,
                  Duration duration, int instanceNumber, int instanceViewers, int totalViewers,
                  List<Participant> participants, List<Reaction> reactions, long lastSeq, boolean open,
                  String closedReason) {
            this.serverTime = serverTime;
            this.phase = phase;
            this.position = position;
            this.duration = duration;
            this.instanceNumber = instanceNumber;
            this.instanceViewers = instanceViewers;
            this.totalViewers = totalViewers;
            this.participants = participants;
            this.reactions = reactions;
            this.lastSeq = lastSeq;
            this.open = open;
            this.closedReason = closedReason;
        }
    }

    public static final class EventReport {
        public final EventListing listing;
        public final Map<ru.mirea.vcv.oop.ticket.TicketState, Integer> ticketsByState;
        public final List<int[]> instances;
        public final int totalViewers;
        public final List<Store.RefundRow> refunds;
        public final long refundedKop;

        EventReport(EventListing listing, Map<ru.mirea.vcv.oop.ticket.TicketState, Integer> ticketsByState,
                    List<int[]> instances, int totalViewers, List<Store.RefundRow> refunds, long refundedKop) {
            this.listing = listing;
            this.ticketsByState = ticketsByState;
            this.instances = instances;
            this.totalViewers = totalViewers;
            this.refunds = refunds;
            this.refundedKop = refundedKop;
        }
    }

    public static final class CancelResult {
        public final int annulled;
        public final long refundKop;
        public final int closedSessions;

        CancelResult(int annulled, long refundKop, int closedSessions) {
            this.annulled = annulled;
            this.refundKop = refundKop;
            this.closedSessions = closedSessions;
        }
    }

    public static final class TicketView {
        public final Ticket ticket;
        public final String buyerEmail;
        public final Instant reservationExpiresAt;

        TicketView(Ticket ticket, String buyerEmail, Instant reservationExpiresAt) {
            this.ticket = ticket;
            this.buyerEmail = buyerEmail;
            this.reservationExpiresAt = reservationExpiresAt;
        }
    }

    public static final class HousekeepingResult {
        public final int expiredReservations;
        public final int droppedSessions;

        HousekeepingResult(int expiredReservations, int droppedSessions) {
            this.expiredReservations = expiredReservations;
            this.droppedSessions = droppedSessions;
        }
    }

    /** Список открытых сеансов (для тестов). */
    synchronized Collection<LiveSession> liveSessions() {
        return new ArrayList<>(sessions.values());
    }
}
