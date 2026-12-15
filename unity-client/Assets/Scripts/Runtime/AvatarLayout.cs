using System;

namespace Vcv.Client
{
    /// <summary>
    /// Расстановка аватаров вокруг точки обзора. В одной точке могут находиться десятки
    /// зрителей экземпляра, поэтому каждый получает постоянное смещение, вычисленное
    /// по его метке: у всех клиентов один и тот же зритель стоит на одном и том же месте.
    /// Класс не зависит от Unity и проверяется тестами EditMode.
    /// </summary>
    public static class AvatarLayout
    {
        public const float MinRadius = 0.9f;
        public const float MaxRadius = 2.6f;
        /// <summary>
        /// Аватары не ставятся в сектор ±60° вокруг направления на сцену (−Z):
        /// иначе сосед по точке обзора закрывает зрителю экран.
        /// </summary>
        public const double FreeSectorHalfAngle = Math.PI / 3;

        /// <summary>Смещение (dx, dz) в метрах относительно точки обзора.</summary>
        public static void Offset(string label, out float dx, out float dz)
        {
            uint h = Fnv1a(label ?? "");
            // направление на сцену — угол −90° (dz < 0); допустимы углы от −90°+60° до 270°−60°
            double start = -Math.PI / 2 + FreeSectorHalfAngle;
            double span = 2 * Math.PI - 2 * FreeSectorHalfAngle;
            double angle = start + (h & 0xFFFF) / 65536.0 * span;
            double r = MinRadius + ((h >> 16) & 0xFFFF) / 65536.0 * (MaxRadius - MinRadius);
            dx = (float)(Math.Cos(angle) * r);
            dz = (float)(Math.Sin(angle) * r);
        }

        /// <summary>Хеш FNV-1a: одинаков на всех платформах, в отличие от string.GetHashCode.</summary>
        public static uint Fnv1a(string s)
        {
            uint h = 2166136261;
            foreach (char c in s)
            {
                h ^= c;
                h *= 16777619;
            }
            return h;
        }
    }
}
