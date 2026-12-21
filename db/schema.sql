-- Физическая модель данных виртуальной концертной площадки (PostgreSQL 16).
-- Построена по логической модели из подраздела 2.3 отчёта: десять сущностей,
-- каждой соответствует одна таблица; ещё две таблицы хранят учётные записи сайта. Скрипт можно выполнять повторно:
-- существующие таблицы и индексы не пересоздаются.

-- Организатор: владелец площадок и мероприятий.
CREATE TABLE IF NOT EXISTS organizer (
    organizer_id  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    title         VARCHAR(200) NOT NULL,
    email         VARCHAR(254) NOT NULL UNIQUE
);

-- Площадка: шаблон виртуального зала.
CREATE TABLE IF NOT EXISTS venue (
    venue_id      BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    organizer_id  BIGINT NOT NULL REFERENCES organizer (organizer_id),
    title         VARCHAR(200) NOT NULL
);

-- Точка обзора: сферическая панорама зала, снятая из одной точки.
-- Координаты точки нужны клиенту, чтобы расставить аватары зрителей.
CREATE TABLE IF NOT EXISTS viewpoint (
    viewpoint_id  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    venue_id      BIGINT NOT NULL REFERENCES venue (venue_id) ON DELETE CASCADE,
    title         VARCHAR(100) NOT NULL,
    panorama_file VARCHAR(255) NOT NULL,
    sort_order    SMALLINT NOT NULL CHECK (sort_order > 0),
    pos_x         REAL NOT NULL DEFAULT 0,
    pos_y         REAL NOT NULL DEFAULT 0,
    pos_z         REAL NOT NULL DEFAULT 0,
    UNIQUE (venue_id, sort_order)
);

-- Мероприятие: показ записи выступления на площадке.
CREATE TABLE IF NOT EXISTS event (
    event_id          VARCHAR(20) PRIMARY KEY,
    venue_id          BIGINT NOT NULL REFERENCES venue (venue_id),
    title             VARCHAR(200) NOT NULL,
    starts_at         TIMESTAMPTZ NOT NULL,
    duration_sec      INTEGER NOT NULL CHECK (duration_sec >= 0),
    recording_url     VARCHAR(500) NOT NULL,
    audio_url         VARCHAR(500),
    instance_capacity INTEGER NOT NULL CHECK (instance_capacity > 0),
    price_kop         BIGINT NOT NULL CHECK (price_kop >= 0),
    cancelled         BOOLEAN NOT NULL DEFAULT FALSE
);

-- Звуковая дорожка показа (добавлена на заключительном этапе): у базы, созданной раньше,
-- столбца нет, поэтому он добавляется отдельно. У учебной записи своя дорожка.
ALTER TABLE event ADD COLUMN IF NOT EXISTS audio_url VARCHAR(500);
UPDATE event SET audio_url = '/media/performance_audio.mp3'
 WHERE audio_url IS NULL AND recording_url = '/media/performance.mp4';

-- Зритель: покупатель билета, заявитель на возврат и участник мероприятия.
CREATE TABLE IF NOT EXISTS viewer (
    viewer_id     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email         VARCHAR(254) NOT NULL UNIQUE,
    display_name  VARCHAR(100)
);

-- Билет. Состояния — таблица 1.4 отчёта. Цена хранится в копейках целым числом.
CREATE TABLE IF NOT EXISTS ticket (
    ticket_code   VARCHAR(20) PRIMARY KEY,
    event_id      VARCHAR(20) NOT NULL REFERENCES event (event_id),
    buyer_id      BIGINT NOT NULL REFERENCES viewer (viewer_id),
    viewer_id     BIGINT REFERENCES viewer (viewer_id),
    price_kop     BIGINT NOT NULL CHECK (price_kop >= 0),
    state         VARCHAR(10) NOT NULL
                  CHECK (state IN ('RESERVED', 'PAID', 'USED', 'REFUNDED', 'ANNULLED', 'CANCELLED')),
    reserved_at   TIMESTAMPTZ NOT NULL,
    -- погашенный билет всегда закреплён за зрителем
    CHECK (state <> 'USED' OR viewer_id IS NOT NULL)
);
CREATE INDEX IF NOT EXISTS ix_ticket_event ON ticket (event_id);
-- поиск просроченных броней выполняется только среди забронированных билетов
CREATE INDEX IF NOT EXISTS ix_ticket_reserved ON ticket (reserved_at) WHERE state = 'RESERVED';

-- Переход состояния билета: история изменений.
CREATE TABLE IF NOT EXISTS ticket_transition (
    transition_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_code   VARCHAR(20) NOT NULL REFERENCES ticket (ticket_code),
    seq_no        INTEGER NOT NULL CHECK (seq_no > 0),
    from_state    VARCHAR(10) NOT NULL,
    to_state      VARCHAR(10) NOT NULL,
    happened_at   TIMESTAMPTZ NOT NULL,
    reason        VARCHAR(200) NOT NULL,
    CHECK (from_state <> to_state),
    UNIQUE (ticket_code, seq_no)
);

-- Заявка на возврат: удовлетворённая или отклонённая.
CREATE TABLE IF NOT EXISTS refund_request (
    request_id     BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_code    VARCHAR(20) NOT NULL REFERENCES ticket (ticket_code),
    viewer_id      BIGINT REFERENCES viewer (viewer_id),
    organizer_id   BIGINT REFERENCES organizer (organizer_id),
    requested_at   TIMESTAMPTZ NOT NULL,
    basis          VARCHAR(20) NOT NULL CHECK (basis IN ('VIEWER_REFUSAL', 'EVENT_CANCELLATION')),
    approved       BOOLEAN NOT NULL,
    percent        SMALLINT NOT NULL CHECK (percent BETWEEN 0 AND 100),
    amount_kop     BIGINT NOT NULL CHECK (amount_kop >= 0),
    reject_reason  VARCHAR(200),
    -- заявитель — либо зритель, либо организатор
    CHECK ((viewer_id IS NULL) <> (organizer_id IS NULL)),
    -- у отклонённой заявки есть причина отказа и нет суммы
    CHECK (approved OR (reject_reason IS NOT NULL AND amount_kop = 0))
);
CREATE INDEX IF NOT EXISTS ix_refund_ticket ON refund_request (ticket_code);

-- Экземпляр зала: копия сетевой сцены мероприятия.
CREATE TABLE IF NOT EXISTS hall_instance (
    instance_id   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id      VARCHAR(20) NOT NULL REFERENCES event (event_id),
    number        INTEGER NOT NULL CHECK (number > 0),
    viewer_count  INTEGER NOT NULL DEFAULT 0 CHECK (viewer_count >= 0),
    UNIQUE (event_id, number)
);

-- Сеанс: пребывание зрителя в экземпляре зала. Открытый сеанс — без времени окончания.
CREATE TABLE IF NOT EXISTS hall_session (
    session_id    BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    ticket_code   VARCHAR(20) NOT NULL REFERENCES ticket (ticket_code),
    instance_id   BIGINT NOT NULL REFERENCES hall_instance (instance_id),
    viewpoint_id  BIGINT REFERENCES viewpoint (viewpoint_id),
    started_at    TIMESTAMPTZ NOT NULL,
    ended_at      TIMESTAMPTZ,
    CHECK (ended_at IS NULL OR ended_at >= started_at)
);
-- по одному билету одновременно открыт не больше одного сеанса (таблица 1.4)
CREATE UNIQUE INDEX IF NOT EXISTS ux_session_open_ticket ON hall_session (ticket_code) WHERE ended_at IS NULL;
CREATE INDEX IF NOT EXISTS ix_session_instance ON hall_session (instance_id) WHERE ended_at IS NULL;

-- Учётная запись сайта. Роль определяет доступ: зритель покупает билеты и видит
-- свой кабинет, организатор управляет концертами, владелец ещё и назначает организаторов.
-- Пароль хранится только в виде хеша PBKDF2 с солью.
CREATE TABLE IF NOT EXISTS app_user (
    user_id       BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    email         VARCHAR(254) NOT NULL UNIQUE,
    display_name  VARCHAR(100) NOT NULL,
    password_hash VARCHAR(200) NOT NULL,
    role          VARCHAR(10) NOT NULL CHECK (role IN ('VIEWER', 'ORGANIZER', 'OWNER')),
    created_at    TIMESTAMPTZ NOT NULL,
    CHECK (email = lower(email))
);
-- владелец у сайта один
CREATE UNIQUE INDEX IF NOT EXISTS ux_user_single_owner ON app_user (role) WHERE role = 'OWNER';

-- Сеанс входа на сайт. В базе хранится хеш SHA-256 токена, сам токен — только в cookie браузера.
CREATE TABLE IF NOT EXISTS user_session (
    token_hash    CHAR(64) PRIMARY KEY,
    user_id       BIGINT NOT NULL REFERENCES app_user (user_id) ON DELETE CASCADE,
    created_at    TIMESTAMPTZ NOT NULL,
    expires_at    TIMESTAMPTZ NOT NULL,
    CHECK (expires_at > created_at)
);
CREATE INDEX IF NOT EXISTS ix_user_session_user ON user_session (user_id);

COMMENT ON TABLE organizer IS 'Организатор';
COMMENT ON TABLE venue IS 'Площадка (шаблон виртуального зала)';
COMMENT ON TABLE viewpoint IS 'Точка обзора (сферическая панорама)';
COMMENT ON TABLE event IS 'Мероприятие';
COMMENT ON TABLE viewer IS 'Зритель';
COMMENT ON TABLE ticket IS 'Билет';
COMMENT ON TABLE ticket_transition IS 'Переход состояния билета';
COMMENT ON TABLE refund_request IS 'Заявка на возврат';
COMMENT ON TABLE hall_instance IS 'Экземпляр зала';
COMMENT ON TABLE hall_session IS 'Сеанс зрителя в экземпляре зала';
COMMENT ON TABLE app_user IS 'Учётная запись сайта';
COMMENT ON TABLE user_session IS 'Сеанс входа на сайт';
