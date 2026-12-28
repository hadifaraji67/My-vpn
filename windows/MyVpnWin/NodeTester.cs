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
        // ترد اختصاصی (نه ThreadPool) تا با هسته‌های کم و اتصال‌های بلاک‌شونده کند نشود.
        public static long TcpPing(string host, int port, int timeoutMs)
        {
            var sw = Stopwatch.StartNew();
            try
            {
                IPAddress ip;
                if (!IPAddress.TryParse(host, out ip))
                {
                    var dns = Dns.BeginGetHostAddresses(host, null, null);
                    if (!dns.AsyncWaitHandle.WaitOne(timeoutMs)) return -1;
                    var addrs = Dns.EndGetHostAddresses(dns);
                    ip = addrs.FirstOrDefault(a => a.AddressFamily == AddressFamily.InterNetwork) ?? addrs.FirstOrDefault();
                    if (ip == null) return -1;
                }
                using (var s = new Socket(ip.AddressFamily, SocketType.Stream, ProtocolType.Tcp))
                {
                    var ar = s.BeginConnect(ip, port, null, null);
                    int left = (int)Math.Max(200, timeoutMs - sw.ElapsedMilliseconds);
                    if (!ar.AsyncWaitHandle.WaitOne(left)) return -1;
                    s.EndConnect(ar);
                    return Math.Max(1, sw.ElapsedMilliseconds);
                }
            }
            catch (Exception) { return -1; }
        }

        /// <summary>
        /// اشتراک‌های بزرگ (هزاران کانفیگ) را کامل پینگ نمی‌کنیم: اول آخرین سالم، علاقه‌مندی‌ها و کانفیگ‌هایی که قبلاً جواب داده‌اند،
        /// بعد بهترین‌های مرتب‌شده و مقداری نمونه تصادفی از بقیه.
        /// </summary>
        public static List<int> PickForPing(List<string> links, int max)
        {
            var seen = new HashSet<string>();
            var uniq = new List<int>();
            for (int i = 0; i < links.Count; i++) if (seen.Add(KeyOf(links[i]))) uniq.Add(i);
            if (uniq.Count <= max) return uniq;

            string lastGood = Store.Data.LastGood ?? "";
            var prio = new List<int>();
            var rest = new List<int>();
            var failed = new List<int>();
            foreach (int i in uniq)
            {
                string k = KeyOf(links[i]);
                if (k == lastGood || Store.IsFavorite(k) || (Store.Ping(k) > 0 && !Store.RecentlyFailed(k))) prio.Add(i);
                else if (Store.RecentlyFailed(k)) failed.Add(i);
                else rest.Add(i);
            }
            if (prio.Count > max) prio = prio.Take(max).ToList();
            int slots = max - prio.Count;
            var pick = new List<int>(prio);
            var top = rest.Take(slots / 2).ToList();            // بهترین‌های مرتب‌شده (reality / vision اول)
            pick.AddRange(top);
            var rnd = new Random();
            pick.AddRange(rest.Skip(top.Count).OrderBy(x => rnd.Next()).Take(Math.Max(0, slots - top.Count)));
            if (pick.Count < max) pick.AddRange(failed.Take(max - pick.Count));
            return pick;
        }

        public static Dictionary<int, long> PingAll(List<string> links, int timeoutMs, Action<int, int> progress)
        {
            return PingSubset(links, Enumerable.Range(0, links.Count).ToList(), timeoutMs, progress);
        }

        /// <summary>پینگ تعدادی از کانفیگ‌ها؛ خروجی: اندیس اصلی -> میلی‌ثانیه (فقط موفق‌ها). سقف کل ~۲۰ ثانیه.</summary>
        public static Dictionary<int, long> PingSubset(List<string> links, List<int> indices, int timeoutMs, Action<int, int> progress)
        {
            var result = new Dictionary<int, long>();
            int n = indices.Count, next = -1, done = 0;
            if (n == 0) return result;
            const int CapMs = 20000;
            var clock = Stopwatch.StartNew();
            int workers = Math.Min(64, n);
            var threads = new List<Thread>();
            for (int w = 0; w < workers; w++)
            {
                var t = new Thread(() =>
                {
                    while (!Cancelled && clock.ElapsedMilliseconds < CapMs)
                    {
                        int pos = Interlocked.Increment(ref next);
                        if (pos >= n) break;
                        int i = indices[pos];
                        string host; int port;
                        if (ConfigBuilder.TryAddressPort(links[i], out host, out port))
                        {
                            long ms = TcpPing(host, port, timeoutMs);
                            if (ms > 0) lock (result) { result[i] = ms; }
                        }
                        int d = Interlocked.Increment(ref done);
                        if (progress != null && (d % 4 == 0 || d == n)) progress(d, n);
                    }
                });
                t.IsBackground = true;
                t.Start();
                threads.Add(t);
            }
            foreach (var t in threads)
            {
                int left = (int)Math.Max(100, CapMs + timeoutMs + 1000 - clock.ElapsedMilliseconds);
                t.Join(left);
            }
            var byKey = new Dictionary<string, long>();
            Dictionary<int, long> snapshot;
            lock (result) { snapshot = new Dictionary<int, long>(result); }
            foreach (var kv in snapshot) byKey[KeyOf(links[kv.Key])] = kv.Value;
            Store.SavePings(byKey);
            if (progress != null) progress(n, n);
            return snapshot;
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
        private static string[] SpeedUrls
        {
            get
            {
                var o = Environment.GetEnvironmentVariable("MYVPN_SPEED_URL");
                if (!string.IsNullOrEmpty(o)) return new[] { o };
                return new[] { "https://speed.cloudflare.com/__down?bytes=500000", "https://speed.hetzner.de/1MB.bin" };
            }
        }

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
                foreach (var su in SpeedUrls)
                {
                    try
                    {
                        HttpGetViaProxy(su, port, 8000, true, out b, out sec);
                        if (b > 50000 && sec > 0) { probe.SpeedKbps = (int)((b * 8 / 1000.0) / sec); break; }
                    }
                    catch (Exception) { }
                }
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
            var subset = PickForPing(links, 400);
            if (subset.Count < links.Count) log("[هوشمند] از " + links.Count + " کانفیگ، " + subset.Count + " مورد برای پینگ انتخاب شد");
            var pings = PingSubset(links, subset, 2500, (d, total) => progress(3 + 11 * d / Math.Max(1, total), "پینگ " + d + " از " + total));
            progress(14, "پینگ کامل شد");
            if (Cancelled) return null;
            log("[هوشمند] " + pings.Count + " از " + subset.Count + " کانفیگ پورت باز دارند");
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
                // سقف زمانی برای هر دسته؛ اگر چیزی گیر کرد جستجو نایستد
                Task.WaitAll(tasks, 45000);
                tested += batch.Count;
                progress(14 + 66 * tested / queue.Count, "تست کانفیگ " + tested + " از " + queue.Count);
                for (int b = 0; b < batch.Count; b++)
                {
                    string link = links[batch[b]];
                    var pr = results[b];
                    if (pr == null) { Store.MarkSmart(KeyOf(link), false, ProfileTag(link)); log("[هوشمند] تست زمان‌بر شد: " + KeyOf(link)); continue; }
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

        /// <summary>سلامت اتصال فعلی از طریق پروکسی HTTP محلی (با دو آدرس تا یک سایت خاص تصمیم را خراب نکند).</summary>
        public static bool HealthCheck(int httpPort)
        {
            var env = Environment.GetEnvironmentVariable("MYVPN_TEST_URL");
            string[] urls = string.IsNullOrEmpty(env) ? new[] { "https://api.ipify.org", "https://www.gstatic.com/generate_204" } : new[] { env };
            foreach (var u in urls)
            {
                try
                {
                    long b; double sec;
                    string body = HttpGetViaProxy(u, httpPort, 8000, false, out b, out sec);
                    if (body.Length > 0 || u.EndsWith("generate_204")) return true;
                }
                catch (Exception) { }
            }
            return false;
        }
    }
}
