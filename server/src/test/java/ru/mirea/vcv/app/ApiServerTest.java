package ru.mirea.vcv.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import ru.mirea.vcv.app.auth.AccountService;
import ru.mirea.vcv.app.db.Store;
import ru.mirea.vcv.app.http.ApiServer;

/**
 * Проверка HTTP-интерфейса так, как к нему обращаются сайт и клиент Unity: настоящие
 * HTTP-запросы к серверу на свободном порту. У каждого «браузера» ({@link Browser})
 * своя cookie сеанса, как у разных людей.
 */
public class ApiServerTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    private Connection c;
    private Connection authDb;
    private MutableClock clock;
    private ApiServer server;
    private Path media;
    private final HttpClient http = HttpClient.newHttpClient();

    @Before
    public void setUp() throws Exception {
        c = TestDb.fresh();
        authDb = TestDb.connect();
        clock = new MutableClock(T0);
        media = Files.createTempDirectory("vcv-media");
        byte[] fake = new byte[1000];
        for (int i = 0; i < fake.length; i++) {
            fake[i] = (byte) i;
        }
        Files.write(media.resolve("performance.mp4"), fake);
        server = new ApiServer(new ConcertPlatform(new Store(c), clock), new AccountService(authDb, clock, null),
                new InetSocketAddress("127.0.0.1", 0), media, null);
        server.start();
    }

    @After
    public void tearDown() throws SQLException {
        if (server != null) {
            server.stop();
        }
        if (c != null) {
            c.close();
        }
        if (authDb != null) {
            authDb.close();
        }
    }

    @Test
    public void viewerScenarioOverHttp() throws Exception {
        Browser owner = new Browser();
        assertEquals("OWNER", field(owner.post("/api/auth/register", 200, "email", "owner@example.org",
                "name", "Владелец", "password", "secret-owner-1"), "role"));
        String event = owner.post("/api/events", 200, "venueId", "1", "title", "Концерт «Зима»", "startsInSec", "600",
                "durationSec", "180", "capacity", "50", "priceKop", "150000", "recordingUrl", "/media/performance.mp4");
        String eventId = field(event, "id");
        assertEquals("E1", eventId);

        Browser anna = new Browser();
        assertEquals("VIEWER", field(anna.post("/api/auth/register", 200, "email", "Anna@Example.org",
                "name", "Анна", "password", "anna-pass-1"), "role"));
        // почта в запросе не нужна: билет оформляется на почту аккаунта
        String reserved = anna.post("/api/tickets", 200, "eventId", eventId);
        String code = field(reserved, "code");
        assertEquals("RESERVED", field(reserved, "state"));
        assertEquals("anna@example.org", field(reserved, "buyerEmail"));
        assertEquals("PAID", field(anna.post("/api/payments/confirm", 200, "code", code), "state"));
        assertTrue(anna.get("/api/me/tickets", 200).contains(code));

        // вход в зал из клиента Unity — без аккаунта, по коду билета и почте
        Browser unity = new Browser();
        String enter = unity.post("/api/hall/enter", 200, "eventId", eventId, "code", code.toLowerCase(),
                "email", "anna@example.org");
        assertEquals("ADMITTED", field(enter, "result"));
        assertTrue(enter.contains("\"viewpoints\":[{\"id\":1,\"title\":\"У сцены\""));
        String token = field(enter, "token");

        unity.post("/api/hall/reaction", 200, "token", token, "type", "LIGHTSTICK");
        clock.advance(Duration.ofSeconds(605));
        String state = unity.get("/api/hall/state?token=" + token + "&since=0", 200);
        assertEquals("PLAYING", field(state, "phase"));
        assertEquals("5000", number(state, "positionMs"));
        assertTrue(state.contains("\"type\":\"LIGHTSTICK\""));
        assertTrue(unity.get("/api/hall/sync?token=" + token + "&clientPosMs=1000", 200)
                .contains("\"seek\":true,\"targetMs\":5000"));
        assertTrue(unity.get("/api/hall/sync?token=" + token + "&clientPosMs=4500", 200).contains("\"seek\":false"));

        unity.post("/api/hall/leave", 200, "token", token);
        assertTrue(unity.get("/api/hall/state?token=" + token, 200).contains("\"open\":false"));
        String report = owner.get("/api/events/" + eventId, 200);
        assertTrue(report.contains("\"USED\":1"));
        assertTrue(report.contains("\"totalViewers\":0"));
    }

    @Test
    public void organizerOperationsNeedTheRightRole() throws Exception {
        Browser guest = new Browser();
        assertTrue(guest.post("/api/events", 401, "venueId", "1", "title", "X", "startsInSec", "60",
                "durationSec", "60", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4").contains("войдите"));
        Browser owner = new Browser();
        owner.post("/api/auth/register", 200, "email", "owner@example.org", "name", "Владелец", "password", "owner-pass-1");
        owner.post("/api/events", 200, "venueId", "1", "title", "X", "startsInSec", "600",
                "durationSec", "60", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4");

        Browser boris = new Browser();
        String reg = boris.post("/api/auth/register", 200, "email", "boris@example.org", "name", "Борис",
                "password", "boris-pass-1");
        String borisId = number(reg, "id");
        // зритель не видит отчёт, не создаёт концерты, не отменяет их и не видит список пользователей
        assertTrue(boris.get("/api/events/E1", 403).contains("недостаточно прав"));
        boris.post("/api/events", 403, "venueId", "1", "title", "Y", "startsInSec", "600",
                "durationSec", "60", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4");
        boris.post("/api/events/E1/cancel", 403);
        boris.post("/api/venues", 403, "organizerId", "1", "title", "Зал", "templateVenueId", "1");
        boris.get("/api/admin/users", 403);
        boris.post("/api/admin/users/" + borisId + "/role", 403, "role", "ORGANIZER");

        // владелец назначает Бориса организатором — права появляются сразу
        assertTrue(owner.get("/api/admin/users", 200).contains("boris@example.org"));
        assertEquals("ORGANIZER", field(owner.post("/api/admin/users/" + borisId + "/role", 200,
                "role", "ORGANIZER"), "role"));
        assertTrue(boris.get("/api/events/E1", 200).contains("\"ticketsByState\""));
        // второго владельца быть не может
        assertTrue(owner.post("/api/admin/users/" + borisId + "/role", 400, "role", "OWNER").contains("один"));
    }

    @Test
    public void accountsSessionsAndForeignTickets() throws Exception {
        Browser owner = new Browser();
        owner.post("/api/auth/register", 200, "email", "owner@example.org", "name", "Владелец", "password", "owner-pass-1");
        owner.post("/api/events", 200, "venueId", "1", "title", "X", "startsInSec", "600",
                "durationSec", "60", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4");

        Browser anna = new Browser();
        anna.post("/api/auth/register", 200, "email", "anna@example.org", "name", "Анна", "password", "anna-pass-1");
        String code = field(anna.post("/api/tickets", 200, "eventId", "E1"), "code");
        anna.post("/api/auth/register", 400, "email", "anna@example.org", "name", "Анна", "password", "anna-pass-1");
        anna.post("/api/auth/register", 400, "email", "short@example.org", "name", "К", "password", "1234567");

        // чужой билет нельзя посмотреть, оплатить или вернуть
        Browser boris = new Browser();
        boris.post("/api/auth/register", 200, "email", "boris@example.org", "name", "Борис", "password", "boris-pass-1");
        boris.get("/api/tickets/" + code, 403);
        boris.post("/api/payments/confirm", 403, "code", code);
        assertFalse(boris.get("/api/me/tickets", 200).contains(code));
        new Browser().get("/api/tickets/" + code, 401);

        // выход закрывает сеанс; повторный вход по паролю
        assertTrue(anna.get("/api/auth/me", 200).contains("anna@example.org"));
        anna.post("/api/auth/logout", 200);
        assertTrue(anna.get("/api/auth/me", 200).contains("\"user\":null"));
        anna.get("/api/me/tickets", 401);
        assertTrue(anna.post("/api/auth/login", 400, "email", "anna@example.org", "password", "wrong-pass")
                .contains("неверная почта или пароль"));
        anna.post("/api/auth/login", 200, "email", "ANNA@example.org", "password", "anna-pass-1");
        assertTrue(anna.get("/api/me/tickets", 200).contains(code));

        // смена пароля: старый перестаёт подходить
        anna.post("/api/auth/password", 400, "oldPassword", "not-it", "newPassword", "anna-pass-2");
        anna.post("/api/auth/password", 200, "oldPassword", "anna-pass-1", "newPassword", "anna-pass-2");
        new Browser().post("/api/auth/login", 400, "email", "anna@example.org", "password", "anna-pass-1");
        new Browser().post("/api/auth/login", 200, "email", "anna@example.org", "password", "anna-pass-2");

        // после пяти неудачных попыток вход по этой почте на минуту закрыт
        Browser bad = new Browser();
        for (int i = 0; i < 5; i++) {
            bad.post("/api/auth/login", 400, "email", "boris@example.org", "password", "guess-" + i);
        }
        assertTrue(bad.post("/api/auth/login", 400, "email", "boris@example.org", "password", "boris-pass-1")
                .contains("подождите"));
        clock.advance(Duration.ofSeconds(61));
        bad.post("/api/auth/login", 200, "email", "boris@example.org", "password", "boris-pass-1");

        // запрос с чужого сайта с cookie сеанса отклоняется
        assertEquals(403, anna.send(HttpRequest.newBuilder(uri("/api/tickets"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Origin", "http://evil.example")
                .POST(HttpRequest.BodyPublishers.ofString("eventId=E1"))).statusCode());

        // сеанс истекает через 30 дней
        clock.advance(AccountService.SESSION_TTL.plusSeconds(1));
        assertTrue(owner.get("/api/auth/me", 200).contains("\"user\":null"));
    }

    @Test
    public void errorsAreReportedWithStatusCodes() throws Exception {
        Browser owner = new Browser();
        owner.post("/api/auth/register", 200, "email", "owner@example.org", "name", "Владелец", "password", "owner-pass-1");
        assertTrue(owner.get("/api/tickets/T-NOPE", 404).contains("не найдено"));
        assertTrue(owner.post("/api/tickets", 400).contains("не указан параметр eventId"));
        assertTrue(owner.post("/api/events", 400, "venueId", "1", "title", "X", "startsInSec", "60", "durationSec",
                "-5", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4").contains("отрицательной"));
        assertTrue(owner.post("/api/events", 400, "venueId", "один", "title", "X", "startsInSec", "60",
                "durationSec", "60", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4").contains("целым числом"));
        assertTrue(owner.get("/api/nothing", 404).contains("не найдено"));
        assertEquals(405, http.send(HttpRequest.newBuilder(uri("/api/hall/enter")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertTrue(owner.post("/api/hall/enter", 404, "eventId", "E1", "code", "T-NOPE", "email", "a@example.org")
                .contains("мероприятие E1"));
        owner.post("/api/events", 200, "venueId", "1", "title", "X", "startsInSec", "60",
                "durationSec", "60", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4");
        String refused = owner.post("/api/hall/enter", 200, "eventId", "E1", "code", "T-NOPE", "email", "a@example.org");
        assertTrue(refused, refused.contains("\"admitted\":false"));
    }

    @Test
    public void mediaSupportsRangeRequestsAndBlocksPathTraversal() throws Exception {
        HttpResponse<byte[]> part = http.send(HttpRequest.newBuilder(uri("/media/performance.mp4"))
                .header("Range", "bytes=100-199").build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(206, part.statusCode());
        assertEquals("bytes 100-199/1000", part.headers().firstValue("Content-Range").orElse(""));
        assertEquals(100, part.body().length);
        assertEquals((byte) 100, part.body()[0]);
        HttpResponse<byte[]> full = http.send(HttpRequest.newBuilder(uri("/media/performance.mp4")).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, full.statusCode());
        assertEquals(1000, full.body().length);
        assertEquals(416, http.send(HttpRequest.newBuilder(uri("/media/performance.mp4"))
                .header("Range", "bytes=5000-").build(), HttpResponse.BodyHandlers.discarding()).statusCode());
        assertEquals(404, http.send(HttpRequest.newBuilder(uri("/media/..%2F..%2Fetc%2Fpasswd")).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode());
        HttpResponse<String> home = http.send(HttpRequest.newBuilder(uri("/")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, home.statusCode());
        assertTrue(home.body().contains("ORBIT"));
        assertEquals("nosniff", home.headers().firstValue("X-Content-Type-Options").orElse(""));
    }

    @Test
    public void organizerUploadsRecordingAndTrackForEachConcert() throws Exception {
        Browser owner = new Browser();
        owner.post("/api/auth/register", 200, "email", "owner@example.org", "name", "Владелец", "password", "owner-pass-1");
        owner.post("/api/events", 200, "venueId", "1", "title", "LUMA — Orbit", "startsInSec", "600",
                "durationSec", "180", "capacity", "50", "priceKop", "100", "recordingUrl", "/media/performance.mp4",
                "audioUrl", "/media/performance_audio.mp3");
        owner.post("/api/events", 200, "venueId", "1", "title", "FORMA — Silk", "startsInSec", "600",
                "durationSec", "180", "capacity", "50", "priceKop", "100", "recordingUrl", "/media/performance.mp4");

        // организатор выбирает в кабинете видео, затем звуковую дорожку второго концерта
        byte[] video = "VIDEO-FORMA".getBytes(StandardCharsets.UTF_8);
        byte[] track = "TRACK-FORMA-SILK".getBytes(StandardCharsets.UTF_8);
        String v = owner.upload("/api/events/E2/media?kind=video&name=" + enc("Forma концерт.MP4"), 200, video);
        String videoUrl = field(v, "recordingUrl");
        assertTrue(videoUrl, videoUrl.matches("/media/uploads/E2-video-[0-9a-f]{8}\\.mp4"));
        assertTrue("у новой записи нет чужой дорожки", v.contains("\"audioUrl\":null"));
        String a = owner.upload("/api/events/E2/media?kind=audio&name=" + enc("../../silk.mp3"), 200, track);
        String trackUrl = field(a, "audioUrl"); // заменяется ниже
        assertTrue(trackUrl, trackUrl.matches("/media/uploads/E2-audio-[0-9a-f]{8}\\.mp3"));
        assertEquals(videoUrl, field(a, "recordingUrl"));

        // файл сохранён в каталоге записей и отдаётся по ссылке без изменений
        HttpResponse<byte[]> got = http.send(HttpRequest.newBuilder(uri(trackUrl)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, got.statusCode());
        assertArrayEquals(track, got.body());
        assertEquals("audio/mpeg", got.headers().firstValue("Content-Type").orElse(""));
        assertTrue(Files.isRegularFile(media.resolve(trackUrl.substring("/media/".length()))));

        // у двух концертов разные дорожки, и клиент получает дорожку своего концерта при входе
        String list = owner.get("/api/events", 200);
        assertTrue(list.contains("\"audioUrl\":\"/media/performance_audio.mp3\""));
        assertTrue(list.contains("\"audioUrl\":\"" + trackUrl + "\""));
        Browser anna = new Browser();
        anna.post("/api/auth/register", 200, "email", "anna@example.org", "name", "Анна", "password", "anna-pass-1");
        String code = field(anna.post("/api/tickets", 200, "eventId", "E2"), "code");
        anna.post("/api/payments/confirm", 200, "code", code);
        String enter = new Browser().post("/api/hall/enter", 200, "eventId", "E2", "code", code,
                "email", "anna@example.org");
        assertEquals(videoUrl, field(enter, "recordingUrl"));
        assertEquals(trackUrl, field(enter, "audioUrl"));

        // зритель и гость загружать не могут; чужие типы файлов и пустой файл отклоняются
        anna.upload("/api/events/E2/media?kind=audio&name=x.mp3", 403, track);
        new Browser().upload("/api/events/E2/media?kind=audio&name=x.mp3", 401, track);
        assertTrue(owner.upload("/api/events/E2/media?kind=audio&name=run.exe", 400, track).contains("MP3"));
        assertTrue(owner.upload("/api/events/E2/media?kind=video&name=clip.mp3", 400, track).contains("MP4"));
        assertTrue(owner.upload("/api/events/E2/media?kind=audio&name=x.mp3", 400, new byte[0]).contains("пустой"));
        owner.upload("/api/events/E9/media?kind=audio&name=x.mp3", 404, track);

        // замена дорожки до начала: новый файл привязан, прежний удалён из каталога
        byte[] track2 = "TRACK-FORMA-SILK-V2".getBytes(StandardCharsets.UTF_8);
        String newTrack = field(owner.upload("/api/events/E2/media?kind=audio&name=silk2.mp3", 200, track2), "audioUrl");
        assertFalse(Files.exists(media.resolve(trackUrl.substring("/media/".length()))));
        assertTrue(Files.isRegularFile(media.resolve(newTrack.substring("/media/".length()))));
        trackUrl = newTrack;

        // после начала показа запись не меняется: зрители уже смотрят её
        clock.advance(Duration.ofSeconds(601));
        assertTrue(owner.upload("/api/events/E2/media?kind=audio&name=late.mp3", 400, track).contains("начался"));
        assertEquals(trackUrl, field(owner.get("/api/events", 200).split("FORMA")[1], "audioUrl"));
        try (java.util.stream.Stream<Path> files = Files.list(media.resolve("uploads"))) {
            assertEquals("в каталоге только принятые файлы", 2, files.count());
        }
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + server.port() + path);
    }

    /** Браузер одного человека: хранит cookie сеанса между запросами. */
    private final class Browser {
        private String cookie;

        HttpResponse<String> send(HttpRequest.Builder b) throws IOException, InterruptedException {
            if (cookie != null) {
                b.header("Cookie", cookie);
            }
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            r.headers().firstValue("Set-Cookie").ifPresent(h -> {
                String pair = h.split(";", 2)[0];
                cookie = pair.endsWith("=") ? null : pair;
            });
            return r;
        }

        String get(String path, int expected) throws IOException, InterruptedException {
            HttpResponse<String> r = send(HttpRequest.newBuilder(uri(path)).GET());
            assertEquals(r.body(), expected, r.statusCode());
            return r.body();
        }

        String upload(String path, int expected, byte[] data) throws IOException, InterruptedException {
            HttpResponse<String> r = send(HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(data)));
            assertEquals(r.body(), expected, r.statusCode());
            return r.body();
        }

        String post(String path, int expected, String... kv) throws IOException, InterruptedException {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < kv.length; i += 2) {
                if (sb.length() > 0) {
                    sb.append('&');
                }
                sb.append(URLEncoder.encode(kv[i], StandardCharsets.UTF_8)).append('=')
                        .append(URLEncoder.encode(kv[i + 1], StandardCharsets.UTF_8));
            }
            HttpResponse<String> r = send(HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(sb.toString())));
            assertEquals(r.body(), expected, r.statusCode());
            assertNotNull(r.body());
            return r.body();
        }
    }

    private static String field(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":\"([^\"]*)\"").matcher(json);
        assertTrue(name + " в " + json, m.find());
        return m.group(1);
    }

    private static String number(String json, String name) {
        Matcher m = Pattern.compile("\"" + name + "\":(-?[0-9]+)").matcher(json);
        assertTrue(name + " в " + json, m.find());
        return m.group(1);
    }
}
