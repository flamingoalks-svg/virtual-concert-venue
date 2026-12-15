using UnityEngine;

namespace Vcv.Client
{
    /// <summary>
    /// Шрифты интерфейса — те же, что на сайте ORBIT: Manrope для текста, Oswald для
    /// заголовков, Space Grotesk для названия ORBIT. Шрифты лежат в ресурсах проекта:
    /// встроенный LegacyRuntime.ttf в сборке WebGL не содержит кириллицы. Если шрифта
    /// нет, используется DejaVu Sans; он же подставляет редкие знаки (№, стрелки).
    /// </summary>
    public static class UiFont
    {
        private static Font body, display, brand, fallback;

        /// <summary>Основной шрифт текста (Manrope).</summary>
        public static Font Get() => Load(ref body, "Fonts/Manrope-Regular");

        /// <summary>Шрифт крупных заголовков (Oswald Bold).</summary>
        public static Font Display() => Load(ref display, "Fonts/Oswald-Bold");

        /// <summary>Шрифт названия ORBIT (Space Grotesk Bold, только латиница).</summary>
        public static Font Brand() => Load(ref brand, "Fonts/SpaceGrotesk-Bold");

        private static Font Load(ref Font cached, string path)
        {
            if (cached != null) return cached;
            cached = Resources.Load<Font>(path);
            if (cached == null) cached = Fallback();
            return cached;
        }

        private static Font Fallback()
        {
            if (fallback == null) fallback = Resources.Load<Font>("Fonts/DejaVuSans");
            if (fallback == null) fallback = Resources.GetBuiltinResource<Font>("LegacyRuntime.ttf");
            return fallback;
        }
    }

    /// <summary>Цвета и элементы оформления сайта ORBIT (server/src/main/resources/web/style.css).</summary>
    public static class OrbitStyle
    {
        public static readonly Color Ink = Hex(0xF2, 0xEE, 0xE2);          // основной светлый текст
        public static readonly Color Sea = Hex(0x79, 0xF1, 0xFF);          // бирюзовый акцент
        public static readonly Color SeaHover = Hex(0xD6, 0xFC, 0xFF);
        public static readonly Color Lilac = Hex(0xA7, 0xDF, 0xFF);
        public static readonly Color Muted = Hex(0xC1, 0xCD, 0xE3);
        public static readonly Color Dark = Hex(0x00, 0x19, 0x36);         // текст на бирюзовой кнопке
        public static readonly Color Night = Hex(0x06, 0x12, 0x2B);        // фон страницы
        public static readonly Color Card = new Color(0.039f, 0.094f, 0.22f, 0.95f);
        public static readonly Color Line = new Color(0.675f, 0.8f, 1f, 0.29f);
        public static readonly Color OutlineLine = new Color(0.835f, 0.925f, 1f, 0.54f);
        public static readonly Color Glass = new Color(0.024f, 0.09f, 0.21f, 0.6f);
        public static readonly Color FieldFill = new Color(0.063f, 0.137f, 0.29f, 1f);
        public static readonly Color Placeholder = new Color(0.56f, 0.63f, 0.76f, 1f);

        private static Sprite pill, pillLine;

        public static Sprite Pill => pill != null ? pill : (pill = Resources.Load<Sprite>("UI/pill"));
        public static Sprite PillLine => pillLine != null ? pillLine : (pillLine = Resources.Load<Sprite>("UI/pill_line"));

        private static Color Hex(int r, int g, int b) => new Color(r / 255f, g / 255f, b / 255f, 1f);
    }
}
