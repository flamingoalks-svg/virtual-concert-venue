package ru.mirea.vcv;

import java.net.InetSocketAddress;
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
import ru.mirea.vcv.app.auth.AccountService;
import ru.mirea.vcv.app.db.Database;
import ru.mirea.vcv.app.db.Store;
import ru.mirea.vcv.app.http.ApiServer;

/**
 * Точка входа серверного компонента виртуальной концертной площадки.
 * Настройки задаются переменными окружения (значения по умолчанию — в скобках):
 * VCV_DB_URL (jdbc:postgresql://localhost:5432/vcv), VCV_DB_USER (postgres),
 * VCV_DB_PASSWORD (пусто), VCV_PORT (8090),
 * VCV_MEDIA_DIR (../unity-client/Assets/StreamingAssets) — запись и панорамы,
 * VCV_CLIENT_DIR (../unity-client/Build/WebGL) — сборка клиента Unity WebGL,
 * VCV_BIND (127.0.0.1) — адрес прослушивания: по умолчанию сайт открывается только
 * на этом компьютере; 0.0.0.0 откроет его для других устройств сети,
 * VCV_OWNER_EMAIL (пусто) — почта, которая может стать владельцем сайта; если пусто,
 * владельцем становится первый зарегистрированный пользователь.
 */
public class Main {

    private static final Logger LOG = Logger.getLogger(Main.class.getName());

    public static String greeting() {
        return "Virtual Concert Venue server";
    }

    public static void main(String[] args) throws Exception {
        String url = env("VCV_DB_URL", "jdbc:postgresql://localhost:5432/vcv");
        int port = Integer.parseInt(env("VCV_PORT", "8090"));
        Path media = existing(env("VCV_MEDIA_DIR", "../unity-client/Assets/StreamingAssets"));
        Path client = existing(env("VCV_CLIENT_DIR", "../unity-client/Build/WebGL"));

        String bind = env("VCV_BIND", "127.0.0.1");
        Connection c = Database.connect(url, env("VCV_DB_USER", "postgres"), env("VCV_DB_PASSWORD", ""));
        Database.migrate(c);
        int concerts = Database.seedConcerts(c);
        ConcertPlatform platform = new ConcertPlatform(new Store(c), Clock.systemUTC());
        // у учётных записей своё подключение: вход на сайт не ждёт операций зала
        Connection authDb = Database.connect(url, env("VCV_DB_USER", "postgres"), env("VCV_DB_PASSWORD", ""));
        AccountService accounts = new AccountService(authDb, Clock.systemUTC(), System.getenv("VCV_OWNER_EMAIL"));
        ApiServer server = new ApiServer(platform, accounts, new InetSocketAddress(bind, port), media, client);
        server.start();

        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        timer.scheduleAtFixedRate(() -> {
            try {
                ConcertPlatform.HousekeepingResult r = platform.housekeeping();
                accounts.purgeExpired();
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
                authDb.close();
            } catch (Exception ignored) {
                // процесс завершается
            }
        }));
        System.out.println(greeting() + ": http://localhost:" + server.port() + "/"
                + ("127.0.0.1".equals(bind) ? "  (доступен только на этом компьютере)" : "  (адрес " + bind + ")"));
        if (concerts > 0) {
            System.out.println("В афишу добавлены учебные концерты: " + concerts);
        }
        System.out.println("Записи и панорамы: " + media + (Files.isDirectory(media) ? "" : " (каталог пока не найден)"));
        System.out.println("Клиент WebGL: " + client + (Files.isDirectory(client) ? ""
                : " (сборки пока нет: после VCV → Собрать WebGL она будет доступна без перезапуска сервера)"));
    }

    private static String env(String name, String def) {
        String v = System.getenv(name);
        return v == null || v.isEmpty() ? def : v;
    }

    /**
     * Каталог раздачи файлов. Наличие каталога проверяется при каждом запросе, а не при запуске:
     * сборку клиента обычно делают, когда сервер уже работает.
     */
    private static Path existing(String p) {
        return Paths.get(p).toAbsolutePath().normalize();
    }
}
