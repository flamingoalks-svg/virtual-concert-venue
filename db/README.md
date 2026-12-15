# db

Физическая модель данных (PostgreSQL 14+, проверено на PostgreSQL 16).

- `schema.sql` — десять таблиц по логической модели из подраздела 2.3 отчёта: ключи, связи,
  ограничения целостности и индексы. Скрипт можно выполнять повторно.
- `seed.sql` — учебный организатор и шаблон площадки с тремя точками обзора.
- Схема физической модели — `docs/diagrams/project/physical_model.puml`, логической — `docs/diagrams/er.puml`.

Сервер выполняет оба скрипта при запуске сам (они входят в сборку как ресурсы). Ручное создание:

```bash
createdb -U postgres vcv
psql -U postgres -d vcv -f db/schema.sql -f db/seed.sql
```

Соответствие таблиц сущностям: `organizer` — Организатор, `venue` — Площадка, `viewpoint` — Точка обзора,
`event` — Мероприятие, `viewer` — Зритель, `ticket` — Билет, `ticket_transition` — Переход состояния билета,
`refund_request` — Заявка на возврат, `hall_instance` — Экземпляр зала, `hall_session` — Сеанс.
