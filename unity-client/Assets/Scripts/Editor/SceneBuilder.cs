using System.IO;
using UnityEditor;
using UnityEditor.SceneManagement;
using UnityEngine;
using UnityEngine.EventSystems;
using UnityEngine.Rendering;
using UnityEngine.Rendering.Universal;
using UnityEngine.UI;
using UnityEngine.Video;
using Vcv.Client;

namespace Vcv.ClientEditor
{
    /// <summary>
    /// Сборка сцены клиента одной командой меню «VCV → Собрать сцену зала».
    /// Скрипт создаёт конвейер URP (если он ещё не назначен), материалы, сцену
    /// Assets/Scenes/Hall.unity со зрителем, экраном сцены, источником звука,
    /// интерфейсом и компонентами клиента, а также настраивает сборку WebGL.
    /// Координаты совпадают с панорамами (tools/make_panoramas.py) и точками обзора в db/seed.sql.
    /// </summary>
    public static class SceneBuilder
    {
        private const string MaterialsDir = "Assets/Materials";
        private const string ScenePath = "Assets/Scenes/Hall.unity";
        private const string WebXrRigPrefab = "Packages/com.de-panther.webxr-interactions/Runtime/Prefabs/WebXRCameraSet.prefab";

        // экран на стене за сценой (метры): совпадает с тёмным прямоугольником на панорамах
        private static readonly Vector3 ScreenCenter = new Vector3(0f, 5.125f, 0.05f);
        private static readonly Vector2 ScreenSize = new Vector2(12f, 6.75f);
        private static readonly Vector3 StageAudioPosition = new Vector3(0f, 3f, 2f);
        private static readonly Vector3 FirstViewpoint = new Vector3(0f, 1.6f, 5f);

        /// <summary>
        /// Сборка клиента для браузера в unity-client/Build/WebGL: этот каталог сервер
        /// раздаёт по адресу /client/ (переменная VCV_CLIENT_DIR).
        /// </summary>
        [MenuItem("VCV/Собрать WebGL")]
        public static void BuildWebGl()
        {
            const string scene = "Assets/Scenes/Hall.unity";
            if (!File.Exists(scene)) Build();
            var options = new BuildPlayerOptions
            {
                scenes = new[] { scene },
                locationPathName = "Build/WebGL",
                target = BuildTarget.WebGL,
                options = BuildOptions.None,
            };
            var report = BuildPipeline.BuildPlayer(options);
            var summary = report.summary;
            Debug.Log($"Сборка WebGL: {summary.result}, ошибок {summary.totalErrors}, " +
                      $"размер {summary.totalSize / (1024 * 1024)} МБ, время {summary.totalTime:mm\\:ss}, каталог {summary.outputPath}");
        }

        [MenuItem("VCV/Собрать сцену зала")]
        public static void Build()
        {
            EnsureUrp();
            ConfigureImports();
            Directory.CreateDirectory(MaterialsDir);
            Directory.CreateDirectory("Assets/Scenes");

            var scene = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
            var skybox = SaveMaterial(new Material(Shader.Find("Skybox/Panoramic")), "Skybox");
            skybox.SetFloat("_Mapping", 1f);      // широта — долгота
            skybox.SetFloat("_ImageType", 0f);    // 360°
            skybox.SetTexture("_MainTex", Resources.Load<Texture2D>("Panoramas/pano_stage"));
            RenderSettings.skybox = skybox;
            RenderSettings.ambientMode = AmbientMode.Skybox;

            var light = new GameObject("Освещение").AddComponent<Light>();
            light.type = LightType.Directional;
            light.intensity = 0.9f;
            light.transform.rotation = Quaternion.Euler(50f, 160f, 0f);

            // зритель: объект поворачивается мышью, камера внутри — шлемом в режиме VR
            var rig = new GameObject("Зритель");
            rig.transform.position = FirstViewpoint;
            var look = rig.AddComponent<LookController>();
            GameObject cameraRoot = CreateCamera(rig.transform);

            var playback = CreateStage(out var stageAudio);
            var client = new GameObject("Клиент");
            var viewpoints = client.AddComponent<ViewpointController>();
            viewpoints.rig = rig.transform;
            viewpoints.skybox = skybox;
            var sync = client.AddComponent<PlaybackSync>();
            sync.video = playback;
            sync.stageAudio = stageAudio;
            var avatars = client.AddComponent<AvatarManager>();
            avatars.viewpoints = viewpoints;
            avatars.avatarMaterial = SaveMaterial(LitMaterial(new Color(0.7f, 0.75f, 0.9f)), "Avatar");
            avatars.glowMaterial = SaveMaterial(UnlitMaterial(Color.white, null), "Glow");
            avatars.selfAnchor = Camera.main != null ? Camera.main.transform : rig.transform;
            var hall = client.AddComponent<HallClient>();
            hall.viewpoints = viewpoints;
            hall.playback = sync;
            hall.avatars = avatars;
            hall.ui = CreateUi();
            AddVrControls(client, hall, look, cameraRoot);

            ConfigurePlayer();
            EditorSceneManager.SaveScene(scene, ScenePath);
            EditorBuildSettings.scenes = new[] { new EditorBuildSettingsScene(ScenePath, true) };
            Debug.Log("Сцена собрана: " + ScenePath + ". Запустите сервер и нажмите Play.");
        }

        // ---------- конвейер рендеринга и импорт ресурсов ----------

        private static void EnsureUrp()
        {
            if (GraphicsSettings.defaultRenderPipeline != null) return;
            Directory.CreateDirectory("Assets/Settings");
            var data = ScriptableObject.CreateInstance<UniversalRendererData>();
            AssetDatabase.CreateAsset(data, "Assets/Settings/VCV_Renderer.asset");
            var asset = UniversalRenderPipelineAsset.Create(data);
            AssetDatabase.CreateAsset(asset, "Assets/Settings/VCV_URP.asset");
            GraphicsSettings.defaultRenderPipeline = asset;
            QualitySettings.renderPipeline = asset;
            AssetDatabase.SaveAssets();
            Debug.Log("Создан и назначен конвейер URP: Assets/Settings/VCV_URP.asset");
        }

        private static void ConfigureImports()
        {
            foreach (var guid in AssetDatabase.FindAssets("t:Texture2D", new[] { "Assets/Resources/Panoramas" }))
            {
                var path = AssetDatabase.GUIDToAssetPath(guid);
                var ti = (TextureImporter)AssetImporter.GetAtPath(path);
                ti.textureShape = TextureImporterShape.Texture2D;
                ti.maxTextureSize = 4096;
                ti.wrapModeU = TextureWrapMode.Repeat;
                ti.wrapModeV = TextureWrapMode.Clamp;
                ti.mipmapEnabled = false;   // без mip-уровней на шве панорамы не появляется линия
                ti.SaveAndReimport();
            }
            // звуковая дорожка: настройки импорта по умолчанию (предзагрузка включена) подходят для Web
        }

        private static void ConfigurePlayer()
        {
            PlayerSettings.runInBackground = true;
            PlayerSettings.colorSpace = ColorSpace.Linear;   // требование пакета WebXR Export
            PlayerSettings.WebGL.compressionFormat = WebGLCompressionFormat.Disabled;
            if (Directory.Exists("Assets/WebGLTemplates/WebXR2020"))
            {
                PlayerSettings.WebGL.template = "PROJECT:WebXR2020";
            }
            else
            {
                Debug.LogWarning("Шаблон WebXR не найден: выполните Window → WebXR → Copy WebGLTemplates и соберите сцену снова.");
            }
        }

        // ---------- объекты сцены ----------

        private static GameObject CreateCamera(Transform rig)
        {
            var prefab = AssetDatabase.LoadAssetAtPath<GameObject>(WebXrRigPrefab);
            GameObject root;
            if (prefab != null)
            {
                root = (GameObject)PrefabUtility.InstantiatePrefab(prefab, rig);
                root.transform.localPosition = Vector3.zero;
                root.transform.localRotation = Quaternion.identity;
            }
            else
            {
                Debug.LogWarning("Пакет WebXR Interactions не найден — создана обычная камера без режима VR.");
                root = new GameObject("Main Camera", typeof(Camera), typeof(AudioListener));
                root.tag = "MainCamera";
                root.transform.SetParent(rig, false);
            }
            foreach (var cam in root.GetComponentsInChildren<Camera>(true))
            {
                cam.clearFlags = CameraClearFlags.Skybox;
                cam.nearClipPlane = 0.05f;
                cam.farClipPlane = 200f;
                if (cam.CompareTag("MainCamera")) cam.fieldOfView = 70f;
            }
            return root;
        }

        private static VideoPlayer CreateStage(out AudioSource stageAudio)
        {
            var rt = new RenderTexture(1280, 720, 0) { name = "StageScreen" };
            AssetDatabase.CreateAsset(rt, MaterialsDir + "/StageScreen.renderTexture");
            var screen = GameObject.CreatePrimitive(PrimitiveType.Quad);
            screen.name = "Экран сцены";
            Object.DestroyImmediate(screen.GetComponent<Collider>());
            screen.transform.position = ScreenCenter;
            // лицевая сторона квада смотрит в −Z, зрители находятся в +Z
            screen.transform.rotation = Quaternion.Euler(0f, 180f, 0f);
            screen.transform.localScale = new Vector3(ScreenSize.x, ScreenSize.y, 1f);
            screen.GetComponent<Renderer>().sharedMaterial = SaveMaterial(UnlitMaterial(Color.white, rt), "Screen");
            var video = screen.AddComponent<VideoPlayer>();
            video.playOnAwake = false;
            video.renderMode = VideoRenderMode.RenderTexture;
            video.targetTexture = rt;
            video.source = VideoSource.Url;
            video.audioOutputMode = VideoAudioOutputMode.None;

            var audioGo = new GameObject("Звук сцены");
            audioGo.transform.position = StageAudioPosition;
            stageAudio = audioGo.AddComponent<AudioSource>();
            stageAudio.clip = Resources.Load<AudioClip>("Audio/performance_audio");
            stageAudio.playOnAwake = false;
            stageAudio.spatialBlend = 1f;
            stageAudio.rolloffMode = AudioRolloffMode.Logarithmic;
            stageAudio.minDistance = 6f;
            stageAudio.maxDistance = 60f;
            stageAudio.dopplerLevel = 0f;
            return video;
        }

        private static void AddVrControls(GameObject client, HallClient hall, LookController look, GameObject cameraRoot)
        {
#if VCV_WEBXR
            var vr = client.AddComponent<VrControls>();
            vr.client = hall;
            vr.look = look;
            foreach (var c in cameraRoot.GetComponentsInChildren<WebXR.WebXRController>(true))
            {
                if (c.hand == WebXR.WebXRControllerHand.LEFT) vr.leftController = c;
                else vr.rightController = c;
            }
#endif
        }

        // ---------- интерфейс ----------

        private static HallUI CreateUi()
        {
            var canvasGo = new GameObject("Интерфейс", typeof(Canvas), typeof(CanvasScaler), typeof(GraphicRaycaster));
            var canvas = canvasGo.GetComponent<Canvas>();
            canvas.renderMode = RenderMode.ScreenSpaceOverlay;
            var scaler = canvasGo.GetComponent<CanvasScaler>();
            scaler.uiScaleMode = CanvasScaler.ScaleMode.ScaleWithScreenSize;
            scaler.referenceResolution = new Vector2(1280, 720);
            scaler.matchWidthOrHeight = 0.5f;
            new GameObject("EventSystem", typeof(EventSystem), typeof(StandaloneInputModule));

            var ui = canvasGo.AddComponent<HallUI>();

            // экран входа
            var entry = Panel(canvasGo.transform, "Вход", new Vector2(0.5f, 0.5f), new Vector2(520, 430), Vector2.zero);
            Label(entry, "Виртуальная концертная площадка", 26, new Vector2(0, 175), new Vector2(480, 40), FontStyle.Bold);
            Label(entry, "Вход в зал по электронному билету", 17, new Vector2(0, 140), new Vector2(480, 28), FontStyle.Normal);
            ui.eventInput = MakeInput(entry, "Мероприятие (например, E1)", new Vector2(0, 85));
            ui.codeInput = MakeInput(entry, "Код билета (T-XXXXXXXX)", new Vector2(0, 30));
            ui.emailInput = MakeInput(entry, "Email покупателя", new Vector2(0, -25));
            ui.enterButton = MakeButton(entry, "Войти в зал", new Vector2(0, -90), new Vector2(240, 48));
            ui.entryStatus = Label(entry, "", 16, new Vector2(0, -160), new Vector2(480, 60), FontStyle.Normal);
            ui.entryPanel = entry.gameObject;

            // панель зала: сведения сверху слева и кнопки снизу
            var hallRoot = new GameObject("Зал", typeof(RectTransform));
            hallRoot.transform.SetParent(canvasGo.transform, false);
            Stretch(hallRoot.GetComponent<RectTransform>());
            var info = Panel(hallRoot.transform, "Сведения", new Vector2(0, 1), new Vector2(560, 110), new Vector2(290, -65));
            ui.titleText = Label(info, "", 20, new Vector2(0, 30), new Vector2(530, 30), FontStyle.Bold, TextAnchor.MiddleLeft);
            ui.infoText = Label(info, "", 15, new Vector2(0, 0), new Vector2(530, 26), FontStyle.Normal, TextAnchor.MiddleLeft);
            ui.statusText = Label(info, "", 15, new Vector2(0, -28), new Vector2(530, 26), FontStyle.Normal, TextAnchor.MiddleLeft);

            var bar = Panel(hallRoot.transform, "Кнопки", new Vector2(0.5f, 0), new Vector2(1200, 64), new Vector2(0, 42));
            var vpGo = new GameObject("Точки обзора", typeof(RectTransform), typeof(HorizontalLayoutGroup));
            vpGo.transform.SetParent(bar, false);
            var vpRt = vpGo.GetComponent<RectTransform>();
            vpRt.anchoredPosition = new Vector2(-270, 0);
            vpRt.sizeDelta = new Vector2(620, 44);
            var layout = vpGo.GetComponent<HorizontalLayoutGroup>();
            layout.spacing = 8;
            layout.childForceExpandWidth = false;
            layout.childControlWidth = true;
            layout.childControlHeight = true;
            ui.viewpointButtons = vpRt;
            ui.applauseButton = MakeButton(bar, "Аплодисменты", new Vector2(160, 0), new Vector2(170, 44));
            ui.lightstickButton = MakeButton(bar, "Световой жезл", new Vector2(345, 0), new Vector2(170, 44));
            ui.leaveButton = MakeButton(bar, "Выйти", new Vector2(520, 0), new Vector2(120, 44));
            ui.hallPanel = hallRoot;
            return ui;
        }

        private static RectTransform Panel(Transform parent, string name, Vector2 anchor, Vector2 size, Vector2 pos)
        {
            var go = new GameObject(name, typeof(RectTransform), typeof(Image));
            go.transform.SetParent(parent, false);
            var rt = go.GetComponent<RectTransform>();
            rt.anchorMin = rt.anchorMax = anchor;
            rt.sizeDelta = size;
            rt.anchoredPosition = pos;
            go.GetComponent<Image>().color = new Color(0.08f, 0.09f, 0.14f, 0.82f);
            return rt;
        }

        private static Text Label(Transform parent, string text, int size, Vector2 pos, Vector2 box, FontStyle style,
            TextAnchor align = TextAnchor.MiddleCenter)
        {
            var go = new GameObject("Текст", typeof(RectTransform), typeof(Text));
            go.transform.SetParent(parent, false);
            var rt = go.GetComponent<RectTransform>();
            rt.anchoredPosition = pos;
            rt.sizeDelta = box;
            var t = go.GetComponent<Text>();
            t.font = UiFont.Get();
            t.text = text;
            t.fontSize = size;
            t.fontStyle = style;
            t.alignment = align;
            t.color = Color.white;
            t.horizontalOverflow = HorizontalWrapMode.Wrap;
            // шрифт с кириллицей шире встроенного: длинная строка уменьшается, а не обрезается
            t.resizeTextForBestFit = true;
            t.resizeTextMinSize = 12;
            t.resizeTextMaxSize = size;
            return t;
        }

        private static InputField MakeInput(Transform parent, string placeholder, Vector2 pos)
        {
            var go = new GameObject("Поле " + placeholder, typeof(RectTransform), typeof(Image), typeof(InputField));
            go.transform.SetParent(parent, false);
            var rt = go.GetComponent<RectTransform>();
            rt.anchoredPosition = pos;
            rt.sizeDelta = new Vector2(420, 42);
            go.GetComponent<Image>().color = new Color(0.95f, 0.96f, 1f);
            var text = Label(go.transform, "", 18, Vector2.zero, new Vector2(400, 40), FontStyle.Normal, TextAnchor.MiddleLeft);
            text.color = new Color(0.1f, 0.1f, 0.15f);
            text.supportRichText = false;
            var ph = Label(go.transform, placeholder, 18, Vector2.zero, new Vector2(400, 40), FontStyle.Italic, TextAnchor.MiddleLeft);
            ph.color = new Color(0.45f, 0.47f, 0.55f);
            var field = go.GetComponent<InputField>();
            field.textComponent = text;
            field.placeholder = ph;
            return field;
        }

        private static Button MakeButton(Transform parent, string label, Vector2 pos, Vector2 size)
        {
            var go = new GameObject("Кнопка " + label, typeof(RectTransform), typeof(Image), typeof(Button));
            go.transform.SetParent(parent, false);
            var rt = go.GetComponent<RectTransform>();
            rt.anchoredPosition = pos;
            rt.sizeDelta = size;
            go.GetComponent<Image>().color = new Color(0.24f, 0.29f, 0.84f);
            Label(go.transform, label, 18, Vector2.zero, size, FontStyle.Bold);
            return go.GetComponent<Button>();
        }

        private static void Stretch(RectTransform rt)
        {
            rt.anchorMin = Vector2.zero;
            rt.anchorMax = Vector2.one;
            rt.offsetMin = rt.offsetMax = Vector2.zero;
        }

        // ---------- материалы ----------

        private static bool UrpActive => GraphicsSettings.currentRenderPipeline is UniversalRenderPipelineAsset;

        private static Material UnlitMaterial(Color color, Texture tex)
        {
            var m = new Material(Shader.Find(UrpActive ? "Universal Render Pipeline/Unlit" : "Unlit/Texture"));
            m.color = color;
            if (tex != null) m.mainTexture = tex;
            return m;
        }

        private static Material LitMaterial(Color color)
        {
            var m = new Material(Shader.Find(UrpActive ? "Universal Render Pipeline/Lit" : "Standard"));
            m.color = color;
            return m;
        }

        private static Material SaveMaterial(Material m, string name)
        {
            string path = MaterialsDir + "/" + name + ".mat";
            AssetDatabase.DeleteAsset(path);
            AssetDatabase.CreateAsset(m, path);
            return m;
        }
    }
}
