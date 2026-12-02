using UnityEngine;
using UnityEngine.EventSystems;

namespace Vcv.Client
{
    /// <summary>
    /// Осмотр зала без шлема: перетаскивание мышью или пальцем поворачивает зрителя.
    /// В режиме VR поворот головы задаёт шлем, а этот компонент отключается.
    /// </summary>
    public class LookController : MonoBehaviour
    {
        public float sensitivity = 0.2f;
        public float minPitch = -60f;
        public float maxPitch = 60f;
        [Tooltip("Начальный поворот: сцена находится в направлении −Z")]
        public float initialYaw = 180f;

        private float yaw;
        private float pitch;
        private Vector3 lastPos;
        private bool dragging;

        private void Start()
        {
            yaw = initialYaw;
            Apply();
        }

        private void Update()
        {
            if (Input.touchCount == 1)
            {
                var t = Input.GetTouch(0);
                if (t.phase == TouchPhase.Began)
                {
                    dragging = !OverUi(t.fingerId);
                    lastPos = t.position;
                }
                else if (dragging && t.phase == TouchPhase.Moved)
                {
                    Rotate(t.position - (Vector2)lastPos);
                    lastPos = t.position;
                }
                return;
            }
            if (Input.GetMouseButtonDown(0))
            {
                dragging = !OverUi(-1);
                lastPos = Input.mousePosition;
            }
            if (Input.GetMouseButtonUp(0)) dragging = false;
            if (dragging && Input.GetMouseButton(0))
            {
                Rotate(Input.mousePosition - lastPos);
                lastPos = Input.mousePosition;
            }
            float keys = (Input.GetKey(KeyCode.RightArrow) ? 1 : 0) - (Input.GetKey(KeyCode.LeftArrow) ? 1 : 0);
            if (keys != 0)
            {
                yaw += keys * 90f * Time.deltaTime;
                Apply();
            }
        }

        private void Rotate(Vector2 delta)
        {
            // зритель «тянет» панораму: движение вправо поворачивает взгляд влево
            yaw -= delta.x * sensitivity;
            pitch = Mathf.Clamp(pitch + delta.y * sensitivity, minPitch, maxPitch);
            Apply();
        }

        private void Apply()
        {
            transform.localRotation = Quaternion.Euler(pitch, yaw, 0);
        }

        private static bool OverUi(int pointerId)
        {
            return EventSystem.current != null && EventSystem.current.IsPointerOverGameObject(pointerId);
        }
    }
}
