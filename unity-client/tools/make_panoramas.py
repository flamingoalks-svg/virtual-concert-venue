"""Генерация учебных сферических панорам концертного зала (проекция «широта — долгота»).

Зал моделируется простой геометрией (коробка зала, сцена, ряды кресел, балкон),
и для каждого пикселя панорамы вычисляется, какую поверхность видит луч из точки
съёмки. Направления считаются так же, как в шейдере Unity Skybox/Panoramic,
поэтому экран сцены и аватары, расставленные в сцене Unity по тем же координатам,
совпадают с изображением на панораме. Реальные панорамы зала, снятые камерой 360°,
кладутся на место этих файлов без изменения кода.

Запуск: python make_panoramas.py <каталог вывода> [ширина]
"""
import sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont

# Размеры зала, м: x — ширина, y — высота, z — глубина (сцена у z = 0)
W, H, D = 20.0, 11.0, 24.0
STAGE_DEPTH, STAGE_H = 4.0, 1.0
SCREEN = (-6.0, 6.0, 1.75, 8.5)            # x0, x1, y0, y1 на стене за сценой
BALCONY_Z0, BALCONY_Y = 15.5, 4.0
VIEWPOINTS = {
    "pano_stage.jpg": (0.0, 1.6, 5.0),
    "pano_parterre.jpg": (-3.0, 1.6, 11.0),
    "pano_balcony.jpg": (0.0, 5.6, 17.5),
}


def directions(width):
    h = width // 2
    rows = (np.arange(h) + 0.5) / h            # 0 — верх изображения
    cols = (np.arange(width) + 0.5) / width
    u, r = np.meshgrid(cols, rows)
    lat = r * np.pi                             # 0 — зенит
    lon = (0.5 - u) * 2 * np.pi                 # как в Skybox/Panoramic: u = 0.5 - atan2(z, x) / 2π
    y = np.cos(lat)
    x = np.sin(lat) * np.cos(lon)
    z = np.sin(lat) * np.sin(lon)
    return np.stack([x, y, z], axis=-1)


def render(eye, width):
    d = directions(width)
    ex, ey, ez = eye
    shape = d.shape[:2]
    t_best = np.full(shape, np.inf)
    color = np.zeros(shape + (3,))
    eps = 1e-9

    def hit_plane(axis, value, lo, hi, base_color, pattern=None):
        """Пересечение с прямоугольником плоскости axis = value в пределах lo/hi по двум другим осям."""
        nonlocal t_best, color
        comp = d[..., axis]
        with np.errstate(divide="ignore", invalid="ignore"):
            t = (value - eye[axis]) / np.where(np.abs(comp) < eps, np.nan, comp)
        p = np.asarray(eye) + d * t[..., None]
        ok = (t > 1e-4) & (t < t_best)
        others = [a for a in range(3) if a != axis]
        for a, (l, h_) in zip(others, zip(lo, hi)):
            ok &= (p[..., a] >= l) & (p[..., a] <= h_)
        if not ok.any():
            return
        col = np.broadcast_to(np.asarray(base_color, float), shape + (3,)).copy()
        if pattern is not None:
            col = pattern(p, col)
        shade = np.clip(1.15 - t / 40.0, 0.35, 1.0)[..., None]
        color = np.where(ok[..., None], col * shade, color)
        t_best = np.where(ok, t, t_best)

    def wall_pattern(p, col):
        stripes = (np.floor(p[..., 2] / 3.0) % 2 == 0)
        col[stripes] *= 0.85
        lamps = ((p[..., 2] % 3.0) - 1.5) ** 2 + (p[..., 1] - 6.5) ** 2 < 0.08
        col[lamps] = (1.0, 0.92, 0.7)
        return col

    def floor_pattern(p, col):
        seats = (p[..., 2] > 6.5) & (p[..., 2] < BALCONY_Z0 + 6) & (np.abs(p[..., 0]) < 8.5)
        row = (p[..., 2] % 1.0) < 0.55
        aisle = np.abs(p[..., 0]) < 0.6
        m = seats & row & ~aisle
        col[m] = (0.55, 0.08, 0.1)
        return col

    def ceiling_pattern(p, col):
        grid = ((p[..., 0] % 4.0) < 0.15) | ((p[..., 2] % 4.0) < 0.15)
        col[grid] *= 0.7
        lights = ((p[..., 0] % 4.0 - 2.0) ** 2 + (p[..., 2] % 4.0 - 2.0) ** 2) < 0.1
        col[lights] = (1.0, 0.95, 0.8)
        return col

    def back_wall_pattern(p, col):
        x0, x1, y0, y1 = SCREEN
        frame = (p[..., 0] > x0 - 0.3) & (p[..., 0] < x1 + 0.3) & (p[..., 1] > y0 - 0.3) & (p[..., 1] < y1 + 0.3)
        screen = (p[..., 0] > x0) & (p[..., 0] < x1) & (p[..., 1] > y0) & (p[..., 1] < y1)
        col[frame] = (0.12, 0.12, 0.14)
        col[screen] = (0.04, 0.04, 0.06)
        curtain = (np.abs(p[..., 0]) > 7.0) & ((np.floor(p[..., 0] * 2) % 2) == 0)
        col[curtain] *= 0.75
        return col

    hw = W / 2
    hit_plane(1, 0.0, (-hw, 0), (hw, D), (0.30, 0.22, 0.16), floor_pattern)              # пол
    hit_plane(1, H, (-hw, 0), (hw, D), (0.78, 0.76, 0.72), ceiling_pattern)              # потолок
    hit_plane(0, -hw, (0, 0), (H, D), (0.62, 0.52, 0.42), wall_pattern)                  # левая стена
    hit_plane(0, hw, (0, 0), (H, D), (0.62, 0.52, 0.42), wall_pattern)                   # правая стена
    hit_plane(2, 0.0, (-hw, 0), (hw, H), (0.45, 0.10, 0.12), back_wall_pattern)          # стена за сценой
    hit_plane(2, D, (-hw, 0), (hw, H), (0.55, 0.47, 0.38))                               # задняя стена
    hit_plane(1, STAGE_H, (-hw + 1, 0), (hw - 1, STAGE_DEPTH), (0.18, 0.14, 0.12))       # настил сцены
    hit_plane(2, STAGE_DEPTH, (-hw + 1, 0), (hw - 1, STAGE_H), (0.10, 0.08, 0.08))       # передний край сцены
    hit_plane(1, BALCONY_Y, (-hw, BALCONY_Z0), (hw, D), (0.40, 0.30, 0.22), floor_pattern)  # балкон сверху
    hit_plane(1, BALCONY_Y - 0.4, (-hw, BALCONY_Z0), (hw, D), (0.70, 0.66, 0.60))       # балкон снизу
    hit_plane(2, BALCONY_Z0, (-hw, BALCONY_Y - 0.4), (hw, BALCONY_Y + 1.0), (0.66, 0.55, 0.30))  # ограждение
    return (np.clip(color, 0, 1) * 255).astype(np.uint8)


def main():
    out = sys.argv[1] if len(sys.argv) > 1 else "."
    width = int(sys.argv[2]) if len(sys.argv) > 2 else 4096
    try:
        font = ImageFont.truetype("DejaVuSans.ttf", width // 120)
    except OSError:
        font = ImageFont.load_default()
    for name, eye in VIEWPOINTS.items():
        img = Image.fromarray(render(eye, width))
        ImageDraw.Draw(img).text((width // 100, width // 2 - width // 60),
                                 "Учебная панорама, сгенерирована программно", fill=(230, 230, 230), font=font)
        img.save(f"{out}/{name}", quality=88)
        print("записан", name, img.size)


if __name__ == "__main__":
    main()
