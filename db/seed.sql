-- Начальные данные: учебный организатор и шаблон площадки с тремя точками обзора.
-- Координаты точек (метры) совпадают с точками съёмки панорам в unity-client.
-- Скрипт можно выполнять повторно.
INSERT INTO organizer (title, email)
VALUES ('Учебный организатор', 'organizer@example.org')
ON CONFLICT (email) DO NOTHING;

INSERT INTO venue (organizer_id, title)
SELECT o.organizer_id, 'Концертный зал — учебный шаблон'
FROM organizer o
WHERE o.email = 'organizer@example.org'
  AND NOT EXISTS (SELECT 1 FROM venue v WHERE v.title = 'Концертный зал — учебный шаблон');

INSERT INTO viewpoint (venue_id, title, panorama_file, sort_order, pos_x, pos_y, pos_z)
SELECT v.venue_id, p.title, p.file, p.ord, p.x, p.y, p.z
FROM venue v
CROSS JOIN (VALUES ('У сцены', 'pano_stage.jpg', 1, 0.0, 1.6, 5.0),
                   ('Партер', 'pano_parterre.jpg', 2, -3.0, 1.6, 11.0),
                   ('Балкон', 'pano_balcony.jpg', 3, 0.0, 5.6, 17.5)) AS p (title, file, ord, x, y, z)
WHERE v.title = 'Концертный зал — учебный шаблон'
ON CONFLICT (venue_id, sort_order) DO NOTHING;
