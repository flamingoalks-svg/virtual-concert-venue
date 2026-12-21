using System;
using System.Collections;
using UnityEngine;

namespace Vcv.Client
{
    /// <summary>
    /// Главный компонент клиента. Выполняет вход по билету, затем два раза в секунду
    /// запрашивает состояние зала (участники экземпляра, реакции, фаза и позиция показа),
    /// раз в несколько секунд проверяет синхронность показа у сервера и передаёт
    /// действия зрителя: переход между точками обзора, реакции и выход.
    /// </summary>
    public class HallClient : MonoBehaviour
    {
        [Tooltip("Адрес сервера; в сборке WebGL, открытой с сервера, берётся адрес страницы")]
        public string serverUrl = "http://localhost:8090";
        public float pollInterval = 0.5f;
        public float syncInterval = 3f;

        public HallUI ui;
        public ViewpointController viewpoints;
        public PlaybackSync playback;
        public AvatarManager avatars;

        public bool InHall => token != null;

        private ApiClient api;
        private readonly ClockSync clock = new ClockSync();
        private EnterResponse session;
        private string token;
        private string myLabel;
        private long lastSeq;
        private bool polling;
        private float nextSync;

        private void Start()
        {
            api = new ApiClient(ResolveServerUrl());
            ui.EnterClicked += () => StartCoroutine(EnterRoutine());
            ui.ViewpointClicked += id => MoveTo(id);
            ui.ReactionClicked += type => React(type);
            ui.LeaveClicked += () => StartCoroutine(LeaveRoutine("Вы вышли из зала"));
            viewpoints.Changed += vp => ui.MarkViewpoint(vp.id);
            PrefillFromUrl();
        }

        private void Update()
        {
            if (!InHall || !clock.HasEstimate) return;
            double serverNow = clock.ServerNowMs(ClockSync.LocalNowMs());
            double pos = ClockSync.PositionMs(serverNow, session.startMs, session.durationMs);
            string phase = serverNow < session.startMs ? Phases.BeforeStart
                : serverNow >= session.startMs + session.durationMs ? Phases.Ended : Phases.Playing;
            playback.Tick(phase, pos / 1000.0);
            if (phase == Phases.Playing && Time.time >= nextSync)
            {
                nextSync = Time.time + syncInterval;
                StartCoroutine(api.Sync(token, playback.ClientPositionMs, r =>
                {
                    if (r.seek) playback.SeekTo(r.targetMs);
                }, e => { }));
            }
            ui.SetStatus(StatusText(phase, serverNow));
        }

        /// <summary>Переход к следующей точке обзора (кнопка контроллера в VR).</summary>
        public void NextViewpoint()
        {
            if (!InHall || viewpoints.Viewpoints.Count == 0) return;
            int i = (IndexOfCurrent() + 1) % viewpoints.Viewpoints.Count;
            MoveTo(viewpoints.Viewpoints[i].id);
        }

        public void React(string type)
        {
            if (!InHall) return;
            // собственная реакция показывается сразу, а при следующем опросе пропускается
            StartCoroutine(api.React(token, type, r => avatars.ShowReaction(r, true),
                e => ui.SetInfo("Реакция не отправлена: " + e)));
        }

        private void MoveTo(long viewpointId)
        {
            if (!InHall) return;
            viewpoints.Show(viewpointId);
            StartCoroutine(api.MoveTo(token, viewpointId, e => ui.SetInfo("Не удалось сменить точку обзора: " + e)));
        }

        private IEnumerator EnterRoutine()
        {
            string ev = ui.eventInput.text.Trim();
            string code = ui.codeInput.text.Trim();
            string email = ui.emailInput.text.Trim();
            if (ev.Length == 0 || code.Length == 0 || email.Length == 0)
            {
                ui.ShowEntry("Укажите мероприятие, код билета и email покупателя");
                yield break;
            }
            ui.ShowBusy("Проверка билета…");
            EnterResponse resp = null;
            string error = null;
            double sent = ClockSync.LocalNowMs();
            yield return api.Enter(ev, code, email, r => resp = r, e => error = e);
            if (error != null)
            {
                ui.ShowEntry("Ошибка: " + error);
                yield break;
            }
            if (!resp.admitted)
            {
                ui.ShowEntry("Вход не выполнен: " + resp.message);
                yield break;
            }
            clock.AddSample(resp.serverTimeMs, sent, ClockSync.LocalNowMs());
            session = resp;
            token = resp.token;
            myLabel = resp.label;
            lastSeq = 0;
            viewpoints.SetViewpoints(resp.viewpoints);
            ui.ShowHall(resp.eventTitle, viewpoints.Viewpoints);
            viewpoints.Show(resp.viewpointId);
            // звук берётся из дорожки этого мероприятия, а не из файла, встроенного в сборку
            playback.Configure(api.Absolute(resp.recordingUrl),
                string.IsNullOrEmpty(resp.audioUrl) ? null : api.Absolute(resp.audioUrl));
            ui.SetInfo(resp.message + ". Вы — " + resp.label + ", экземпляр зала " + resp.instanceNumber);
            if (!polling) StartCoroutine(PollRoutine());
        }

        private IEnumerator PollRoutine()
        {
            polling = true;
            int failures = 0;
            while (InHall)
            {
                HallStateResponse state = null;
                string error = null;
                double sent = ClockSync.LocalNowMs();
                yield return api.State(token, lastSeq, s => state = s, e => error = e);
                if (!InHall) break;
                if (error != null)
                {
                    failures++;
                    ui.SetInfo("Нет связи с сервером (" + error + "), повтор…");
                    if (failures >= 20)
                    {
                        // сервер закроет сеанс по таймауту; зритель может войти заново
                        EndSession("Связь с сервером потеряна. Войдите в зал снова.");
                        break;
                    }
                }
                else
                {
                    failures = 0;
                    clock.AddSample(state.serverTimeMs, sent, ClockSync.LocalNowMs());
                    Apply(state);
                }
                yield return new WaitForSeconds(pollInterval);
            }
            polling = false;
        }

        private void Apply(HallStateResponse s)
        {
            if (!s.open)
            {
                EndSession(string.IsNullOrEmpty(s.closedReason) ? "Сеанс закрыт" : "Сеанс закрыт: " + s.closedReason);
                return;
            }
            avatars.UpdateParticipants(s.participants);
            if (s.reactions != null)
            {
                foreach (var r in s.reactions)
                {
                    if (r.seq <= lastSeq || r.label == myLabel) continue;
                    avatars.ShowReaction(r, false);
                }
            }
            lastSeq = Math.Max(lastSeq, s.lastSeq);
            ui.SetInfo("Экземпляр зала " + s.instanceNumber + ": " + s.instanceViewers + " зрит. · всего на мероприятии: "
                + s.totalViewers);
        }

        private IEnumerator LeaveRoutine(string message)
        {
            if (!InHall) yield break;
            string t = token;
            EndSession(message);
            yield return api.Leave(t, e => { });
        }

        private void EndSession(string message)
        {
            token = null;
            playback.Stop();
            avatars.Clear();
            ui.ShowEntry(message);
        }

        private void OnApplicationQuit()
        {
            if (InHall) StartCoroutine(api.Leave(token, e => { }));
        }

        private string StatusText(string phase, double serverNowMs)
        {
            if (phase == Phases.BeforeStart)
            {
                var left = TimeSpan.FromMilliseconds(session.startMs - serverNowMs);
                return "До начала показа: " + (int)left.TotalMinutes + ":" + left.Seconds.ToString("00");
            }
            if (phase == Phases.Ended) return "Показ завершён";
            var pos = TimeSpan.FromSeconds(playback.ExpectedPositionSec);
            return "Идёт показ: " + (int)pos.TotalMinutes + ":" + pos.Seconds.ToString("00")
                + " · точность часов ±" + Math.Round(clock.UncertaintyMs) + " мс";
        }

        private int IndexOfCurrent()
        {
            var cur = viewpoints.Current;
            for (int i = 0; i < viewpoints.Viewpoints.Count; i++)
            {
                if (cur != null && viewpoints.Viewpoints[i].id == cur.id) return i;
            }
            return -1;
        }

        private string ResolveServerUrl()
        {
            string page = Application.absoluteURL;
            if (!string.IsNullOrEmpty(page) && page.StartsWith("http"))
            {
                var uri = new Uri(page);
                return uri.GetLeftPart(UriPartial.Authority);
            }
            return serverUrl;
        }

        /// <summary>Ссылка со страницы покупки: /client/index.html?event=E1&amp;ticket=T-...&amp;email=... заполняет поля входа.</summary>
        private void PrefillFromUrl()
        {
            string page = Application.absoluteURL;
            if (string.IsNullOrEmpty(page) || !page.Contains("?")) return;
            foreach (var pair in page.Substring(page.IndexOf('?') + 1).Split('&'))
            {
                var kv = pair.Split('=');
                if (kv.Length != 2) continue;
                string v = Uri.UnescapeDataString(kv[1]);
                if (kv[0] == "event") ui.eventInput.text = v;
                if (kv[0] == "ticket") ui.codeInput.text = v;
                if (kv[0] == "email") ui.emailInput.text = v;
            }
        }
    }
}
