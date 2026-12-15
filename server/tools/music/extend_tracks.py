"""Длинные версии треков ORBIT. Мелодия каждого трека — фраза 16 с (8 тактов при 120 уд/мин):
в исходном файле она звучит дважды. Собираем: начало исходника, фраза ×11 с вариациями
(«подводный» брейкдаун, нарастание фильтра, прозрачный проход) и исходная концовка.
Все стыки — на границах фразы, поэтому мелодия продолжается без скачков."""
import numpy as np, wave, sys, subprocess
import scipy.signal as ss

SR = 44100

def load(name):
    w = wave.open(name + '.wav')
    return np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).reshape(-1, 2).astype(np.float64) / 32768

def sweep_filter(x, kind, f0, f1, chunk=512):
    """Фильтр Баттерворта 2-го порядка с частотой среза, плавно (по экспоненте) идущей от f0 к f1."""
    out = np.empty_like(x)
    n = len(x)
    zi = None
    for i in range(0, n, chunk):
        t = (i + chunk / 2) / n
        f = f0 * (f1 / f0) ** t
        sos = ss.butter(2, min(f, SR * 0.45), btype=kind, fs=SR, output='sos')
        if zi is None:
            zi = np.zeros((sos.shape[0], 2, 2))
        seg = x[i:i + chunk]
        y = np.empty_like(seg)
        for ch in range(2):
            y[:, ch], zi[:, ch, :] = ss.sosfilt(sos, seg[:, ch], zi=zi[:, ch, :]) if True else None
        out[i:i + chunk] = y
    return out

def reverb(x, seconds=2.2, mix=0.35, seed=1):
    rng = np.random.default_rng(seed)
    n = int(seconds * SR)
    t = np.arange(n) / SR
    ir = rng.standard_normal((n, 2)) * np.exp(-t * 6.9 / seconds)[:, None]
    ir[:, 0] = ss.sosfilt(ss.butter(1, 5000, 'low', fs=SR, output='sos'), ir[:, 0])
    ir[:, 1] = ss.sosfilt(ss.butter(1, 5000, 'low', fs=SR, output='sos'), ir[:, 1])
    ir /= np.sqrt((ir ** 2).sum(0))
    wet = np.stack([ss.fftconvolve(x[:, c], ir[:, c])[:len(x)] for c in range(2)], 1)
    return x * (1 - mix) + wet * mix * 0.9, wet

def ramp(n, a, b):
    return np.linspace(a, b, n)[:, None]

def build(name, k=11):
    a = load(name)
    P = 16 * SR
    head = a[:20 * SR]
    L = a[4 * SR:20 * SR]
    tail = a[20 * SR:32 * SR]
    parts = [head]
    for i in range(1, k + 1):
        x = L.copy()
        if i == 4:      # брейкдаун: «под водой», мягче и шире
            x = sweep_filter(x, 'low', 2200, 520)
            x, _ = reverb(x, 2.6, 0.45)
            x *= 0.85
        elif i == 5:    # нарастание: фильтр открывается обратно
            x = sweep_filter(x, 'low', 520, 19000)
            x *= ramp(len(x), 0.82, 1.0)
        elif i == 9:    # прозрачный проход: сначала только верха, к середине фразы — весь звук
            h = len(x) // 2
            x[:h] = sweep_filter(x[:h], 'high', 900, 60)
        parts.append(x)
    parts.append(tail)
    # сшивка с короткими перекрёстными затуханиями (5 мс) — щелчков на стыках нет
    fade = int(0.005 * SR)
    out = parts[0]
    for p in parts[1:]:
        w = np.linspace(0, 1, fade)[:, None]
        mid = out[-fade:] * (1 - w) + p[:fade] * w
        out = np.concatenate([out[:-fade], mid, p[fade:]])
    # пиковая нормализация к −1 dBFS, исходная громкость фраз сохраняется
    peak = np.abs(out).max()
    out *= min(1.0, 10 ** (-1 / 20) / peak)
    return out

for name in sys.argv[1:]:
    y = build(name)
    pcm = (np.clip(y, -1, 1) * 32767).astype(np.int16)
    w = wave.open(name + '_long.wav', 'wb'); w.setnchannels(2); w.setsampwidth(2); w.setframerate(SR)
    w.writeframes(pcm.tobytes()); w.close()
    subprocess.run(['ffmpeg', '-v', 'error', '-y', '-i', name + '_long.wav', '-codec:a', 'libmp3lame', '-b:a', '128k',
                    name + '_long.mp3'], check=True)
    print(name, round(len(y) / SR, 1), 's')
