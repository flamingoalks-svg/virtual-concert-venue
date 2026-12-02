using NUnit.Framework;

namespace Vcv.Client.Tests
{
    /// <summary>Тесты логики клиента, не зависящей от сцены: оценка времени сервера и расстановка аватаров.</summary>
    public class ClientLogicTests
    {
        [Test]
        public void ClockOffsetIsEstimatedFromHalfRoundTrip()
        {
            var c = new ClockSync();
            // сервер на 5 с впереди; запрос шёл 100 мс, ответ сформирован посередине
            c.AddSample(serverTimeMs: 1_005_050, localSentMs: 1_000_000, localReceivedMs: 1_000_100);
            Assert.AreEqual(5000, c.OffsetMs, 0.001);
            Assert.AreEqual(50, c.UncertaintyMs, 0.001);
            Assert.AreEqual(1_007_000, c.ServerNowMs(1_002_000), 0.001);
        }

        [Test]
        public void FasterResponseReplacesSlowerEstimate()
        {
            var c = new ClockSync();
            c.AddSample(1_005_400, 1_000_000, 1_000_800);   // задержка 800 мс, оценка 5000
            c.AddSample(1_006_020, 1_001_000, 1_001_040);   // задержка 40 мс, оценка 5000
            Assert.AreEqual(20, c.UncertaintyMs, 0.001);
            c.AddSample(1_009_900, 1_004_000, 1_005_000);   // медленный ответ не портит оценку
            Assert.AreEqual(5000, c.OffsetMs, 0.001);
        }

        [Test]
        public void PositionIsClampedToRecording()
        {
            Assert.AreEqual(0, ClockSync.PositionMs(900, 1000, 180_000));
            Assert.AreEqual(42_000, ClockSync.PositionMs(43_000, 1000, 180_000));
            Assert.AreEqual(180_000, ClockSync.PositionMs(500_000, 1000, 180_000));
        }

        [Test]
        public void AvatarOffsetIsStableAndWithinRing()
        {
            AvatarLayout.Offset("Зритель 7", out float x1, out float z1);
            AvatarLayout.Offset("Зритель 7", out float x2, out float z2);
            Assert.AreEqual(x1, x2);
            Assert.AreEqual(z1, z2);
            for (int i = 0; i < 200; i++)
            {
                AvatarLayout.Offset("Зритель " + i, out float x, out float z);
                float r = (float)System.Math.Sqrt(x * x + z * z);
                Assert.That(r, Is.InRange(AvatarLayout.MinRadius - 0.001f, AvatarLayout.MaxRadius + 0.001f));
                // сосед не стоит между зрителем и сценой: угол от направления −Z не меньше 60°
                double fromStage = System.Math.Acos(-z / r);
                Assert.That(fromStage, Is.GreaterThanOrEqualTo(AvatarLayout.FreeSectorHalfAngle - 1e-4));
            }
        }
    }
}
