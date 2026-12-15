using UnityEngine;

namespace Vcv.Client
{
    /// <summary>
    /// Шрифт интерфейса с кириллицей. Встроенный LegacyRuntime.ttf в сборке WebGL берёт
    /// глифы из системных шрифтов, а браузеру они недоступны — русский текст пропадал.
    /// Поэтому шрифт DejaVu Sans лежит в ресурсах проекта и попадает в сборку.
    /// </summary>
    public static class UiFont
    {
        private static Font cached;

        public static Font Get()
        {
            if (cached == null)
            {
                cached = Resources.Load<Font>("Fonts/DejaVuSans");
                if (cached == null)
                {
                    cached = Resources.GetBuiltinResource<Font>("LegacyRuntime.ttf");
                }
            }
            return cached;
        }
    }
}
