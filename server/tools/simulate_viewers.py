"""Нагрузочный сценарий: имитация зрителей, подключённых к серверу по HTTP.

Каждый имитируемый зритель покупает и оплачивает билет, входит в зал и затем
опрашивает состояние зала так же, как клиент Unity (два раза в секунду), раз
в несколько секунд проверяет синхронность показа и иногда отправляет реакцию.
Скрипт печатает распределение зрителей по экземплярам, время ответа сервера
и точность позиции показа. Точность считается относительно расписания: время
начала концерта известно (startMs мероприятия), поэтому ожидаемая позиция в
момент ответа — время сервера минус время начала. Отдельно печатается, насколько
позиция устаревает к моменту, когда ответ доходит до зрителя (по часам
компьютера, на котором запущен скрипт; при запуске на компьютере сервера часы
общие).

Мероприятие создаёт организатор, поэтому скрипту нужен аккаунт организатора или
владельца. Каждый зритель регистрирует свой аккаунт (load-…@example.org).

Запуск (нужен только Python 3, без сторонних библиотек):
    python simulate_viewers.py --server http://localhost:8090 --viewers 120 --seconds 30 \
        --organizer-email you@example.org --organizer-password ...
"""
import argparse
import json
import statistics
import threading
import time
import urllib.parse
import urllib.request


def call(base, method, path, session=None, **params):
    """Запрос к API. session — словарь, в котором хранится cookie сеанса между запросами.
    Возвращает тело ответа, время ответа в мс и момент получения ответа по часам скрипта (мс)."""
    data = urllib.parse.urlencode(params).encode()
    if method == "GET":
        req = urllib.request.Request(base + path + "?" + data.decode())
    else:
        req = urllib.request.Request(base + path, data=data, method="POST")
    if session is not None and session.get("cookie"):
        req.add_header("Cookie", session["cookie"])
    t0 = time.perf_counter()
    with urllib.request.urlopen(req, timeout=10) as r:
        body = json.loads(r.read().decode("utf-8"))
        cookie = r.headers.get("Set-Cookie")
        if session is not None and cookie:
            session["cookie"] = cookie.split(";", 1)[0]
    w1 = time.time()
    return body, (time.perf_counter() - t0) * 1000, w1 * 1000


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", default="http://localhost:8090")
    ap.add_argument("--viewers", type=int, default=120)
    ap.add_argument("--capacity", type=int, default=50)
    ap.add_argument("--seconds", type=int, default=30)
    ap.add_argument("--organizer-email", required=True)
    ap.add_argument("--organizer-password", required=True)
    a = ap.parse_args()
    org = {}
    call(a.server, "POST", "/api/auth/login", org, email=a.organizer_email, password=a.organizer_password)
    run_id = str(int(time.time()))

    ev, _, _ = call(a.server, "POST", "/api/events", org, venueId=1, title="Нагрузочный сценарий", startsInSec=3,
                 durationSec=180, capacity=a.capacity, priceKop=100000, recordingUrl="/media/performance.mp4",
                 audioUrl="/media/performance_audio.mp3")
    start_ms, dur_ms = ev["startMs"], ev["durationSec"] * 1000
    print("мероприятие", ev["id"], "начало", time.strftime("%H:%M:%S", time.localtime(start_ms / 1000)))
    viewers = []
    for i in range(a.viewers):
        email = f"load-{run_id}-{i}@example.org"
        me = {}
        call(a.server, "POST", "/api/auth/register", me, email=email, name=f"Зритель {i}", password="load-test-pass")
        t, _, _ = call(a.server, "POST", "/api/tickets", me, eventId=ev["id"])
        call(a.server, "POST", "/api/payments/confirm", me, code=t["code"])
        e, _, _ = call(a.server, "POST", "/api/hall/enter", eventId=ev["id"], code=t["code"], email=email)
        assert e["admitted"], e
        viewers.append(e)
    by_instance = {}
    for v in viewers:
        by_instance[v["instanceNumber"]] = by_instance.get(v["instanceNumber"], 0) + 1
    print("распределение по экземплярам:", dict(sorted(by_instance.items())))
    time.sleep(3)

    latencies, errors, positions = [], [], []
    seen_reactions = {}
    stop = time.time() + a.seconds
    lock = threading.Lock()

    def run(idx, v):
        since, k = 0, 0
        while time.time() < stop:
            try:
                s, ms, received_ms = call(a.server, "GET", "/api/hall/state", token=v["token"], since=since)
                since = s["lastSeq"]
                with lock:
                    latencies.append(ms)
                    seen_reactions[idx] = seen_reactions.get(idx, 0) + len(s["reactions"])
                    # позиция показа, время сервера и момент получения ответа по часам скрипта
                    positions.append((s["serverTimeMs"], s["positionMs"], received_ms))
                if k % 10 == 0:
                    _, ms, _ = call(a.server, "GET", "/api/hall/sync", token=v["token"], clientPosMs=s["positionMs"])
                    with lock:
                        latencies.append(ms)
                if k % 20 == idx % 20:
                    call(a.server, "POST", "/api/hall/reaction", token=v["token"], type="APPLAUSE")
            except Exception as ex:  # noqa: BLE001 — нужна любая ошибка сети
                with lock:
                    errors.append(str(ex))
            k += 1
            time.sleep(0.5)

    threads = [threading.Thread(target=run, args=(i, v)) for i, v in enumerate(viewers)]
    for t in threads:
        t.start()
    for t in threads:
        t.join()

    if not positions:
        for v in viewers:
            call(a.server, "POST", "/api/hall/leave", token=v["token"])
        raise SystemExit("Нет ответов с позицией показа. " + (errors[0] if errors else "Проверьте параметры запуска."))

    def expected(t_ms):
        return min(max(t_ms - start_ms, 0), dur_ms)

    # 1) точность относительно расписания: ожидаемая позиция по известному времени начала
    by_schedule = [abs(pos - expected(srv)) for srv, pos, _ in positions]
    # 2) насколько позиция устарела к моменту получения ответа зрителем
    at_viewer = sorted(abs(pos - expected(received_ms)) for _, pos, received_ms in positions)
    # 3) прежний показатель: согласованность ответов между собой относительно первого ответа
    first_srv, first_pos, _ = positions[0]
    consistency = [abs(pos - (srv - first_srv) - first_pos) for srv, pos, _ in positions]
    lat = sorted(latencies)
    rep, _, _ = call(a.server, "GET", "/api/events/" + ev["id"], org)
    print(f"запросов: {len(latencies)}, ошибок: {len(errors)}")
    print(f"время ответа, мс: медиана {statistics.median(lat):.1f}, 95-й процентиль {lat[int(len(lat) * 0.95)]:.1f},"
          f" максимум {lat[-1]:.1f}")
    print(f"ответов с позицией показа: {len(positions)}")
    print(f"отклонение позиции от расписания (известное время начала), мс: максимум {max(by_schedule):.0f}")
    print(f"отставание позиции к моменту получения ответа, мс: медиана {statistics.median(at_viewer):.1f},"
          f" 95-й процентиль {at_viewer[int(len(at_viewer) * 0.95)]:.1f}, максимум {at_viewer[-1]:.1f}")
    print(f"согласованность ответов относительно первого ответа, мс: максимум {max(consistency):.0f}")
    print(f"реакций получено зрителями: {sum(seen_reactions.values())}")
    print("зрителей в зале по данным сервера:", rep["totalViewers"],
          [(i["number"], i["viewers"]) for i in rep["instances"]])
    for v in viewers:
        call(a.server, "POST", "/api/hall/leave", token=v["token"])
    rep, _, _ = call(a.server, "GET", "/api/events/" + ev["id"], org)
    print("после выхода всех зрителей:", rep["totalViewers"])


if __name__ == "__main__":
    main()
