package ru.mirea.vcv.app.http;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.logging.Level;
import java.util.logging.Logger;
import ru.mirea.vcv.app.BusinessException;
import ru.mirea.vcv.app.ConcertPlatform;
import ru.mirea.vcv.app.ConcertPlatform.EnterResult;
import ru.mirea.vcv.app.ConcertPlatform.EventReport;
import ru.mirea.vcv.app.ConcertPlatform.HallState;
import ru.mirea.vcv.app.ConcertPlatform.Participant;
import ru.mirea.vcv.app.ConcertPlatform.Reaction;
import ru.mirea.vcv.app.ConcertPlatform.TicketView;
import ru.mirea.vcv.app.NotFoundException;
import ru.mirea.vcv.app.auth.Account;
import ru.mirea.vcv.app.auth.AccountService;
import ru.mirea.vcv.app.auth.AuthException;
import ru.mirea.vcv.app.auth.Role;
import ru.mirea.vcv.app.db.Store;
import ru.mirea.vcv.app.db.StoreException;
import ru.mirea.vcv.app.model.EventListing;
import ru.mirea.vcv.app.model.Venue;
import ru.mirea.vcv.app.model.Viewpoint;
import ru.mirea.vcv.oop.event.Event;
import ru.mirea.vcv.oop.refund.RefundRequest;
import ru.mirea.vcv.oop.sale.SaleException;
import ru.mirea.vcv.oop.ticket.Ticket;

/**
 * HTTP-интерфейс платформы. Ответы — JSON; параметры запросов передаются в строке
 * запроса или телом application/x-www-form-urlencoded. Кроме API сервер отдаёт
 * страницы организатора и покупателя, медиафайлы (запись и панорамы) с поддержкой
 * запросов диапазона и, если указан каталог, сборку клиента Unity WebGL.
 *
 * <p>Сайт работает с учётными записями: токен сеанса передаётся в cookie {@value #COOKIE}
 * (HttpOnly, SameSite=Strict). Операции организатора доступны ролям ORGANIZER и OWNER,
 * назначение ролей — только владельцу. Вход в зал по билету (клиент Unity) работает
 * без учётной записи: зритель предъявляет код билета и почту покупателя.
 */
public class ApiServer {

    private static final Logger LOG = Logger.getLogger(ApiServer.class.getName());

    public static final String COOKIE = "vcv_session";

    private final ConcertPlatform platform;
    private final AccountService accounts;
    private final HttpServer server;
    private final ExecutorService pool;
    private final Path mediaDir;
    private final Path clientDir;

    /**
     * @param address адрес прослушивания. По умолчанию сервер слушает только 127.0.0.1:
     *                сайт открывается лишь на этом компьютере
     */
    public ApiServer(ConcertPlatform platform, AccountService accounts, InetSocketAddress address,
                     Path mediaDir, Path clientDir) throws IOException {
        this.platform = platform;
        this.accounts = accounts;
        this.mediaDir = mediaDir;
        this.clientDir = clientDir;
        this.server = HttpServer.create(address, 0);
        this.pool = Executors.newFixedThreadPool(16);
        server.setExecutor(pool);
        server.createContext("/api/", this::handleApi);
        server.createContext("/media/", ex -> serveFile(ex, mediaDir, "/media/"));
        server.createContext("/client/", ex -> serveFile(ex, clientDir, "/client/"));
        server.createContext("/", this::serveWeb);
    }

    public void start() {
        server.start();
    }

    public void stop() {
        server.stop(0);
        pool.shutdownNow();
    }

    public int port() {
        return server.getAddress().getPort();
    }

    // ---------- маршрутизация API ----------

    private void handleApi(HttpExchange ex) throws IOException {
        try {
            if ("OPTIONS".equals(ex.getRequestMethod())) {
                send(ex, 204, null);
                return;
            }
            String[] path = ex.getRequestURI().getPath().substring("/api/".length()).split("/");
            String method = ex.getRequestMethod();
            String token = cookie(ex, COOKIE);
            if ("POST".equals(method) && token != null && !sameOrigin(ex)) {
                throw AuthException.forbidden();
            }
            if ("POST".equals(method) && path.length == 3 && "events".equals(path[0]) && "media".equals(path[2])) {
                // тело запроса — сам файл, а не параметры формы: читается отдельно
                Account user = token == null ? null : accounts.authenticate(token).orElse(null);
                send(ex, 200, upload(ex, path[1], user));
                return;
            }
            Map<String, String> p = params(ex);
            if ("auth".equals(path[0])) {
                send(ex, 200, auth(ex, method, path, p, token));
                return;
            }
            Account user = token == null ? null : accounts.authenticate(token).orElse(null);
            Object body = route(method, path, p, user);
            send(ex, 200, body);
        } catch (AuthException e) {
            send(ex, e.isForbidden() ? 403 : 401, Json.obj("error", e.getMessage()));
        } catch (NotFoundException e) {
            send(ex, 404, Json.obj("error", e.getMessage()));
        } catch (BusinessException | SaleException | IllegalArgumentException | DateTimeParseException e) {
            send(ex, 400, Json.obj("error", e.getMessage()));
        } catch (StoreException e) {
            // 22xxx — недопустимое значение, 23xxx — нарушение ограничения целостности: ошибка в данных запроса
            if (e.sqlState() != null && (e.sqlState().startsWith("22") || e.sqlState().startsWith("23"))) {
                LOG.warning("Данные отклонены базой: " + e.getMessage());
                send(ex, 400, Json.obj("error", "данные не прошли проверку базы данных"));
            } else {
                LOG.log(Level.SEVERE, "Ошибка базы данных " + ex.getRequestURI(), e);
                send(ex, 500, Json.obj("error", "внутренняя ошибка сервера"));
            }
        } catch (MethodNotAllowed e) {
            send(ex, 405, Json.obj("error", "метод не поддерживается"));
        } catch (RuntimeException e) {
            LOG.log(Level.SEVERE, "Ошибка обработки " + ex.getRequestURI(), e);
            send(ex, 500, Json.obj("error", "внутренняя ошибка сервера"));
        }
    }

    // ---------- учётные записи ----------

    private Object auth(HttpExchange ex, String m, String[] path, Map<String, String> p, String token) {
        String action = path.length > 1 ? path[1] : "";
        switch (action) {
            case "me": {
                expect(m, "GET", path.length == 2);
                Account a = token == null ? null : accounts.authenticate(token).orElse(null);
                return Json.obj("user", a == null ? null : accountJson(a));
            }
            case "register": {
                expect(m, "POST", path.length == 2);
                AccountService.Login l = accounts.register(p.get("email"), p.get("name"), p.get("password"));
                setSession(ex, l.token);
                return Json.obj("user", accountJson(l.account));
            }
            case "login": {
                expect(m, "POST", path.length == 2);
                AccountService.Login l = accounts.login(p.get("email"), p.get("password"));
                setSession(ex, l.token);
                return Json.obj("user", accountJson(l.account));
            }
            case "logout":
                expect(m, "POST", path.length == 2);
                accounts.logout(token);
                ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=; Path=/; Max-Age=0; HttpOnly; SameSite=Strict");
                return Json.obj("user", null);
            case "password": {
                expect(m, "POST", path.length == 2);
                Account a = signedIn(token == null ? null : accounts.authenticate(token).orElse(null));
                accounts.changePassword(a, token, p.get("oldPassword"), p.get("newPassword"));
                return Json.obj("changed", true);
            }
            case "profile": {
                expect(m, "POST", path.length == 2);
                Account a = signedIn(token == null ? null : accounts.authenticate(token).orElse(null));
                return Json.obj("user", accountJson(accounts.rename(a, p.get("name"))));
            }
            default:
                throw new NotFoundException("адрес /api/auth/" + action);
        }
    }

    private static void setSession(HttpExchange ex, String token) {
        ex.getResponseHeaders().add("Set-Cookie", COOKIE + "=" + token + "; Path=/; Max-Age="
                + AccountService.SESSION_TTL.getSeconds() + "; HttpOnly; SameSite=Strict");
    }

    private static Account signedIn(Account user) {
        if (user == null) {
            throw AuthException.loginRequired();
        }
        return user;
    }

    private static Account organizer(Account user) {
        if (!signedIn(user).getRole().canOrganize()) {
            throw AuthException.forbidden();
        }
        return user;
    }

    /** Билет может смотреть и оплачивать его покупатель или организатор. */
    private static void ownTicket(Account user, TicketView v) {
        signedIn(user);
        if (!user.getRole().canOrganize() && !user.getEmail().equalsIgnoreCase(v.buyerEmail)) {
            throw AuthException.forbidden();
        }
    }

    private static Map<String, Object> accountJson(Account a) {
        return Json.obj("id", a.getId(), "email", a.getEmail(), "name", a.getName(), "role", a.getRole().name(),
                "roleTitle", a.getRole().getTitle(), "canOrganize", a.getRole().canOrganize(),
                "createdAt", a.getCreatedAt().toString());
    }

    private Object me(String m, String[] path, Account user) {
        signedIn(user);
        expect(m, "GET", path.length == 2 && "tickets".equals(path[1]));
        List<Object> list = new ArrayList<>();
        for (TicketView v : platform.ticketsOf(user.getEmail())) {
            list.add(ticketJson(v));
        }
        return Json.obj("tickets", list);
    }

    private Object admin(String m, String[] path, Map<String, String> p, Account user) {
        if (signedIn(user).getRole() != Role.OWNER) {
            throw AuthException.forbidden();
        }
        if (path.length == 2 && "users".equals(path[1])) {
            expect(m, "GET", true);
            List<Object> list = new ArrayList<>();
            for (Account a : accounts.users()) {
                list.add(accountJson(a));
            }
            return Json.obj("users", list);
        }
        expect(m, "POST", path.length == 4 && "users".equals(path[1]) && "role".equals(path[3]));
        Role role;
        try {
            role = Role.valueOf(req(p, "role"));
        } catch (IllegalArgumentException e) {
            throw new BusinessException("неизвестная роль");
        }
        long id;
        try {
            id = Long.parseLong(path[2]);
        } catch (NumberFormatException e) {
            throw new NotFoundException("пользователь " + path[2]);
        }
        return Json.obj("user", accountJson(accounts.setRole(user, id, role)));
    }

    private Object route(String m, String[] path, Map<String, String> p, Account user) {
        String head = path[0];
        switch (head) {
            case "health":
                return Json.obj("status", "ok", "serverTimeMs", platform.now().toEpochMilli());
            case "time":
                return Json.obj("serverTimeMs", platform.now().toEpochMilli());
            case "venues":
                return venues(m, path, p, user);
            case "events":
                return events(m, path, p, user);
            case "tickets":
                return tickets(m, path, p, user);
            case "payments": {
                expect(m, "POST", path.length == 2 && "confirm".equals(path[1]));
                signedIn(user);
                String code = req(p, "code").toUpperCase();
                ownTicket(user, platform.ticket(code));
                return ticketJson(platform.ticket(platform.confirmPayment(code).getCode()));
            }
            case "me":
                return me(m, path, user);
            case "admin":
                return admin(m, path, p, user);
            case "hall":
                return hall(m, path, p);
            default:
                throw new NotFoundException("адрес /api/" + String.join("/", path));
        }
    }

    private Object venues(String m, String[] path, Map<String, String> p, Account user) {
        if (path.length == 1 && "GET".equals(m)) {
            List<Object> list = new ArrayList<>();
            for (Venue v : platform.venues()) {
                list.add(venueJson(v));
            }
            return Json.obj("venues", list);
        }
        if (path.length == 1 && "POST".equals(m)) {
            organizer(user);
            return venueJson(platform.createVenue(longParam(p, "organizerId"), req(p, "title"),
                    longParam(p, "templateVenueId")));
        }
        expect(m, "GET", path.length == 2);
        return venueJson(platform.venue(Long.parseLong(path[1])));
    }

    private Object events(String m, String[] path, Map<String, String> p, Account user) {
        if (path.length == 1 && "GET".equals(m)) {
            List<Object> list = new ArrayList<>();
            for (EventListing l : platform.listEvents()) {
                list.add(eventJson(l));
            }
            return Json.obj("events", list);
        }
        if (path.length == 1 && "POST".equals(m)) {
            organizer(user);
            Instant start = p.containsKey("startsInSec")
                    ? platform.now().plusSeconds(longParam(p, "startsInSec"))
                    : Instant.parse(req(p, "startsAt"));
            EventListing l = platform.createEvent(longParam(p, "venueId"), req(p, "title"), start,
                    Duration.ofSeconds(longParam(p, "durationSec")), (int) longParam(p, "capacity"),
                    longParam(p, "priceKop"), req(p, "recordingUrl"), p.get("audioUrl"));
            return eventJson(l);
        }
        if (path.length < 2) {
            throw new MethodNotAllowed();
        }
        String id = path[1];
        organizer(user);
        if (path.length == 2) {
            expect(m, "GET", true);
            return reportJson(platform.report(id));
        }
        switch (path[2]) {
            case "cancel": {
                expect(m, "POST", true);
                ConcertPlatform.CancelResult r = platform.cancelEvent(id);
                return Json.obj("annulled", r.annulled, "refundKop", r.refundKop, "closedSessions",
                        r.closedSessions);
            }
            case "block":
                expect(m, "POST", true);
                platform.blockViewer(req(p, "email"));
                return Json.obj("blocked", p.get("email"));
            default:
                throw new NotFoundException("действие " + path[2]);
        }
    }

    // ---------- загрузка записи и звуковой дорожки ----------

    static final long MAX_VIDEO_BYTES = 500L * 1024 * 1024;
    static final long MAX_AUDIO_BYTES = 50L * 1024 * 1024;
    private static final java.util.Set<String> VIDEO_EXT = java.util.Set.of("mp4", "webm");
    private static final java.util.Set<String> AUDIO_EXT = java.util.Set.of("mp3", "ogg", "wav", "m4a");
    private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

    /**
     * Организатор выбирает файл в кабинете, браузер отправляет его телом запроса
     * {@code POST /api/events/{id}/media?kind=video|audio&name=имя_файла}. Файл сохраняется
     * в каталог записей под именем, которое составляет сервер (имя пользователя в путь не
     * попадает), и привязывается к мероприятию в базе.
     */
    private Object upload(HttpExchange ex, String eventId, Account user) throws IOException {
        organizer(user);
        Map<String, String> q = new HashMap<>();
        parseInto(q, ex.getRequestURI().getRawQuery());
        String kind = req(q, "kind");
        String name = req(q, "name").toLowerCase();
        String ext = name.contains(".") ? name.substring(name.lastIndexOf('.') + 1) : "";
        boolean video = "video".equals(kind);
        if (!video && !"audio".equals(kind)) {
            throw new BusinessException("вид файла: video или audio");
        }
        if (!(video ? VIDEO_EXT : AUDIO_EXT).contains(ext)) {
            throw new BusinessException(video ? "запись: файл MP4 или WebM" : "звуковая дорожка: файл MP3, OGG, WAV или M4A");
        }
        if (mediaDir == null) {
            throw new BusinessException("каталог записей не настроен");
        }
        long limit = video ? MAX_VIDEO_BYTES : MAX_AUDIO_BYTES;
        Path dir = mediaDir.resolve("uploads");
        Files.createDirectories(dir);
        byte[] rnd = new byte[4];
        RANDOM.nextBytes(rnd);
        String safeId = eventId.replaceAll("[^A-Za-z0-9]", "");
        String file = safeId + "-" + kind + "-" + String.format("%02x%02x%02x%02x", rnd[0], rnd[1], rnd[2], rnd[3]) + "." + ext;
        Path target = dir.resolve(file);
        Path tmp = Files.createTempFile(dir, "upload-", ".part");
        long total = 0;
        try (InputStream in = ex.getRequestBody(); OutputStream out = Files.newOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > limit) {
                    throw new BusinessException("файл больше " + limit / (1024 * 1024) + " МБ");
                }
                out.write(buf, 0, n);
            }
        } catch (IOException | BusinessException e) {
            Files.deleteIfExists(tmp);
            throw e;
        }
        if (total == 0) {
            Files.deleteIfExists(tmp);
            throw new BusinessException("файл пустой");
        }
        try {
            Files.move(tmp, target);
        } finally {
            Files.deleteIfExists(tmp);
        }
        String oldVideo = null, oldAudio = null;
        for (EventListing e : platform.listEvents()) {
            if (e.getEvent().getId().equals(eventId)) {
                oldVideo = e.getRecordingUrl();
                oldAudio = e.getAudioUrl();
            }
        }
        try {
            EventListing l = platform.attachMedia(eventId, kind, "/media/uploads/" + file);
            // прежние загруженные файлы концерта больше не используются — удаляем их
            removeReplaced(oldVideo, l);
            removeReplaced(oldAudio, l);
            LOG.info("Загружен файл " + file + " (" + total + " байт) для " + eventId);
            Map<String, Object> json = eventJson(l);
            json.put("uploadedBytes", total);
            return json;
        } catch (RuntimeException e) {
            Files.deleteIfExists(target); // мероприятие отклонило файл — в каталоге он не нужен
            throw e;
        }
    }

    private void removeReplaced(String url, EventListing now) {
        if (url == null || !url.startsWith("/media/uploads/")
                || url.equals(now.getRecordingUrl()) || url.equals(now.getAudioUrl())) {
            return;
        }
        try {
            // Удаляем только файл этого концерта, имя которого сформировал сервер.
            String name = url.substring("/media/uploads/".length());
            String eventId = now.getEvent().getId().replaceAll("[^A-Za-z0-9]", "");
            if (!name.matches(java.util.regex.Pattern.quote(eventId)
                    + "-(video|audio)-[0-9a-f]{8}[.](mp4|webm|mp3|ogg|wav|m4a)")) {
                return;
            }
            Files.deleteIfExists(mediaDir.resolve("uploads").resolve(name));
        } catch (IOException e) {
            LOG.warning("Не удалось удалить заменённый файл " + url + ": " + e.getMessage());
        }
    }

    private Object tickets(String m, String[] path, Map<String, String> p, Account user) {
        if (path.length == 1) {
            expect(m, "POST", true);
            // билет оформляется на почту аккаунта: так он появляется в личном кабинете
            Ticket t = platform.reserve(req(p, "eventId"), signedIn(user).getEmail());
            return ticketJson(platform.ticket(t.getCode()));
        }
        signedIn(user);
        String code = path[1].toUpperCase();
        TicketView view = platform.ticket(code);
        ownTicket(user, view);
        if (path.length == 2) {
            expect(m, "GET", true);
            return ticketJson(view);
        }
        expect(m, "POST", "refund".equals(path[2]));
        if (!user.getEmail().equalsIgnoreCase(view.buyerEmail)) {
            throw AuthException.forbidden();
        }
        RefundRequest r = platform.requestRefund(code, user.getEmail());
        return Json.obj("ticketCode", r.getTicketCode(), "approved", r.isApproved(), "percent", r.getPercent(),
                "amountKop", r.getAmountKop(), "decision", r.getDecision());
    }

    private Object hall(String m, String[] path, Map<String, String> p) {
        expect(m, path.length == 2 && "state".equals(path[1]) ? "GET" : m, path.length == 2);
        switch (path[1]) {
            case "enter": {
                expect(m, "POST", true);
                EnterResult r = platform.enter(req(p, "eventId"), req(p, "code"), req(p, "email"));
                if (r.session == null) {
                    return Json.obj("admitted", false, "result", r.result.name(), "message", r.result.getTitle());
                }
                EventListing l = r.session.getListing();
                Event e = l.getEvent();
                return Json.obj("admitted", true, "result", r.result.name(), "message", r.result.getTitle(),
                        "token", r.session.getToken(), "label", r.session.label(),
                        "instanceNumber", r.session.instanceNumber(),
                        "viewpointId", r.session.getViewpointId(),
                        "eventTitle", e.getTitle(), "startMs", e.getStart().toEpochMilli(),
                        "durationMs", e.getDuration().toMillis(), "recordingUrl", l.getRecordingUrl(),
                        "audioUrl", l.getAudioUrl() == null ? "" : l.getAudioUrl(),
                        "serverTimeMs", platform.now().toEpochMilli(),
                        "viewpoints", viewpointsJson(l.getVenue()));
            }
            case "leave":
                expect(m, "POST", true);
                platform.leave(req(p, "token"));
                return Json.obj("left", true);
            case "viewpoint":
                expect(m, "POST", true);
                platform.moveTo(req(p, "token"), longParam(p, "viewpointId"));
                return Json.obj("viewpointId", longParam(p, "viewpointId"));
            case "reaction": {
                expect(m, "POST", true);
                Reaction r = platform.react(req(p, "token"), req(p, "type"));
                return reactionJson(r);
            }
            case "state":
                return stateJson(platform.state(req(p, "token"),
                        p.containsKey("since") ? Long.parseLong(p.get("since")) : 0));
            case "sync": {
                expect(m, "GET", true);
                Optional<Duration> target = platform.sync(req(p, "token"),
                        Duration.ofMillis(longParam(p, "clientPosMs")));
                return Json.obj("seek", target.isPresent(), "targetMs", target.map(Duration::toMillis).orElse(-1L),
                        "serverTimeMs", platform.now().toEpochMilli());
            }
            default:
                throw new NotFoundException("действие " + path[1]);
        }
    }

    // ---------- преобразование в JSON ----------

    private static Map<String, Object> venueJson(Venue v) {
        return Json.obj("id", v.getId(), "organizerId", v.getOrganizerId(), "title", v.getTitle(),
                "viewpoints", viewpointsJson(v));
    }

    private static List<Object> viewpointsJson(Venue v) {
        List<Object> list = new ArrayList<>();
        for (Viewpoint vp : v.getViewpoints()) {
            list.add(Json.obj("id", vp.getId(), "title", vp.getTitle(), "panorama", vp.getPanoramaFile(),
                    "order", vp.getOrder(), "x", vp.getX(), "y", vp.getY(), "z", vp.getZ()));
        }
        return list;
    }

    private static Map<String, Object> eventJson(EventListing l) {
        Event e = l.getEvent();
        return Json.obj("id", e.getId(), "title", e.getTitle(), "venueId", l.getVenue().getId(),
                "venueTitle", l.getVenue().getTitle(), "startsAt", e.getStart().toString(),
                "startMs", e.getStart().toEpochMilli(), "durationSec", e.getDuration().getSeconds(),
                "capacity", e.getInstanceCapacity(), "priceKop", l.getPriceKop(),
                "recordingUrl", l.getRecordingUrl(), "audioUrl", l.getAudioUrl(), "cancelled", e.isCancelled());
    }

    private static Map<String, Object> reportJson(EventReport r) {
        Map<String, Object> counts = new java.util.LinkedHashMap<>();
        r.ticketsByState.forEach((k, v) -> counts.put(k.name(), v));
        List<Object> instances = new ArrayList<>();
        for (int[] i : r.instances) {
            instances.add(Json.obj("number", i[0], "viewers", i[1], "capacity", i[2]));
        }
        List<Object> refunds = new ArrayList<>();
        for (Store.RefundRow row : r.refunds) {
            refunds.add(Json.obj("id", row.id, "ticketCode", row.ticketCode, "requester", row.requester,
                    "requestedAt", row.requestedAt.toString(), "basis", row.basis.name(),
                    "approved", row.approved, "percent", row.percent, "amountKop", row.amountKop,
                    "rejectReason", row.rejectReason));
        }
        return Json.obj("event", eventJson(r.listing), "ticketsByState", counts, "instances", instances,
                "totalViewers", r.totalViewers, "refunds", refunds, "refundedKop", r.refundedKop);
    }

    private static Map<String, Object> ticketJson(TicketView v) {
        Ticket t = v.ticket;
        return Json.obj("code", t.getCode(), "eventId", t.getEvent().getId(), "eventTitle", t.getEvent().getTitle(),
                "state", t.getState().name(), "stateTitle", t.getState().getTitle(), "priceKop", t.getPriceKop(),
                "buyerEmail", v.buyerEmail,
                "reservationExpiresAt", v.reservationExpiresAt == null ? null : v.reservationExpiresAt.toString(),
                "history", historyJson(t));
    }

    private static List<Object> historyJson(Ticket t) {
        List<Object> list = new ArrayList<>();
        t.getHistory().forEach(tr -> list.add(Json.obj("from", tr.getFrom().name(), "to", tr.getTo().name(),
                "at", tr.getAt().toString(), "reason", tr.getReason())));
        return list;
    }

    private static Map<String, Object> stateJson(HallState s) {
        List<Object> participants = new ArrayList<>();
        for (Participant pt : s.participants) {
            participants.add(Json.obj("label", pt.label, "viewpointId", pt.viewpointId, "self", pt.self));
        }
        List<Object> reactions = new ArrayList<>();
        for (Reaction r : s.reactions) {
            reactions.add(reactionJson(r));
        }
        return Json.obj("serverTimeMs", s.serverTime.toEpochMilli(), "phase", s.phase.name(),
                "positionMs", s.position.toMillis(), "durationMs", s.duration.toMillis(),
                "instanceNumber", s.instanceNumber, "instanceViewers", s.instanceViewers,
                "totalViewers", s.totalViewers, "participants", participants, "reactions", reactions,
                "lastSeq", s.lastSeq, "open", s.open, "closedReason", s.closedReason == null ? "" : s.closedReason);
    }

    private static Map<String, Object> reactionJson(Reaction r) {
        return Json.obj("seq", r.seq, "label", r.label, "viewpointId", r.viewpointId, "type", r.type.name(),
                "atMs", r.at.toEpochMilli());
    }

    // ---------- статические файлы ----------

    private void serveWeb(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        if ("/".equals(path)) {
            path = "/index.html";
        }
        if (path.contains("..")) {
            send(ex, 400, Json.obj("error", "недопустимый путь"));
            return;
        }
        try (InputStream in = ApiServer.class.getResourceAsStream("/web" + path)) {
            if (in == null) {
                send(ex, 404, Json.obj("error", "страница не найдена"));
                return;
            }
            byte[] data = in.readAllBytes();
            ex.getResponseHeaders().set("Content-Type", contentType(path));
            ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            ex.getResponseHeaders().set("Referrer-Policy", "same-origin");
            ex.getResponseHeaders().set("X-Frame-Options", "DENY");
            if (path.startsWith("/art/")) {
                ex.getResponseHeaders().set("Cache-Control", "max-age=86400");
            }
            ex.sendResponseHeaders(200, data.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(data);
            }
        }
    }

    /** Отдача файла из каталога с поддержкой заголовка Range: браузер перематывает видео запросами диапазона. */
    private void serveFile(HttpExchange ex, Path root, String prefix) throws IOException {
        if (root == null) {
            send(ex, 404, Json.obj("error", "каталог не настроен"));
            return;
        }
        String rel = URLDecoder.decode(ex.getRequestURI().getPath().substring(prefix.length()), StandardCharsets.UTF_8);
        if (rel.isEmpty() || rel.endsWith("/")) {
            rel = rel + "index.html";
        }
        Path file = root.resolve(rel).normalize();
        if (!file.startsWith(root.normalize()) || !Files.isRegularFile(file)) {
            send(ex, 404, Json.obj("error", "файл не найден"));
            return;
        }
        long size = Files.size(file);
        long from = 0;
        long to = size - 1;
        int status = 200;
        String range = ex.getRequestHeaders().getFirst("Range");
        Headers h = ex.getResponseHeaders();
        if (range != null && range.startsWith("bytes=")) {
            String[] parts = range.substring(6).split("-", 2);
            try {
                if (!parts[0].isEmpty()) {
                    from = Long.parseLong(parts[0]);
                    if (parts.length > 1 && !parts[1].isEmpty()) {
                        to = Math.min(Long.parseLong(parts[1]), size - 1);
                    }
                } else if (parts.length > 1 && !parts[1].isEmpty()) {
                    from = Math.max(0, size - Long.parseLong(parts[1]));
                }
            } catch (NumberFormatException e) {
                from = size;
            }
            if (from >= size || from > to) {
                h.set("Content-Range", "bytes */" + size);
                ex.sendResponseHeaders(416, -1);
                ex.close();
                return;
            }
            status = 206;
            h.set("Content-Range", "bytes " + from + "-" + to + "/" + size);
        }
        String name = file.getFileName().toString();
        h.set("Accept-Ranges", "bytes");
        h.set("Content-Type", contentType(name.replaceAll("\\.(gz|br)$", "")));
        if (name.endsWith(".gz")) {
            h.set("Content-Encoding", "gzip");
        } else if (name.endsWith(".br")) {
            h.set("Content-Encoding", "br");
        }
        h.set("Access-Control-Allow-Origin", "*");
        long length = to - from + 1;
        ex.sendResponseHeaders(status, length);
        try (RandomAccessFile raf = new RandomAccessFile(file.toFile(), "r");
             OutputStream os = ex.getResponseBody()) {
            raf.seek(from);
            byte[] buf = new byte[64 * 1024];
            long left = length;
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n < 0) {
                    break;
                }
                os.write(buf, 0, n);
                left -= n;
            }
        } catch (IOException e) {
            // зритель перемотал видео или закрыл страницу — браузер прервал загрузку
        }
    }

    private static String contentType(String name) {
        String n = name.toLowerCase();
        if (n.endsWith(".html")) {
            return "text/html; charset=utf-8";
        } else if (n.endsWith(".js")) {
            return "application/javascript";
        } else if (n.endsWith(".css")) {
            return "text/css";
        } else if (n.endsWith(".wasm")) {
            return "application/wasm";
        } else if (n.endsWith(".json")) {
            return "application/json";
        } else if (n.endsWith(".mp4")) {
            return "video/mp4";
        } else if (n.endsWith(".jpg") || n.endsWith(".jpeg")) {
            return "image/jpeg";
        } else if (n.endsWith(".png")) {
            return "image/png";
        } else if (n.endsWith(".ogg")) {
            return "audio/ogg";
        } else if (n.endsWith(".mp3")) {
            return "audio/mpeg";
        } else if (n.endsWith(".webm")) {
            return "video/webm";
        } else if (n.endsWith(".wav")) {
            return "audio/wav";
        } else if (n.endsWith(".m4a")) {
            return "audio/mp4";
        } else if (n.endsWith(".woff")) {
            return "font/woff";
        } else if (n.endsWith(".woff2")) {
            return "font/woff2";
        } else if (n.endsWith(".svg")) {
            return "image/svg+xml";
        } else if (n.endsWith(".webp")) {
            return "image/webp";
        }
        return "application/octet-stream";
    }

    // ---------- вспомогательное ----------

    private static void send(HttpExchange ex, int status, Object body) throws IOException {
        Headers h = ex.getResponseHeaders();
        h.set("Access-Control-Allow-Origin", "*");
        h.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        h.set("Access-Control-Allow-Headers", "Content-Type");
        h.set("Cache-Control", "no-store");
        if (body == null) {
            ex.sendResponseHeaders(status, -1);
            ex.close();
            return;
        }
        byte[] data = Json.write(body).getBytes(StandardCharsets.UTF_8);
        h.set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, data.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(data);
        }
    }

    /** Значение cookie из заголовка запроса или null. */
    static String cookie(HttpExchange ex, String name) {
        List<String> headers = ex.getRequestHeaders().get("Cookie");
        if (headers == null) {
            return null;
        }
        for (String header : headers) {
            for (String part : header.split(";")) {
                int i = part.indexOf('=');
                if (i > 0 && part.substring(0, i).trim().equals(name)) {
                    String v = part.substring(i + 1).trim();
                    return v.isEmpty() ? null : v;
                }
            }
        }
        return null;
    }

    /**
     * Защита от подделки межсайтовых запросов: изменяющий запрос с cookie сеанса принимается,
     * только если браузер не указал заголовок Origin или указал адрес этого же сервера.
     */
    static boolean sameOrigin(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        String host = ex.getRequestHeaders().getFirst("Host");
        if (origin == null || "null".equals(origin)) {
            return origin == null;
        }
        int i = origin.indexOf("://");
        return host != null && i > 0 && origin.substring(i + 3).equalsIgnoreCase(host);
    }

    static Map<String, String> params(HttpExchange ex) throws IOException {
        Map<String, String> p = new HashMap<>();
        parseInto(p, ex.getRequestURI().getRawQuery());
        if ("POST".equals(ex.getRequestMethod())) {
            byte[] body = ex.getRequestBody().readNBytes(64 * 1024);
            parseInto(p, new String(body, StandardCharsets.UTF_8));
        }
        return p;
    }

    private static void parseInto(Map<String, String> p, String s) {
        if (s == null || s.isEmpty()) {
            return;
        }
        for (String pair : s.split("&")) {
            int i = pair.indexOf('=');
            String k = i < 0 ? pair : pair.substring(0, i);
            String v = i < 0 ? "" : pair.substring(i + 1);
            p.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
    }

    private static String req(Map<String, String> p, String name) {
        String v = p.get(name);
        if (v == null || v.trim().isEmpty()) {
            throw new BusinessException("не указан параметр " + name);
        }
        return v.trim();
    }

    private static long longParam(Map<String, String> p, String name) {
        try {
            return Long.parseLong(req(p, name));
        } catch (NumberFormatException e) {
            throw new BusinessException("параметр " + name + " должен быть целым числом");
        }
    }

    private static void expect(String actual, String method, boolean pathOk) {
        if (!pathOk) {
            throw new NotFoundException("адрес");
        }
        if (!method.equals(actual)) {
            throw new MethodNotAllowed();
        }
    }

    private static final class MethodNotAllowed extends RuntimeException {
    }
}
