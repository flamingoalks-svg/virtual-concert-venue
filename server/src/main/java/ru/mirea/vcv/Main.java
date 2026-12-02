package ru.mirea.vcv;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.time.Clock;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;
import ru.mirea.vcv.app.ConcertPlatform;
import ru.mirea.vcv.app.db.Database;
import ru.mirea.vcv.app.db.Store;
import ru.mirea.vcv.app.http.ApiServer;

/**
 * Точка входа серверного компонента виртуальной концертной площадки.
 * Настройки задаются переменными окружения (значения по умолчанию — в скобках):
 * VCV_DB_URL (jdbc:postgresql://localhost:5432/vcv), VCV_DB_USER (postgres),
 * VCV_DB_PASSWORD (пусто), VCV_PORT (8080),
 * VCV_MEDIA_DIR (../unity-client/Assets/StreamingAssets) — запись и панорамы,
 * VCV_CLIENT_DIR (../unity-client/Build/WebGL) — сборка клиента Unity WebGL.
 */
public class Main {

    private static final Logger LOG = Logger.getLogger(Main.class.getName());

    public static String greeting() {
        return "Virtual Concert Venue server";
    }

    public static void main(String[] args) throws Exception {
        String url = env("VCV_DB_URL", "jdbc:postgresql://localhost:5432/vcv");
        int port = Integer.parseInt(env("VCV_PORT", "8080"));
        Path media = existing(env("VCV_MEDIA_DIR", "../unity-client/Assets/StreamingAssets"));
        Path client = existing(env("VCV_CLIENT_DIR", "../unity-client/Build/WebGL"));

        Connection c = Database.connect(url, env("VCV_DB_USER", "postgres"), env("VCV_DB_PASSWORD", ""));
        Database.migrate(c);
        ConcertPlatform platform = new ConcertPlatform(new Store(c), Clock.systemUTC());
        ApiServer server = new ApiServer(platform, port, media, client);
        server.start();

        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        timer.scheduleAtFixedRate(() -> {
            try {
                ConcertPlatform.HousekeepingResult r = platform.housekeeping();
                if (r.expiredReservations + r.droppedSessions > 0) {
                    LOG.info("Снято броней: " + r.expiredReservations + ", закрыто сеансов: " + r.droppedSessions);
                }
            } catch (RuntimeException e) {
                LOG.warning("Ошибка обслуживания: " + e.getMessage());
            }
        }, 5, 5, TimeUnit.SECONDS);

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            timer.shutdownNow();
            server.stop();
            try {
                c.close();
            } catch (Exception ignored) {
                // процесс завершается
            }
        }));
        System.out.println(greeting() + ": http://localhost:" + server.port() + "/");
        System.out.println("Записи и панорамы: " + (media == null ? "каталог не найден" : media.toAbsolutePath()));
        System.out.println("Клиент WebGL: " + (client == null ? "сборка не найдена" : client.toAbsolutePath()));
    }

    private static String env(String name, String def) {
        String v = System.getenv(name);
        return v == null || v.isEmpty() ? def : v;
    }

    private static Path existing(String p) {
        Path path = Paths.get(p);
        return Files.isDirectory(path) ? path.toAbsolutePath().normalize() : null;
    }
}
