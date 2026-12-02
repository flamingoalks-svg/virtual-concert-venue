using System;

namespace Vcv.Client
{
    /// <summary>
    /// Оценка времени сервера на клиенте. Позиция показа вычисляется от времени сервера
    /// (операция А4), а часы устройства зрителя могут отличаться на секунды, поэтому
    /// клиент запоминает разность часов по ответам сервера. Используется ответ с самой
    /// короткой задержкой: у него погрешность оценки (половина задержки) наименьшая.
    /// Класс не зависит от Unity и проверяется тестами EditMode.
    /// </summary>
    public class ClockSync
    {
        private double offsetMs;
        private double bestRoundTripMs = double.MaxValue;
        private int samples;

        public bool HasEstimate => samples > 0;
        public double OffsetMs => offsetMs;
        public double UncertaintyMs => samples == 0 ? double.MaxValue : bestRoundTripMs / 2;

        /// <param name="serverTimeMs">время сервера из ответа</param>
        /// <param name="localSentMs">местное время отправки запроса</param>
        /// <param name="localReceivedMs">местное время получения ответа</param>
        public void AddSample(long serverTimeMs, double localSentMs, double localReceivedMs)
        {
            double rtt = Math.Max(0, localReceivedMs - localSentMs);
            samples++;
            // ответ с меньшей задержкой точнее; старые оценки постепенно «стареют»,
            // чтобы клиент реагировал на перевод часов устройства
            bestRoundTripMs = Math.Min(bestRoundTripMs * 1.05, double.MaxValue);
            if (rtt <= bestRoundTripMs || samples == 1)
            {
                bestRoundTripMs = rtt;
                offsetMs = serverTimeMs + rtt / 2 - localReceivedMs;
            }
        }

        public double ServerNowMs(double localNowMs) => localNowMs + offsetMs;

        /// <summary>Позиция показа в миллисекундах, ограниченная отрезком [0; длительность].</summary>
        public static double PositionMs(double serverNowMs, long startMs, long durationMs)
        {
            double pos = serverNowMs - startMs;
            if (pos < 0) return 0;
            return pos > durationMs ? durationMs : pos;
        }

        public static double LocalNowMs() => (DateTime.UtcNow - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalMilliseconds;
    }
}
