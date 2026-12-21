using System.Collections;
using UnityEngine;
using UnityEngine.Networking;
using UnityEngine.Video;

namespace Vcv.Client
{
    /// <summary>
    /// Синхронный показ записи (операция А4) на стороне клиента. Видео показывается
    /// на экране сцены без звука, а звуковая дорожка мероприятия (audioUrl, её выбирает
    /// организатор) загружается при входе и воспроизводится источником звука на сцене
    /// в режиме пространственного звука: на платформе Web Unity не поддерживает
    /// пространственный звук встроенной дорожки видео. Если у записи нет отдельной
    /// дорожки, звучит само видео, но без пространственного эффекта.
    /// Позиция берётся из оценки времени сервера; расхождение видео проверяет сервер
    /// (/api/hall/sync, порог 2 с), расхождение звука с видео выравнивается на клиенте.
    /// </summary>
    public class PlaybackSync : MonoBehaviour
    {
        public VideoPlayer video;
        public AudioSource stageAudio;
        [Tooltip("Допустимое расхождение звука и видео, с")]
        public float audioTolerance = 0.25f;

        public string Phase { get; private set; } = Phases.BeforeStart;
        public double ExpectedPositionSec { get; private set; }

        [Tooltip("Экран сцены: до начала показа скрыт, и видна сцена панорамы")]
        public Renderer screen;

        private bool videoReady;
        private bool audioReady;
        private bool prepared => videoReady && audioReady;
        private string url;
        private int configureId;

        /// <summary>Адрес загруженной дорожки или пояснение, что звучит видео (для проверки К5).</summary>
        public string AudioSourceInfo { get; private set; } = "";

        private void Start()
        {
            ClearScreen();
            ShowScreen(false);
        }

        private void ShowScreen(bool on)
        {
            if (screen != null && screen.enabled != on) screen.enabled = on;
        }

        /// <summary>
        /// Экран — текстура-ресурс, она хранит последний кадр прошлого показа.
        /// До начала нового показа экран очищается, чтобы не показывать чужую позицию записи.
        /// </summary>
        private void ClearScreen()
        {
            var rt = video != null ? video.targetTexture : null;
            if (rt == null) return;
            var previous = RenderTexture.active;
            RenderTexture.active = rt;
            GL.Clear(true, true, Color.black);
            RenderTexture.active = previous;
        }

        public void Configure(string recordingUrl, string audioUrl)
        {
            ClearScreen();
            url = recordingUrl;
            configureId++;
            videoReady = false;
            audioReady = audioUrl == null || stageAudio == null;
            if (stageAudio != null)
            {
                stageAudio.Stop();
                stageAudio.clip = null;
            }
            video.source = VideoSource.Url;
            video.url = recordingUrl;
            // своя дорожка есть — видео без звука; нет — звучит дорожка самого видео
            video.audioOutputMode = audioUrl != null ? VideoAudioOutputMode.None : VideoAudioOutputMode.Direct;
            AudioSourceInfo = audioUrl ?? "звук записи";
            video.playOnAwake = false;
            video.waitForFirstFrame = true;
            video.skipOnDrop = true;
            video.prepareCompleted -= OnPrepared;
            video.prepareCompleted += OnPrepared;
            video.errorReceived -= OnError;
            video.errorReceived += OnError;
            video.Prepare();
            if (stageAudio != null)
            {
                stageAudio.playOnAwake = false;
                stageAudio.loop = false;
                stageAudio.spatialBlend = 1f;
                if (audioUrl != null) StartCoroutine(LoadAudio(audioUrl, configureId));
            }
        }

        private static AudioType TypeOf(string audioUrl)
        {
            string u = audioUrl.ToLowerInvariant();
            if (u.EndsWith(".ogg")) return AudioType.OGGVORBIS;
            if (u.EndsWith(".wav")) return AudioType.WAV;
            if (u.EndsWith(".m4a")) return AudioType.ACC;
            return AudioType.MPEG;
        }

        private IEnumerator LoadAudio(string audioUrl, int id)
        {
            using (var req = UnityWebRequestMultimedia.GetAudioClip(audioUrl, TypeOf(audioUrl)))
            {
                yield return req.SendWebRequest();
                if (id != configureId) yield break; // зритель уже перешёл на другое мероприятие
                if (req.result != UnityWebRequest.Result.Success)
                {
                    Debug.LogWarning("Звуковая дорожка " + audioUrl + " не загружена: " + req.error + ". Звучит запись.");
                    video.audioOutputMode = VideoAudioOutputMode.Direct;
                    AudioSourceInfo = "звук записи (дорожка не загрузилась)";
                    audioReady = true;
                    yield break;
                }
                var clip = DownloadHandlerAudioClip.GetContent(req);
                clip.name = System.IO.Path.GetFileName(audioUrl);
                stageAudio.clip = clip;
                Debug.Log("Звуковая дорожка мероприятия: " + audioUrl + ", " + clip.length.ToString("0.0") + " с");
                audioReady = true;
            }
        }

        public void Stop()
        {
            if (video != null) video.Stop();
            if (stageAudio != null) stageAudio.Stop();
            ClearScreen();
            ShowScreen(false);
            Phase = Phases.BeforeStart;
        }

        /// <summary>Вызывается каждый кадр клиентом зала с ожидаемой позицией по времени сервера.</summary>
        public void Tick(string phase, double expectedSec)
        {
            Phase = phase;
            ExpectedPositionSec = expectedSec;
            ShowScreen(prepared && phase == Phases.Playing);
            if (!prepared) return;
            if (phase == Phases.Playing)
            {
                if (!video.isPlaying)
                {
                    video.time = expectedSec;
                    video.Play();
                }
                if (stageAudio != null && stageAudio.clip != null)
                {
                    double audioTarget = video.isPlaying ? video.time : expectedSec;
                    if (!stageAudio.isPlaying && audioTarget < stageAudio.clip.length)
                    {
                        stageAudio.time = (float)audioTarget;
                        stageAudio.Play();
                    }
                    else if (stageAudio.isPlaying && Mathf.Abs(stageAudio.time - (float)audioTarget) > audioTolerance)
                    {
                        stageAudio.time = Mathf.Min((float)audioTarget, stageAudio.clip.length - 0.01f);
                    }
                }
            }
            else
            {
                if (video.isPlaying) video.Pause();
                if (stageAudio != null && stageAudio.isPlaying) stageAudio.Pause();
                if (phase == Phases.BeforeStart && video.time > 0.01) video.time = 0;
            }
        }

        /// <summary>Текущая позиция видео в миллисекундах — передаётся серверу для проверки.</summary>
        public long ClientPositionMs => prepared ? (long)(video.time * 1000) : 0;

        /// <summary>Команда сервера: перемотать на позицию, вычисленную по его времени.</summary>
        public void SeekTo(long targetMs)
        {
            if (!prepared) return;
            video.time = targetMs / 1000.0;
            if (stageAudio != null && stageAudio.clip != null && stageAudio.isPlaying)
            {
                stageAudio.time = Mathf.Min(targetMs / 1000f, stageAudio.clip.length - 0.01f);
            }
        }

        private void OnPrepared(VideoPlayer source)
        {
            videoReady = true;
        }

        private void OnError(VideoPlayer source, string message)
        {
            Debug.LogWarning("Ошибка воспроизведения записи " + url + ": " + message);
        }
    }
}
