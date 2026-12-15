using System;
using System.Collections;
using System.Collections.Generic;
using UnityEngine;
using UnityEngine.Networking;

namespace Vcv.Client
{
    /// <summary>
    /// Обращения к HTTP API сервера. Каждый запрос — сопрограмма, которая вызывает
    /// onOk с разобранным ответом или onError с текстом ошибки сервера или сети.
    /// Используется UnityWebRequest: в сборке WebGL он работает через fetch браузера.
    /// </summary>
    public class ApiClient
    {
        public string BaseUrl { get; }
        public float LastRoundTripSeconds { get; private set; }

        public ApiClient(string baseUrl)
        {
            BaseUrl = baseUrl.TrimEnd('/');
        }

        /// <summary>Абсолютная ссылка: относительные пути вида /media/... дополняются адресом сервера.</summary>
        public string Absolute(string url)
        {
            if (string.IsNullOrEmpty(url)) return url;
            return url.StartsWith("http://") || url.StartsWith("https://") ? url : BaseUrl + (url.StartsWith("/") ? "" : "/") + url;
        }

        public IEnumerator Enter(string eventId, string code, string email, Action<EnterResponse> onOk, Action<string> onError)
        {
            return Post("/api/hall/enter", new Dictionary<string, string>
            {
                { "eventId", eventId }, { "code", code }, { "email", email }
            }, onOk, onError);
        }

        public IEnumerator State(string token, long since, Action<HallStateResponse> onOk, Action<string> onError)
        {
            return Get("/api/hall/state?token=" + Esc(token) + "&since=" + since, onOk, onError);
        }

        public IEnumerator Sync(string token, long clientPosMs, Action<SyncResponse> onOk, Action<string> onError)
        {
            return Get("/api/hall/sync?token=" + Esc(token) + "&clientPosMs=" + clientPosMs, onOk, onError);
        }

        public IEnumerator MoveTo(string token, long viewpointId, Action<string> onError)
        {
            return Post<ErrorResponse>("/api/hall/viewpoint", new Dictionary<string, string>
            {
                { "token", token }, { "viewpointId", viewpointId.ToString() }
            }, _ => { }, onError);
        }

        public IEnumerator React(string token, string type, Action<ReactionDto> onOk, Action<string> onError)
        {
            return Post("/api/hall/reaction", new Dictionary<string, string>
            {
                { "token", token }, { "type", type }
            }, onOk, onError);
        }

        public IEnumerator Leave(string token, Action<string> onError)
        {
            return Post<ErrorResponse>("/api/hall/leave", new Dictionary<string, string> { { "token", token } },
                _ => { }, onError);
        }

        private IEnumerator Get<T>(string path, Action<T> onOk, Action<string> onError)
        {
            using (var req = UnityWebRequest.Get(BaseUrl + path))
            {
                yield return Send(req, onOk, onError);
            }
        }

        private IEnumerator Post<T>(string path, Dictionary<string, string> form, Action<T> onOk, Action<string> onError)
        {
            var wf = new WWWForm();
            foreach (var kv in form)
            {
                wf.AddField(kv.Key, kv.Value ?? "");
            }
            using (var req = UnityWebRequest.Post(BaseUrl + path, wf))
            {
                yield return Send(req, onOk, onError);
            }
        }

        private IEnumerator Send<T>(UnityWebRequest req, Action<T> onOk, Action<string> onError)
        {
            req.timeout = 10;
            float t0 = Time.realtimeSinceStartup;
            yield return req.SendWebRequest();
            LastRoundTripSeconds = Time.realtimeSinceStartup - t0;
            string text = req.downloadHandler != null ? req.downloadHandler.text : "";
            if (req.result == UnityWebRequest.Result.Success)
            {
                if (TryParse(text, out T value, out string parseError))
                {
                    onOk?.Invoke(value);
                }
                else
                {
                    onError?.Invoke("некорректный ответ сервера: " + parseError);
                }
                yield break;
            }
            string message = req.error;
            if (TryParse(text, out ErrorResponse err, out _) && err != null && !string.IsNullOrEmpty(err.error))
            {
                message = err.error;
            }
            onError?.Invoke(message);
        }

        private static bool TryParse<T>(string text, out T value, out string error)
        {
            value = default;
            error = null;
            if (string.IsNullOrEmpty(text) || !text.TrimStart().StartsWith("{"))
            {
                error = "пустой ответ";
                return false;
            }
            try
            {
                value = JsonUtility.FromJson<T>(text);
                return true;
            }
            catch (Exception e)
            {
                error = e.Message;
                return false;
            }
        }

        private static string Esc(string s) => UnityWebRequest.EscapeURL(s ?? "");
    }
}
