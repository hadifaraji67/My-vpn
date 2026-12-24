using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Threading;
using System.Threading.Tasks;

namespace MyVpnWin
{
    internal sealed class SmartResult
    {
        public int Index;
        public string Link;
        public string Ip;
        public int SpeedKbps;
    }

    internal static class NodeTester
    {
        public static volatile bool Cancelled;

        public static int FreePort()
        {
            var l = new TcpListener(IPAddress.Loopback, 0);
            l.Start();
            int p = ((IPEndPoint)l.LocalEndpoint).Port;
            l.Stop();
            return p;
        }

        public static string KeyOf(string link)
        {
            string host; int port;
            return ConfigBuilder.TryAddressPort(link, out host, out port) ? Store.Key(host, port) : "?";
        }

        public static string ProfileTag(string link) { return ConfigBuilder.Tags(link).Replace(" • ", "|"); }

        // ------------------------------------------------------------ پینگ TCP موازی
        public static long TcpPing(string host, int port, int timeoutMs)
        {
            try
            {
                using (var c = new TcpClient())
                {
                    var sw = Stopwatch.StartNew();
                    var ar = c.BeginConnect(host, port, null, null);
                    if (!ar.AsyncWaitHandle.WaitOne(timeoutMs)) return -1;
                    c.EndConnect(ar);
                    return Math.Max(1, sw.ElapsedMilliseconds);
                }
            }
            catch (Exception) { return -1; }
        }

        /// <summary>پینگ همه کانفیگ‌ها؛ خروجی: اندیس -> میلی‌ثانیه (فقط موفق‌ها).</summary>
        public static Dictionary<int, long> PingAll(List<string> links, int timeoutMs, Action<int, int> progress)
        {
            var result = new Dictionary<int, long>();
            int done = 0;
            var opts = new ParallelOptions { MaxDegreeOfParallelism = 48 };
            Parallel.For(0, links.Count, opts, i =>
            {
                string host; int port;
                if (!Cancelled && ConfigBuilder.TryAddressPort(links[i], out host, out port))
                {
                    long ms = TcpPing(host, port, timeoutMs);
                    if (ms > 0) lock (result) { result[i] = ms; }
                }
                int d = Interlocked.Increment(ref done);
                if (progress != null && (d % 8 == 0 || d == links.Count)) progress(d, links.Count);
            });
            var byKey = new Dictionary<string, long>();
            foreach (var kv in result) byKey[KeyOf(links[kv.Key])] = kv.Value;
            Store.SavePings(byKey);
            return result;
        }

        // ------------------------------------------------------------ تست واقعی از طریق پروکسی HTTP محلی
        private static string HttpGetViaProxy(string url, int proxyPort, int timeoutMs, bool readAll, out long bytes, out double seconds)
        {
            bytes = 0; seconds = 0;
            var req = (HttpWebRequest)WebRequest.Create(url);
            req.Proxy = new WebProxy("127.0.0.1", proxyPort);
            req.Timeout = timeoutMs;
            req.ReadWriteTimeout = timeoutMs;
            req.UserAgent = "curl/8.0";
            var sw = Stopwatch.StartNew();
            using (var resp = (HttpWebResponse)req.GetResponse())
            using (var st = resp.GetResponseStream())
            {
                var buf = new byte[16384];
                var sb = new System.Text.StringBuilder();
                int n;
                while ((n = st.Read(buf, 0, buf.Length)) > 0)
                {
                    bytes += n;
                    if (!readAll && sb.Length < 200) sb.Append(System.Text.Encoding.ASCII.GetString(buf, 0, Math.Min(n, 200)));
                    if (sw.ElapsedMilliseconds > 8000) break;
                }
                seconds = sw.Elapsed.TotalSeconds;
                return sb.ToString().Trim();
            }
        }

        // آدرس‌های تست؛ فقط برای آزمایش خودکار با متغیر محیطی قابل تغییرند
        private static string TestUrl { get { return Environment.GetEnvironmentVariable("MYVPN_TEST_URL") ?? "https://api.ipify.org"; } }
        private static string SpeedUrl { get { return Environment.GetEnvironmentVariable("MYVPN_SPEED_URL") ?? "https://speed.cloudflare.com/__down?bytes=500000"; } }

        private sealed class Probe { public bool Ok; public string Ip = ""; public int SpeedKbps; public string Error = ""; }

        private static Probe TestOne(string link, BuildOptions baseOpts, Action<string> log)
        {
            var probe = new Probe();
            int port = FreePort();
            var opts = new BuildOptions
            {
                TestOnly = true, HttpPort = port, ApiPort = 0, DirectIran = false,
                Fragment = baseOpts.Fragment, LogLevel = "error"
            };
            BuiltConfig cfg;
            try { cfg = ConfigBuilder.Build(link, opts); }
            catch (Exception e) { probe.Error = e.Message; return probe; }

            string tmp = Path.Combine(Path.GetTempPath(), "MyVPN");
            Directory.CreateDirectory(tmp);
            string file = Path.Combine(tmp, "test_" + port + ".json");
            File.WriteAllText(file, cfg.Json);
            var x = new XrayProcess();
            var errLines = new List<string>();
            x.Output += (s) => { lock (errLines) { if (errLines.Count < 8) errLines.Add(s); } };
            try
            {
                if (!x.Start(file)) { probe.Error = "اجرای هسته ممکن نشد"; return probe; }
                if (!x.WaitPort(port, 6000))
                {
                    lock (errLines) { probe.Error = "Xray راه نیفتاد: " + (errLines.Count > 0 ? errLines[errLines.Count - 1] : ""); }
                    return probe;
                }
                long b; double sec;
                probe.Ip = HttpGetViaProxy(TestUrl, port, 6000, false, out b, out sec);
                if (probe.Ip.Length == 0) { probe.Error = "پاسخ خالی"; return probe; }
                probe.Ok = true;
                try
                {
                    HttpGetViaProxy(SpeedUrl, port, 8000, true, out b, out sec);
                    if (b > 50000 && sec > 0) probe.SpeedKbps = (int)((b * 8 / 1000.0) / sec);
                }
                catch (Exception) { }
            }
            catch (Exception e) { probe.Error = e.Message.Split('\n')[0]; }
            finally
            {
                x.Stop();
                try { File.Delete(file); } catch (Exception) { }
            }
            return probe;
        }

        /// <summary>اتصال هوشمند: پینگ همه، تست واقعی چند کانفیگ برتر (۴ تا هم‌زمان) و انتخاب سریع‌ترین.</summary>
        public static SmartResult SmartFind(List<string> links, BuildOptions baseOpts, Action<int, string> progress, Action<string> log)
        {
            Cancelled = false;
            progress(3, "پینگ " + links.Count + " کانفیگ...");
            var pings = PingAll(links, 2500, null);
            progress(14, "پینگ کامل شد");
            if (Cancelled) return null;
            log("[هوشمند] " + pings.Count + " از " + links.Count + " کانفیگ پورت باز دارند");
            if (pings.Count == 0) return null;

            string lastGood = Store.Data.LastGood ?? "";
            var ordered = pings.Keys.OrderByDescending(i => KeyOf(links[i]) == lastGood)
                .ThenByDescending(i => Store.IsFavorite(KeyOf(links[i])))
                .ThenBy(i => Store.RecentlyFailed(KeyOf(links[i])))
                .ThenByDescending(i => Store.ProfileScore(ProfileTag(links[i])))
                .ThenBy(i => pings[i]).ToList();

            const int MaxCandidates = 24, Batch = 4, WantHealthy = 3, FastEnough = 6000;
            var deadline = DateTime.Now.AddSeconds(120);
            var seen = new HashSet<string>();
            var queue = new List<int>();
            foreach (var i in ordered) if (seen.Add(KeyOf(links[i]))) queue.Add(i);
            if (queue.Count > MaxCandidates) queue = queue.Take(MaxCandidates).ToList();

            SmartResult best = null;
            int healthy = 0, tested = 0;
            for (int pos = 0; pos < queue.Count; pos += Batch)
            {
                if (Cancelled || DateTime.Now > deadline) break;
                var batch = queue.Skip(pos).Take(Batch).ToList();
                var results = new Probe[batch.Count];
                var tasks = new Task[batch.Count];
                for (int b = 0; b < batch.Count; b++)
                {
                    int bi = b;
                    tasks[b] = Task.Factory.StartNew(() => { results[bi] = TestOne(links[batch[bi]], baseOpts, log); }, TaskCreationOptions.LongRunning);
                }
                Task.WaitAll(tasks);
                tested += batch.Count;
                progress(14 + 66 * tested / queue.Count, "تست کانفیگ " + tested + " از " + queue.Count);
                for (int b = 0; b < batch.Count; b++)
                {
                    string link = links[batch[b]];
                    var pr = results[b];
                    string key = KeyOf(link);
                    Store.MarkSmart(key, pr != null && pr.Ok, ProfileTag(link));
                    if (pr == null || !pr.Ok)
                    {
                        log("[هوشمند] جواب نداد: " + key + (pr != null && pr.Error.Length > 0 ? " (" + Trunc(pr.Error) + ")" : ""));
                        continue;
                    }
                    healthy++;
                    log("[هوشمند] سالم: " + key + " • IP " + pr.Ip + " • سرعت تقریبی " + (pr.SpeedKbps / 1000.0).ToString("0.0") + " Mbps");
                    if (best == null || pr.SpeedKbps > best.SpeedKbps)
                        best = new SmartResult { Index = batch[b], Link = link, Ip = pr.Ip, SpeedKbps = pr.SpeedKbps };
                }
                if (best != null && (best.SpeedKbps >= FastEnough || healthy >= WantHealthy)) break;
            }
            if (best != null)
            {
                Store.Data.LastGood = KeyOf(best.Link);
                Store.Save();
                progress(86, "سریع‌ترین کانفیگ انتخاب شد");
            }
            return best;
        }

        private static string Trunc(string s) { s = s.Replace("\r", " ").Replace("\n", " "); return s.Length > 110 ? s.Substring(0, 110) : s; }

        /// <summary>سلامت اتصال فعلی از طریق پروکسی HTTP محلی.</summary>
        public static bool HealthCheck(int httpPort)
        {
            try
            {
                long b; double sec;
                return HttpGetViaProxy(TestUrl, httpPort, 8000, false, out b, out sec).Length > 0;
            }
            catch (Exception) { return false; }
        }
    }
}
