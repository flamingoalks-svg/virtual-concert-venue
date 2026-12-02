package ru.mirea.vcv.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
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
import ru.mirea.vcv.app.db.Store;
import ru.mirea.vcv.app.http.ApiServer;

/**
 * Проверка HTTP-интерфейса так, как к нему обращаются клиент Unity и страницы организатора:
 * настоящие HTTP-запросы к серверу, запущенному на свободном порту.
 */
public class ApiServerTest {

    private static final Instant T0 = Instant.parse("2026-12-10T10:00:00Z");

    private Connection c;
    private MutableClock clock;
    private ApiServer server;
    private Path media;
    private final HttpClient http = HttpClient.newHttpClient();

    @Before
    public void setUp() throws IOException {
        c = TestDb.fresh();
        clock = new MutableClock(T0);
        media = Files.createTempDirectory("vcv-media");
        byte[] fake = new byte[1000];
        for (int i = 0; i < fake.length; i++) {
            fake[i] = (byte) i;
        }
        Files.write(media.resolve("performance.mp4"), fake);
        server = new ApiServer(new ConcertPlatform(new Store(c), clock), 0, media, null);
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
    }

    @Test
    public void viewerScenarioOverHttp() throws Exception {
        String event = post("/api/events", 200, "venueId", "1", "title", "Концерт «Зима»", "startsInSec", "600",
                "durationSec", "180", "capacity", "50", "priceKop", "150000", "recordingUrl", "/media/performance.mp4");
        String eventId = field(event, "id");
        assertEquals("E1", eventId);

        String reserved = post("/api/tickets", 200, "eventId", eventId, "email", "anna@example.org");
        String code = field(reserved, "code");
        assertEquals("RESERVED", field(reserved, "state"));
        assertEquals("PAID", field(post("/api/payments/confirm", 200, "code", code), "state"));

        String enter = post("/api/hall/enter", 200, "eventId", eventId, "code", code.toLowerCase(),
                "email", "anna@example.org");
        assertEquals("ADMITTED", field(enter, "result"));
        assertTrue(enter.contains("\"viewpoints\":[{\"id\":1,\"title\":\"У сцены\""));
        String token = field(enter, "token");

        post("/api/hall/reaction", 200, "token", token, "type", "LIGHTSTICK");
        clock.advance(Duration.ofSeconds(605));
        String state = get("/api/hall/state?token=" + token + "&since=0", 200);
        assertEquals("PLAYING", field(state, "phase"));
        assertEquals("5000", number(state, "positionMs"));
        assertTrue(state.contains("\"type\":\"LIGHTSTICK\""));
        assertTrue(get("/api/hall/sync?token=" + token + "&clientPosMs=1000", 200).contains("\"seek\":true,\"targetMs\":5000"));
        assertTrue(get("/api/hall/sync?token=" + token + "&clientPosMs=4500", 200).contains("\"seek\":false"));

        post("/api/hall/leave", 200, "token", token);
        assertTrue(get("/api/hall/state?token=" + token, 200).contains("\"open\":false"));
        String report = get("/api/events/" + eventId, 200);
        assertTrue(report.contains("\"USED\":1"));
        assertTrue(report.contains("\"totalViewers\":0"));
    }

    @Test
    public void errorsAreReportedWithStatusCodes() throws Exception {
        assertTrue(get("/api/tickets/T-NOPE", 404).contains("не найдено"));
        assertTrue(post("/api/tickets", 400, "eventId", "E1").contains("не указан параметр email"));
        assertTrue(post("/api/events", 400, "venueId", "1", "title", "X", "startsInSec", "60", "durationSec",
                "-5", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4").contains("отрицательной"));
        assertTrue(post("/api/events", 400, "venueId", "один", "title", "X", "startsInSec", "60",
                "durationSec", "60", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4").contains("целым числом"));
        assertTrue(get("/api/nothing", 404).contains("не найдено"));
        assertEquals(405, http.send(HttpRequest.newBuilder(uri("/api/hall/enter")).GET().build(),
                HttpResponse.BodyHandlers.ofString()).statusCode());
        assertTrue(post("/api/hall/enter", 404, "eventId", "E1", "code", "T-NOPE", "email", "a@example.org")
                .contains("мероприятие E1"));
        post("/api/events", 200, "venueId", "1", "title", "X", "startsInSec", "60",
                "durationSec", "60", "capacity", "50", "priceKop", "100", "recordingUrl", "/m.mp4");
        String refused = post("/api/hall/enter", 200, "eventId", "E1", "code", "T-NOPE", "email", "a@example.org");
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
        assertEquals(200, http.send(HttpRequest.newBuilder(uri("/")).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode());
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + server.port() + path);
    }

    private String get(String path, int expected) throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(uri(path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(r.body(), expected, r.statusCode());
        return r.body();
    }

    private String post(String path, int expected, String... kv) throws IOException, InterruptedException {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < kv.length; i += 2) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(URLEncoder.encode(kv[i], StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(kv[i + 1], StandardCharsets.UTF_8));
        }
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(sb.toString())).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(r.body(), expected, r.statusCode());
        return r.body();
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
