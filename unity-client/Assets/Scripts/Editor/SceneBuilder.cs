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
    /// Панорамы — зал SHIOSAI сайта ORBIT (сцена Blender, камеры в web/tour.js). Координаты
    /// камер совпадают с точками обзора db/seed.sql при переходе осей Blender → Unity:
    /// x = −X, y = Z, z = −Y; поэтому экран сцены ставится один раз в мировых координатах
    /// и совпадает с экраном на панораме из любой точки обзора.
    /// </summary>
    public static class SceneBuilder
    {
        private const string MaterialsDir = "Assets/Materials";
        private const string ScenePath = "Assets/Scenes/Hall.unity";
        private const string WebXrRigPrefab = "Packages/com.de-panther.webxr-interactions/Runtime/Prefabs/WebXRCameraSet.prefab";

        // экран сцены SHIOSAI (метры): плоскость Y = 5,54 м в Blender, ширина 9,84 м, высота 5,535 м,
        // центр на высоте 5,91 м — те же числа, что в шейдере зала 360° на сайте (web/tour.js)
        private static readonly Vector3 ScreenCenter = new Vector3(0f, 5.91f, -5.54f);
        private static readonly Vector2 ScreenSize = new Vector2(9.84f, 5.535f);
        private static readonly Vector3 StageAudioPosition = new Vector3(0f, 3f, -4f);
        // центр панорамы сайта смотрит на сцену (−Z), а у Skybox/Panoramic центр — +X
        private const float PanoramaRotation = 270f;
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
            AssetDatabase.Refresh();
            EnsureUrp();
            ConfigureImports();
            Directory.CreateDirectory(MaterialsDir);
            Directory.CreateDirectory("Assets/Scenes");

            var scene = EditorSceneManager.NewScene(NewSceneSetup.EmptyScene, NewSceneMode.Single);
            // свойства задаются до сохранения материала: изменения уже сохранённого ассета
            // терялись после перезагрузки скриптов, и панорама в сборке была повёрнута на 90°
            var sky = new Material(Shader.Find("Skybox/Panoramic"));
            sky.SetFloat("_Mapping", 1f);      // широта — долгота
            sky.SetFloat("_ImageType", 0f);    // 360°
            sky.SetFloat("_Rotation", PanoramaRotation);
            sky.SetTexture("_MainTex", Resources.Load<Texture2D>("Panoramas/pano_stage"));
            var skybox = SaveMaterial(sky, "Skybox");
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
            viewpoints.aimPoint = ScreenCenter;
            viewpoints.panoramaRotation = PanoramaRotation;
            var sync = client.AddComponent<PlaybackSync>();
            sync.video = playback;
            sync.stageAudio = stageAudio;
            sync.screen = playback.GetComponent<Renderer>();
            var avatars = client.AddComponent<AvatarManager>();
            avatars.viewpoints = viewpoints;
            avatars.avatarMaterial = SaveMaterial(LitMaterial(new Color(0.62f, 0.8f, 1f)), "Avatar");
            avatars.glowMaterial = SaveMaterial(UnlitMaterial(Color.white, null), "Glow");
            avatars.selfAnchor = Camera.main != null ? Camera.main.transform : rig.transform;
            var hall = client.AddComponent<HallClient>();
            hall.viewpoints = viewpoints;
            hall.playback = sync;
            hall.avatars = avatars;
            hall.ui = CreateUi();
            AddVrControls(client, hall, look, cameraRoot);

            ConfigurePlayer();
            EditorUtility.SetDirty(skybox);
            AssetDatabase.SaveAssets();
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

            // элементы интерфейса в стиле сайта: скруглённые плашки растягиваются без искажения углов
            foreach (var guid in AssetDatabase.FindAssets("t:Texture2D", new[] { "Assets/Resources/UI" }))
            {
                var path = AssetDatabase.GUIDToAssetPath(guid);
                var ti = (TextureImporter)AssetImporter.GetAtPath(path);
                string name = Path.GetFileNameWithoutExtension(path);
                ti.textureType = TextureImporterType.Sprite;
                ti.spriteImportMode = SpriteImportMode.Single;
                ti.mipmapEnabled = false;
                ti.alphaIsTransparency = true;
                ti.wrapMode = TextureWrapMode.Clamp;
                ti.maxTextureSize = 2048;
                ti.spriteBorder = name.StartsWith("field") ? new Vector4(12, 12, 12, 12)
                    : name.StartsWith("card") || name.StartsWith("pill") ? new Vector4(31, 31, 31, 31)
                    : Vector4.zero;
                ti.SaveAndReimport();
            }

            // шрифты сайта; знаков, которых в них нет (№, стрелки), DejaVu Sans
            var dejavu = AssetDatabase.LoadAssetAtPath<Font>("Assets/Resources/Fonts/DejaVuSans.ttf");
            foreach (var font in new[] { "Manrope-Regular", "Oswald-Bold", "SpaceGrotesk-Bold" })
            {
                if (!(AssetImporter.GetAtPath("Assets/Resources/Fonts/" + font + ".ttf") is TrueTypeFontImporter fi)) continue;
                fi.includeFontData = true;
                if (dejavu != null) fi.fontReferences = new[] { dejavu };
                fi.SaveAndReimport();
            }
        }

        private static void ConfigurePlayer()
        {
            PlayerSettings.runInBackground = true;
            PlayerSettings.colorSpace = ColorSpace.Linear;   // требование пакета WebXR Export
            PlayerSettings.WebGL.compressionFormat = WebGLCompressionFormat.Disabled;
            if (Directory.Exists("Assets/WebGLTemplates/ORBIT"))
            {
                // страница в стиле сайта: зал на весь экран, загрузка с логотипом ORBIT, кнопка VR
                PlayerSettings.WebGL.template = "PROJECT:ORBIT";
            }
            else if (Directory.Exists("Assets/WebGLTemplates/WebXR2020"))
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
            // дорожку задаёт мероприятие: клиент загружает её при входе (PlaybackSync.Configure)
            stageAudio.playOnAwake = false;
            stageAudio.spatialBlend = 1f;
            stageAudio.rolloffMode = AudioRolloffMode.Logarithmic;
            stageAudio.minDistance = 9f;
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

        // ---------- интерфейс в стиле сайта ORBIT ----------

        private static Sprite UiSprite(string name) => Resources.Load<Sprite>("UI/" + name);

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
            var root = canvasGo.transform;
            var ui = canvasGo.AddComponent<HallUI>();

            // ---- экран входа: ночной залив с сайта и карточка, как окно «Вход» ----
            var entry = Node(root, "Вход");
            Stretch(entry);
            var bay = Img(entry, "Фон", UiSprite("bay"), Color.white, false);
            Stretch(bay.rectTransform);
            var fitter = bay.gameObject.AddComponent<AspectRatioFitter>();
            fitter.aspectMode = AspectRatioFitter.AspectMode.EnvelopeParent;
            fitter.aspectRatio = 1.6f;
            Stretch(Img(entry, "Затемнение", null, new Color(0.012f, 0.04f, 0.12f, 0.55f), false).rectTransform);
            Fade(entry, false, 330, 0.95f);
            Header(entry);
            var nav = Txt(entry, "Виртуальный концертный клуб", UiFont.Get(), 15, OrbitStyle.Ink, TextAnchor.MiddleRight);
            Place(nav.rectTransform, new Vector2(1, 1), new Vector2(1, 0.5f), new Vector2(-64, -44), new Vector2(420, 30));

            var card = Img(entry, "Карточка", UiSprite("card"), OrbitStyle.Card, true);
            Place(card.rectTransform, new Vector2(0.5f, 0.5f), new Vector2(0.5f, 0.5f), new Vector2(0, -14), new Vector2(560, 610));
            Outline(card.transform, "card_line", 1f);
            var c = card.transform;
            Line(c, "ORBIT   /   ARENA", UiFont.Get(), 12, OrbitStyle.Muted, 262, 24);
            Line(c, "ВХОД В ЗАЛ", UiFont.Display(), 60, OrbitStyle.Ink, 204, 76);
            Line(c, "Код билета — в личном кабинете на сайте ORBIT", UiFont.Get(), 15, OrbitStyle.Muted, 152, 26);
            Line(c, "Концерт", UiFont.Get(), 15, OrbitStyle.Ink, 112, 24);
            ui.eventInput = Field(c, "например, E1", 80);
            Line(c, "Код билета", UiFont.Get(), 15, OrbitStyle.Ink, 34, 24);
            ui.codeInput = Field(c, "T-XXXXXXXX", 2);
            Line(c, "Почта покупателя", UiFont.Get(), 15, OrbitStyle.Ink, -44, 24);
            ui.emailInput = Field(c, "name@example.org", -76);
            ui.enterButton = Pill(c, "Войти в зал", true, new Vector2(0.5f, 0.5f), new Vector2(0, -154), new Vector2(480, 54));
            ui.entryStatus = Line(c, "", UiFont.Get(), 15, OrbitStyle.Lilac, -225, 52);
            ui.entryStatus.alignment = TextAnchor.UpperCenter;
            ui.entryPanel = entry.gameObject;

            // ---- зал: заголовок слева сверху, точки обзора внизу по центру, как в разделе «Зал 360°» ----
            var hall = Node(root, "Зал");
            Stretch(hall);
            Fade(hall, true, 250, 0.85f);
            Fade(hall, false, 230, 0.9f);
            Header(hall);
            var crumb = Txt(hall, "КОНЦЕРТНЫЙ ЗАЛ   /   360°", UiFont.Get(), 13, OrbitStyle.Muted, TextAnchor.MiddleLeft);
            Place(crumb.rectTransform, new Vector2(0, 1), new Vector2(0, 0.5f), new Vector2(64, -128), new Vector2(600, 22));
            ui.titleText = Txt(hall, "", UiFont.Display(), 58, OrbitStyle.Ink, TextAnchor.MiddleLeft);
            Place(ui.titleText.rectTransform, new Vector2(0, 1), new Vector2(0, 0.5f), new Vector2(64, -176), new Vector2(760, 74));
            Shade(ui.titleText);
            ui.infoText = Txt(hall, "", UiFont.Get(), 15, OrbitStyle.Ink, TextAnchor.MiddleLeft);
            Place(ui.infoText.rectTransform, new Vector2(0, 1), new Vector2(0, 0.5f), new Vector2(64, -226), new Vector2(760, 24));
            Shade(ui.infoText);
            ui.statusText = Txt(hall, "", UiFont.Get(), 16, OrbitStyle.Sea, TextAnchor.MiddleLeft);
            Place(ui.statusText.rectTransform, new Vector2(0, 1), new Vector2(0, 0.5f), new Vector2(64, -254), new Vector2(760, 26));
            Shade(ui.statusText);

            ui.leaveButton = Pill(hall, "Выйти из зала", false, new Vector2(1, 1), new Vector2(-64 - 82, -44), new Vector2(164, 48));

            var hint = Txt(hall, "Тяни, чтобы осмотреться", UiFont.Get(), 14, OrbitStyle.Muted, TextAnchor.MiddleLeft);
            Place(hint.rectTransform, new Vector2(0, 0), new Vector2(0, 0.5f), new Vector2(64, 56), new Vector2(260, 24));

            var views = Img(hall, "Точки обзора", OrbitStyle.Pill, OrbitStyle.Glass, true);
            views.pixelsPerUnitMultiplier = 64f / 54f;
            Place(views.rectTransform, new Vector2(0.5f, 0), new Vector2(0.5f, 0.5f), new Vector2(0, 56), new Vector2(420, 54));
            var line = Outline(views.transform, "pill_line", 64f / 54f);
            line.gameObject.AddComponent<LayoutElement>().ignoreLayout = true;
            var layout = views.gameObject.AddComponent<HorizontalLayoutGroup>();
            layout.padding = new RectOffset(5, 5, 5, 5);
            layout.spacing = 2;
            layout.childForceExpandWidth = false;
            layout.childForceExpandHeight = false;
            layout.childControlWidth = true;
            layout.childControlHeight = true;
            layout.childAlignment = TextAnchor.MiddleCenter;
            views.gameObject.AddComponent<ContentSizeFitter>().horizontalFit = ContentSizeFitter.FitMode.PreferredSize;
            ui.viewpointButtons = views.rectTransform;

            ui.lightstickButton = Pill(hall, "Световой жезл", false, new Vector2(1, 0), new Vector2(-64 - 82, 56), new Vector2(164, 48));
            ui.applauseButton = Pill(hall, "Аплодисменты", false, new Vector2(1, 0), new Vector2(-64 - 164 - 10 - 82, 56), new Vector2(164, 48));
            ui.hallPanel = hall.gameObject;
            return ui;
        }

        private static RectTransform Node(Transform parent, string name)
        {
            var go = new GameObject(name, typeof(RectTransform));
            go.transform.SetParent(parent, false);
            return go.GetComponent<RectTransform>();
        }

        private static void Place(RectTransform rt, Vector2 anchor, Vector2 pivot, Vector2 pos, Vector2 size)
        {
            rt.anchorMin = rt.anchorMax = anchor;
            rt.pivot = pivot;
            rt.anchoredPosition = pos;
            rt.sizeDelta = size;
        }

        private static Image Img(Transform parent, string name, Sprite sprite, Color color, bool sliced)
        {
            var go = new GameObject(name, typeof(RectTransform), typeof(Image));
            go.transform.SetParent(parent, false);
            var img = go.GetComponent<Image>();
            img.sprite = sprite;
            img.color = color;
            img.type = sliced ? Image.Type.Sliced : Image.Type.Simple;
            img.raycastTarget = false;
            return img;
        }

        /// <summary>Тонкая светлая обводка поверх плашки, как border в стилях сайта.</summary>
        private static Image Outline(Transform parent, string sprite, float multiplier)
        {
            var img = Img(parent, "Обводка", UiSprite(sprite), sprite == "card_line" ? OrbitStyle.Line : OrbitStyle.OutlineLine, true);
            img.pixelsPerUnitMultiplier = multiplier;
            Stretch(img.rectTransform);
            return img;
        }

        /// <summary>Затемнение у верхнего или нижнего края экрана, как градиент #venue:after на сайте.</summary>
        private static void Fade(Transform parent, bool top, float height, float alpha)
        {
            var c = OrbitStyle.Night;
            var img = Img(parent, top ? "Затемнение сверху" : "Затемнение снизу", UiSprite("fade"), new Color(c.r * 0.4f, c.g * 0.4f, c.b * 0.5f, alpha), false);
            // текстура fade.png непрозрачна сверху; для нижнего края она отражается
            var rt = img.rectTransform;
            rt.anchorMin = new Vector2(0, top ? 1 : 0);
            rt.anchorMax = new Vector2(1, top ? 1 : 0);
            rt.pivot = new Vector2(0.5f, 0.5f);
            rt.sizeDelta = new Vector2(0, height);
            rt.anchoredPosition = new Vector2(0, top ? -height / 2 : height / 2);
            rt.localScale = new Vector3(1, top ? 1 : -1, 1);
        }

        /// <summary>Логотип и название ORBIT в левом верхнем углу, как в шапке сайта.</summary>
        private static void Header(Transform parent)
        {
            var logo = Img(parent, "Логотип", UiSprite("logo"), Color.white, false);
            logo.preserveAspect = true;
            Place(logo.rectTransform, new Vector2(0, 1), new Vector2(0, 0.5f), new Vector2(52, -44), new Vector2(76, 60));
            var brand = Txt(parent, "ORBIT", UiFont.Brand(), 26, OrbitStyle.Ink, TextAnchor.MiddleLeft, FontStyle.Italic);
            Place(brand.rectTransform, new Vector2(0, 1), new Vector2(0, 0.5f), new Vector2(124, -44), new Vector2(160, 36));
        }

        private static Text Txt(Transform parent, string text, Font font, int size, Color color, TextAnchor align,
            FontStyle style = FontStyle.Normal)
        {
            var go = new GameObject("Текст", typeof(RectTransform), typeof(Text));
            go.transform.SetParent(parent, false);
            var t = go.GetComponent<Text>();
            t.font = font;
            t.text = text;
            t.fontSize = size;
            t.fontStyle = style;
            t.alignment = align;
            t.color = color;
            t.raycastTarget = false;
            t.horizontalOverflow = HorizontalWrapMode.Wrap;
            // длинная строка уменьшается по ширине поля, а не обрезается
            t.resizeTextForBestFit = true;
            t.resizeTextMinSize = 10;
            t.resizeTextMaxSize = size;
            return t;
        }

        /// <summary>Строка карточки входа: по левому краю, ширина 480, y — центр строки.</summary>
        private static Text Line(Transform card, string text, Font font, int size, Color color, float y, float height)
        {
            var t = Txt(card, text, font, size, color, TextAnchor.MiddleLeft);
            Place(t.rectTransform, new Vector2(0.5f, 0.5f), new Vector2(0.5f, 0.5f), new Vector2(0, y), new Vector2(480, height));
            return t;
        }

        private static void Shade(Text t)
        {
            var s = t.gameObject.AddComponent<Shadow>();
            s.effectColor = new Color(0, 0, 0, 0.6f);
            s.effectDistance = new Vector2(0, -2);
        }

        private static InputField Field(Transform card, string placeholder, float y)
        {
            var bg = Img(card, "Поле " + placeholder, UiSprite("field"), OrbitStyle.FieldFill, true);
            bg.raycastTarget = true;
            Place(bg.rectTransform, new Vector2(0.5f, 0.5f), new Vector2(0.5f, 0.5f), new Vector2(0, y), new Vector2(480, 46));
            Outline(bg.transform, "field_line", 1f).color = OrbitStyle.Line;
            var text = Txt(bg.transform, "", UiFont.Get(), 17, OrbitStyle.Ink, TextAnchor.MiddleLeft);
            text.resizeTextForBestFit = false;
            text.supportRichText = false;
            Place(text.rectTransform, new Vector2(0.5f, 0.5f), new Vector2(0.5f, 0.5f), Vector2.zero, new Vector2(450, 40));
            var ph = Txt(bg.transform, placeholder, UiFont.Get(), 17, OrbitStyle.Placeholder, TextAnchor.MiddleLeft);
            Place(ph.rectTransform, new Vector2(0.5f, 0.5f), new Vector2(0.5f, 0.5f), Vector2.zero, new Vector2(450, 40));
            var field = bg.gameObject.AddComponent<InputField>();
            field.targetGraphic = bg;
            field.textComponent = text;
            field.placeholder = ph;
            field.customCaretColor = true;
            field.caretColor = OrbitStyle.Sea;
            field.selectionColor = new Color(OrbitStyle.Sea.r, OrbitStyle.Sea.g, OrbitStyle.Sea.b, 0.35f);
            var colors = field.colors;
            colors.highlightedColor = new Color(1.12f, 1.12f, 1.15f);
            colors.selectedColor = new Color(1.15f, 1.15f, 1.2f);
            field.colors = colors;
            return field;
        }

        /// <summary>Кнопка-«таблетка»: бирюзовая (.action на сайте) или прозрачная с обводкой (.outline).</summary>
        private static Button Pill(Transform parent, string label, bool primary, Vector2 anchor, Vector2 pos, Vector2 size)
        {
            var img = Img(parent, "Кнопка " + label, OrbitStyle.Pill, Color.white, true);
            img.raycastTarget = true;
            img.pixelsPerUnitMultiplier = 64f / size.y;
            Place(img.rectTransform, anchor, new Vector2(0.5f, 0.5f), pos, size);
            if (!primary) Outline(img.transform, "pill_line", 64f / size.y);
            var btn = img.gameObject.AddComponent<Button>();
            var colors = btn.colors;
            colors.normalColor = primary ? OrbitStyle.Sea : OrbitStyle.Glass;
            colors.highlightedColor = primary ? OrbitStyle.SeaHover : new Color(0.1f, 0.22f, 0.42f, 0.8f);
            colors.pressedColor = primary ? OrbitStyle.Lilac : new Color(0.16f, 0.3f, 0.55f, 0.9f);
            colors.selectedColor = colors.normalColor;
            colors.disabledColor = primary ? new Color(OrbitStyle.Sea.r, OrbitStyle.Sea.g, OrbitStyle.Sea.b, 0.5f) : OrbitStyle.Glass;
            btn.colors = colors;
            var t = Txt(img.transform, label, UiFont.Get(), primary ? 18 : 15, primary ? OrbitStyle.Dark : OrbitStyle.Ink,
                TextAnchor.MiddleCenter, primary ? FontStyle.Bold : FontStyle.Normal);
            Stretch(t.rectTransform);
            return btn;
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
