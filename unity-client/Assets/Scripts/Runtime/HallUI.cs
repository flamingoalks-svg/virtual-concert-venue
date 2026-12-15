using System;
using System.Collections.Generic;
using UnityEngine;
using UnityEngine.UI;

namespace Vcv.Client
{
    /// <summary>
    /// Интерфейс клиента: экран входа (мероприятие, код билета, email и кнопка
    /// «Войти в зал») и панель зала (сведения о показе, точки обзора, реакции, выход).
    /// Объекты интерфейса создаёт редакторский скрипт VCV → Собрать сцену.
    /// </summary>
    public class HallUI : MonoBehaviour
    {
        [Header("Вход")]
        public GameObject entryPanel;
        public InputField eventInput;
        public InputField codeInput;
        public InputField emailInput;
        public Button enterButton;
        public Text entryStatus;

        [Header("Зал")]
        public GameObject hallPanel;
        public Text titleText;
        public Text infoText;
        public Text statusText;
        public RectTransform viewpointButtons;
        public Button applauseButton;
        public Button lightstickButton;
        public Button leaveButton;

        public event Action EnterClicked;
        public event Action<long> ViewpointClicked;
        public event Action<string> ReactionClicked;
        public event Action LeaveClicked;

        private readonly List<Button> vpButtons = new List<Button>();
        private Font font;

        private void Awake()
        {
            font = UiFont.Get();
            enterButton.onClick.AddListener(() => EnterClicked?.Invoke());
            applauseButton.onClick.AddListener(() => ReactionClicked?.Invoke(ReactionTypes.Applause));
            lightstickButton.onClick.AddListener(() => ReactionClicked?.Invoke(ReactionTypes.Lightstick));
            leaveButton.onClick.AddListener(() => LeaveClicked?.Invoke());
            ShowEntry("");
        }

        public void ShowEntry(string message)
        {
            entryPanel.SetActive(true);
            hallPanel.SetActive(false);
            entryStatus.text = message;
            enterButton.interactable = true;
        }

        public void ShowBusy(string message)
        {
            entryStatus.text = message;
            enterButton.interactable = false;
        }

        public void ShowHall(string title, IReadOnlyList<ViewpointDto> viewpoints)
        {
            entryPanel.SetActive(false);
            hallPanel.SetActive(true);
            titleText.text = title;
            foreach (var b in vpButtons) Destroy(b.gameObject);
            vpButtons.Clear();
            foreach (var vp in viewpoints)
            {
                vpButtons.Add(CreateButton(viewpointButtons, vp.title, vp.id));
            }
        }

        /// <summary>Выбранная точка обзора — бирюзовая «таблетка» с тёмной надписью, как на сайте.</summary>
        public void MarkViewpoint(long id)
        {
            foreach (var b in vpButtons)
            {
                bool on = b.GetComponent<ViewpointTag>().id == id;
                var colors = b.colors;
                colors.normalColor = on ? OrbitStyle.Sea : new Color(1f, 1f, 1f, 0f);
                colors.highlightedColor = on ? OrbitStyle.SeaHover : new Color(1f, 1f, 1f, 0.12f);
                colors.selectedColor = colors.normalColor; // иначе выбранная кнопка белая и надпись не видна
                b.colors = colors;
                var text = b.GetComponentInChildren<Text>();
                if (text != null)
                {
                    text.color = on ? OrbitStyle.Dark : OrbitStyle.Ink;
                    text.fontStyle = on ? FontStyle.Bold : FontStyle.Normal;
                }
            }
        }

        public void SetInfo(string info) => infoText.text = info;

        public void SetStatus(string status) => statusText.text = status;

        private Button CreateButton(RectTransform parent, string label, long id)
        {
            var go = new GameObject("Точка " + label, typeof(RectTransform), typeof(Image), typeof(Button),
                typeof(LayoutElement), typeof(ViewpointTag));
            go.transform.SetParent(parent, false);
            go.GetComponent<LayoutElement>().preferredHeight = 44;
            go.GetComponent<LayoutElement>().preferredWidth = 128;
            go.GetComponent<ViewpointTag>().id = id;
            var img = go.GetComponent<Image>();
            img.sprite = OrbitStyle.Pill;
            img.type = Image.Type.Sliced;
            img.pixelsPerUnitMultiplier = 64f / 44f;
            img.color = Color.white;
            var btn = go.GetComponent<Button>();
            var colors = btn.colors;
            colors.normalColor = new Color(1f, 1f, 1f, 0f);
            colors.highlightedColor = new Color(1f, 1f, 1f, 0.12f);
            colors.pressedColor = OrbitStyle.SeaHover;
            colors.selectedColor = colors.normalColor;
            btn.colors = colors;
            btn.onClick.AddListener(() => ViewpointClicked?.Invoke(id));
            var textGo = new GameObject("Текст", typeof(RectTransform), typeof(Text));
            textGo.transform.SetParent(go.transform, false);
            var rt = textGo.GetComponent<RectTransform>();
            rt.anchorMin = Vector2.zero;
            rt.anchorMax = Vector2.one;
            rt.offsetMin = rt.offsetMax = Vector2.zero;
            var text = textGo.GetComponent<Text>();
            text.text = label;
            text.font = font;
            text.fontSize = 16;
            text.alignment = TextAnchor.MiddleCenter;
            text.color = OrbitStyle.Ink;
            return btn;
        }
    }

    /// <summary>Идентификатор точки обзора, привязанный к кнопке.</summary>
    public class ViewpointTag : MonoBehaviour
    {
        public long id;
    }
}
