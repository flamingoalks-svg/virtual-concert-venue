using System.Collections.Generic;
using UnityEngine;

namespace Vcv.Client
{
    /// <summary>
    /// Упрощённые аватары других зрителей экземпляра зала и их реакции. Список
    /// участников приходит с сервера при каждом опросе; аватар стоит рядом с точкой
    /// обзора, которую выбрал зритель. Реакции показываются над аватаром отправителя:
    /// аплодисменты — всплывающие искры, световой жезл — качающийся светящийся стержень.
    /// </summary>
    public class AvatarManager : MonoBehaviour
    {
        public ViewpointController viewpoints;
        public Material avatarMaterial;
        public Material glowMaterial;
        [Tooltip("Позиция камеры зрителя — для собственных реакций")]
        public Transform selfAnchor;

        private readonly Dictionary<string, GameObject> avatars = new Dictionary<string, GameObject>();
        private Font font;

        public int Count => avatars.Count;

        private void Awake()
        {
            font = UiFont.Get();
        }

        public void UpdateParticipants(ParticipantDto[] participants)
        {
            var alive = new HashSet<string>();
            if (participants != null)
            {
                foreach (var p in participants)
                {
                    if (p.self) continue;
                    alive.Add(p.label);
                    var vp = viewpoints.Find(p.viewpointId);
                    if (vp == null) continue;
                    if (!avatars.TryGetValue(p.label, out var go))
                    {
                        go = CreateAvatar(p.label);
                        avatars[p.label] = go;
                    }
                    AvatarLayout.Offset(p.label, out float dx, out float dz);
                    // y точки обзора — высота глаз (1,6 м над полом), центр капсулы — 0,9 м над полом
                    go.transform.position = new Vector3(vp.x + dx, vp.y - 0.7f, vp.z + dz);
                }
            }
            var gone = new List<string>();
            foreach (var kv in avatars)
            {
                if (!alive.Contains(kv.Key)) gone.Add(kv.Key);
            }
            foreach (var label in gone)
            {
                Destroy(avatars[label]);
                avatars.Remove(label);
            }
        }

        public void Clear()
        {
            foreach (var go in avatars.Values) Destroy(go);
            avatars.Clear();
        }

        public void ShowReaction(ReactionDto r, bool own)
        {
            Vector3 at;
            if (!own && avatars.TryGetValue(r.label, out var go))
            {
                at = go.transform.position + Vector3.up * 1.3f;
            }
            else if (selfAnchor != null)
            {
                at = selfAnchor.position + selfAnchor.forward * 1.2f - Vector3.up * 0.3f;
            }
            else
            {
                return;
            }
            if (r.type == ReactionTypes.Lightstick)
            {
                SpawnLightstick(at);
            }
            else
            {
                SpawnApplause(at);
            }
        }

        private GameObject CreateAvatar(string label)
        {
            var go = GameObject.CreatePrimitive(PrimitiveType.Capsule);
            go.name = "Аватар " + label;
            Destroy(go.GetComponent<Collider>());
            go.transform.localScale = new Vector3(0.5f, 0.9f, 0.5f);
            var r = go.GetComponent<Renderer>();
            if (avatarMaterial != null)
            {
                r.material = avatarMaterial;
                // оттенки от бирюзового до сиреневого — палитра сайта ORBIT
                float hue = 0.5f + (AvatarLayout.Fnv1a(label) % 360) / 360f * 0.28f;
                r.material.color = Color.HSVToRGB(hue, 0.42f, 1f);
            }
            var text = new GameObject("Подпись");
            text.transform.SetParent(go.transform, false);
            text.transform.localPosition = new Vector3(0, 1.35f, 0);
            text.transform.localScale = new Vector3(0.12f / 0.5f, 0.12f / 0.9f, 0.12f / 0.5f);
            var tm = text.AddComponent<TextMesh>();
            tm.text = label;
            tm.font = font;
            tm.fontSize = 48;
            tm.characterSize = 0.1f;
            tm.anchor = TextAnchor.MiddleCenter;
            tm.color = Color.white;
            text.GetComponent<MeshRenderer>().sharedMaterial = font.material;
            text.AddComponent<FaceCamera>();
            return go;
        }

        private void SpawnApplause(Vector3 at)
        {
            for (int i = 0; i < 6; i++)
            {
                var s = GameObject.CreatePrimitive(PrimitiveType.Sphere);
                Destroy(s.GetComponent<Collider>());
                s.transform.position = at + Random.insideUnitSphere * 0.25f;
                s.transform.localScale = Vector3.one * 0.08f;
                if (glowMaterial != null)
                {
                    var r = s.GetComponent<Renderer>();
                    r.material = glowMaterial;
                    r.material.color = new Color(1f, 0.85f, 0.3f);
                }
                s.AddComponent<FloatAndFade>().Init(Vector3.up * 0.8f + Random.insideUnitSphere * 0.3f, 1.2f, 0);
            }
        }

        private void SpawnLightstick(Vector3 at)
        {
            var stick = GameObject.CreatePrimitive(PrimitiveType.Cylinder);
            Destroy(stick.GetComponent<Collider>());
            stick.transform.position = at + Vector3.up * 0.3f;
            stick.transform.localScale = new Vector3(0.05f, 0.3f, 0.05f);
            if (glowMaterial != null)
            {
                var r = stick.GetComponent<Renderer>();
                r.material = glowMaterial;
                r.material.color = new Color(0.4f, 0.8f, 1f);
            }
            stick.AddComponent<FloatAndFade>().Init(Vector3.zero, 3f, 35f);
        }
    }

    /// <summary>Подпись аватара всегда повёрнута к камере зрителя.</summary>
    public class FaceCamera : MonoBehaviour
    {
        private void LateUpdate()
        {
            var cam = Camera.main;
            if (cam != null)
            {
                transform.rotation = Quaternion.LookRotation(transform.position - cam.transform.position);
            }
        }
    }

    /// <summary>Временный объект реакции: движется, качается и исчезает через заданное время.</summary>
    public class FloatAndFade : MonoBehaviour
    {
        private Vector3 velocity;
        private float life;
        private float swing;
        private float age;
        private Vector3 baseScale;

        public void Init(Vector3 velocity, float life, float swingDegrees)
        {
            this.velocity = velocity;
            this.life = life;
            swing = swingDegrees;
            baseScale = transform.localScale;
        }

        private void Update()
        {
            age += Time.deltaTime;
            transform.position += velocity * Time.deltaTime;
            if (swing > 0)
            {
                transform.rotation = Quaternion.Euler(0, 0, Mathf.Sin(age * 6f) * swing);
            }
            float k = Mathf.Clamp01(1 - age / life);
            transform.localScale = baseScale * (0.3f + 0.7f * k);
            if (age >= life) Destroy(gameObject);
        }
    }
}
