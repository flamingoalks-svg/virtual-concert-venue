using System;
using System.Collections.Generic;
using UnityEngine;

namespace Vcv.Client
{
    /// <summary>
    /// Точки обзора площадки. Точка — сферическая панорама зала, снятая из одного места:
    /// панорама выводится как фон сцены (skybox), а зритель переносится в координаты точки
    /// съёмки. Переход выполняется мгновенно (телепортация), как в виртуальном туре.
    /// </summary>
    public class ViewpointController : MonoBehaviour
    {
        [Tooltip("Объект, который переносится в точку обзора (родитель камеры)")]
        public Transform rig;
        [Tooltip("Материал Skybox/Panoramic")]
        public Material skybox;
        [Tooltip("Каталог панорам внутри Resources")]
        public string resourceFolder = "Panoramas";
        [Tooltip("Точка, на которую направляется взгляд после перехода (центр экрана сцены)")]
        public Vector3 aimPoint = new Vector3(0f, 5.91f, -5.54f);
        [Tooltip("Поворот панорам вокруг вертикали, градусы: центр панорамы зала SHIOSAI — направление на сцену (−Z)")]
        public float panoramaRotation = 270f;

        public event Action<ViewpointDto> Changed;

        public IReadOnlyList<ViewpointDto> Viewpoints => viewpoints;
        public ViewpointDto Current { get; private set; }

        private readonly List<ViewpointDto> viewpoints = new List<ViewpointDto>();
        private readonly Dictionary<string, Texture> cache = new Dictionary<string, Texture>();

        public void SetViewpoints(ViewpointDto[] list)
        {
            viewpoints.Clear();
            if (list != null) viewpoints.AddRange(list);
            viewpoints.Sort((a, b) => a.order.CompareTo(b.order));
        }

        public ViewpointDto Find(long id) => viewpoints.Find(v => v.id == id);

        public void Show(long viewpointId)
        {
            var vp = Find(viewpointId);
            if (vp == null) return;
            Current = vp;
            if (rig != null)
            {
                // y точки обзора — высота глаз; камера внутри объекта стоит на нулевой высоте
                rig.position = new Vector3(vp.x, vp.y, vp.z);
                // без шлема камера сразу смотрит на экран: из точки «У сцены» экран выше уровня глаз
                var look = rig.GetComponentInChildren<LookController>();
                if (look != null && look.isActiveAndEnabled) look.AimAt(aimPoint);
            }
            var tex = Panorama(vp.panorama);
            if (tex != null && skybox != null)
            {
                skybox.SetTexture("_MainTex", tex);
                skybox.SetFloat("_Rotation", panoramaRotation);
                RenderSettings.skybox = skybox;
                DynamicGI.UpdateEnvironment();
            }
            Changed?.Invoke(vp);
        }

        public void Next()
        {
            if (viewpoints.Count == 0) return;
            int i = Current == null ? 0 : (viewpoints.IndexOf(Current) + 1) % viewpoints.Count;
            Show(viewpoints[i].id);
        }

        private Texture Panorama(string file)
        {
            if (string.IsNullOrEmpty(file)) return null;
            string name = System.IO.Path.GetFileNameWithoutExtension(file);
            if (!cache.TryGetValue(name, out var tex))
            {
                tex = Resources.Load<Texture2D>(resourceFolder + "/" + name);
                if (tex == null) Debug.LogWarning("Не найдена панорама Resources/" + resourceFolder + "/" + name);
                cache[name] = tex;
            }
            return tex;
        }
    }
}
