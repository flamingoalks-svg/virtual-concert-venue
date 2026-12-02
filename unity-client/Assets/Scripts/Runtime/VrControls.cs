#if VCV_WEBXR
using UnityEngine;
using WebXR;

namespace Vcv.Client
{
    /// <summary>
    /// Управление в режиме VR (пакет WebXR Export): курок — аплодисменты, кнопка захвата —
    /// световой жезл, кнопка A или нажатие стика — следующая точка обзора. На время
    /// сеанса VR осмотр мышью отключается: направление взгляда задаёт шлем.
    /// Компонент компилируется, только если в проекте установлен пакет com.de-panther.webxr
    /// (константа VCV_WEBXR задаётся в VCV.Client.asmdef).
    /// </summary>
    public class VrControls : MonoBehaviour
    {
        public HallClient client;
        public LookController look;
        public WebXRController leftController;
        public WebXRController rightController;

        private void OnEnable()
        {
            WebXRManager.OnXRChange += OnXRChange;
        }

        private void OnDisable()
        {
            WebXRManager.OnXRChange -= OnXRChange;
        }

        private void OnXRChange(WebXRState state, int viewsCount, Rect leftRect, Rect rightRect)
        {
            bool vr = state == WebXRState.VR;
            if (look != null)
            {
                look.enabled = !vr;
                if (vr)
                {
                    // в VR сохраняется только поворот вокруг вертикали, наклон задаёт шлем
                    var e = look.transform.localEulerAngles;
                    look.transform.localRotation = Quaternion.Euler(0, e.y, 0);
                }
            }
        }

        private void Update()
        {
            foreach (var c in new[] { leftController, rightController })
            {
                if (c == null || !c.isControllerActive) continue;
                if (c.GetButtonDown(WebXRController.ButtonTypes.Trigger)) client.React(ReactionTypes.Applause);
                if (c.GetButtonDown(WebXRController.ButtonTypes.Grip)) client.React(ReactionTypes.Lightstick);
                if (c.GetButtonDown(WebXRController.ButtonTypes.ButtonA)
                    || c.GetButtonDown(WebXRController.ButtonTypes.Thumbstick))
                {
                    client.NextViewpoint();
                }
            }
        }
    }
}
#endif
