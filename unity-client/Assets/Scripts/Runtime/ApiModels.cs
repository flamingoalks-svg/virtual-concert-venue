using System;

namespace Vcv.Client
{
    // Ответы HTTP API сервера (ru.mirea.vcv.app.http.ApiServer). Имена полей совпадают
    // с ключами JSON, поэтому ответы разбираются стандартным JsonUtility.

    [Serializable]
    public class ViewpointDto
    {
        public long id;
        public string title;
        public string panorama;
        public int order;
        public float x;
        public float y;
        public float z;
    }

    [Serializable]
    public class EnterResponse
    {
        public bool admitted;
        public string result;
        public string message;
        public string token;
        public string label;
        public int instanceNumber;
        public long viewpointId;
        public string eventTitle;
        public long startMs;
        public long durationMs;
        public string recordingUrl;
        public string audioUrl;
        public long serverTimeMs;
        public ViewpointDto[] viewpoints;
    }

    [Serializable]
    public class ParticipantDto
    {
        public string label;
        public long viewpointId;
        public bool self;
    }

    [Serializable]
    public class ReactionDto
    {
        public long seq;
        public string label;
        public long viewpointId;
        public string type;
        public long atMs;
    }

    [Serializable]
    public class HallStateResponse
    {
        public long serverTimeMs;
        public string phase;
        public long positionMs;
        public long durationMs;
        public int instanceNumber;
        public int instanceViewers;
        public int totalViewers;
        public ParticipantDto[] participants;
        public ReactionDto[] reactions;
        public long lastSeq;
        public bool open;
        public string closedReason;
    }

    [Serializable]
    public class SyncResponse
    {
        public bool seek;
        public long targetMs;
        public long serverTimeMs;
    }

    [Serializable]
    public class ErrorResponse
    {
        public string error;
    }

    /// <summary>Фазы показа, как их передаёт сервер (PlaybackPhase).</summary>
    public static class Phases
    {
        public const string BeforeStart = "BEFORE_START";
        public const string Playing = "PLAYING";
        public const string Ended = "ENDED";
    }

    /// <summary>Типы реакций (таблица 1.3 отчёта).</summary>
    public static class ReactionTypes
    {
        public const string Applause = "APPLAUSE";
        public const string Lightstick = "LIGHTSTICK";
    }
}
