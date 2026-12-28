using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Text;

namespace MyVpnWin
{
    /// <summary>دریافت، کش و ادغام اشتراک‌ها.</summary>
    internal static class Subscriptions
    {
        private const int FreshHours = 6;

        public static void InitNetwork()
        {
            // ویندوز ۷/۸ و .NET 4.5 به‌صورت پیش‌فرض TLS 1.2 را روشن نمی‌کنند
            ServicePointManager.SecurityProtocol = (SecurityProtocolType)3072 | (SecurityProtocolType)768 | (SecurityProtocolType)192;
            ServicePointManager.DefaultConnectionLimit = 128;
            ServicePointManager.Expect100Continue = false;
        }

        private static string CacheFile(string url)
        {
            var dir = Path.Combine(Store.Dir, "cache");
            Directory.CreateDirectory(dir);
            return Path.Combine(dir, Math.Abs(url.GetHashCode()).ToString("x") + ".txt");
        }

        public static event Action<string> Log;
        private static void L(string m) { var h = Log; if (h != null) h(m); }

        public static string HttpGetText(string url, bool useSystemProxy)
        {
            var req = (HttpWebRequest)WebRequest.Create(url);
            req.UserAgent = "v2rayN/6.0 MyVPN-Windows";
            req.Timeout = 12000;
            req.ReadWriteTimeout = 12000;
            req.AllowAutoRedirect = true;
            // Proxy = null یعنی بدون تشخیص خودکار پروکسی (WPAD) که در ویندوز گاهی ده‌ها ثانیه معطل می‌کند
            if (!useSystemProxy) req.Proxy = null;
            using (var resp = (HttpWebResponse)req.GetResponse())
            using (var sr = new StreamReader(resp.GetResponseStream(), Encoding.UTF8))
                return sr.ReadToEnd();
        }

        public static List<string> FetchUrl(string url)
        {
            string host = url;
            try { host = new Uri(url).Host; } catch (Exception) { }
            string text;
            L("[اشتراک] دریافت از " + host + " ...");
            try { text = HttpGetText(url, false); }
            catch (Exception e1)
            {
                L("[اشتراک] دریافت مستقیم ناموفق (" + e1.Message + ")؛ تلاش با پروکسی سیستم");
                text = HttpGetText(url, true);
            }
            var links = ConfigBuilder.ExtractLinks(text);
            L("[اشتراک] " + host + ": " + links.Count + " کانفیگ");
            if (links.Count > 0) File.WriteAllLines(CacheFile(url), links.ToArray(), Encoding.UTF8);
            return links;
        }

        public static List<string> Cached(string url)
        {
            try
            {
                var f = CacheFile(url);
                if (File.Exists(f)) return File.ReadAllLines(f, Encoding.UTF8).Where(l => l.Trim().Length > 0).ToList();
            }
            catch (Exception) { }
            return new List<string>();
        }

        public static DateTime? CacheTime(string url)
        {
            var f = CacheFile(url);
            return File.Exists(f) ? (DateTime?)File.GetLastWriteTime(f) : null;
        }

        public static string AgeLabel(Sub s)
        {
            if (!s.GetIsUrl()) return "لینک مستقیم";
            var t = CacheTime(s.Value);
            if (t == null) return "بروزرسانی نشده";
            var min = (DateTime.Now - t.Value).TotalMinutes;
            if (min < 1) return "همین الان";
            if (min < 60) return ((int)min) + " دقیقه پیش";
            if (min < 60 * 24) return ((int)(min / 60)) + " ساعت پیش";
            return ((int)(min / (60 * 24))) + " روز پیش";
        }

        public static int Count(Sub s)
        {
            return s.GetIsUrl() ? Cached(s.Value).Count : 1;
        }

        /// <summary>همه کانفیگ‌های اشتراک‌های فعال، بدون تکرار (به‌ترتیب اولویت‌دهی شده).</summary>
        public static List<string> AllLinks(bool forceRefresh, Action<string> log)
        {
            var merged = new List<string>();
            var seen = new HashSet<string>();
            List<Sub> subs;
            lock (Store.Data) { subs = Store.Data.Subs.Where(s => s.Enabled).ToList(); }
            foreach (var s in subs)
            {
                List<string> links = null;
                if (!s.GetIsUrl())
                {
                    links = ConfigBuilder.ExtractLinks(s.Value);
                }
                else
                {
                    var t = CacheTime(s.Value);
                    bool fresh = t != null && (DateTime.Now - t.Value).TotalHours < FreshHours;
                    if (!forceRefresh && fresh) links = Cached(s.Value);
                    if (links == null || links.Count == 0)
                    {
                        try { links = FetchUrl(s.Value); }
                        catch (Exception e)
                        {
                            if (log != null) log("[اشتراک] خطا در دریافت " + s.Name + ": " + e.Message);
                            links = Cached(s.Value);
                        }
                    }
                }
                foreach (var l in links) if (seen.Add(l)) merged.Add(l);
            }
            return ConfigBuilder.Sort(merged);
        }

        public static Sub Add(string name, string text)
        {
            lock (Store.Data)
            {
                Sub last = null;
                var lines = text.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries).Select(l => l.Trim()).Where(l => l.Length > 0).ToList();
                foreach (var line in lines)
                {
                    if (Store.Data.Subs.Any(x => x.Value == line)) continue;
                    var s = new Sub { Value = line };
                    s.Name = (lines.Count == 1 && !string.IsNullOrWhiteSpace(name)) ? name.Trim() : AutoName(line, Store.Data.Subs.Count + 1);
                    Store.Data.Subs.Add(s);
                    last = s;
                }
                Store.Save();
                return last;
            }
        }

        private static string AutoName(string v, int index)
        {
            try
            {
                if (v.StartsWith("http://", StringComparison.OrdinalIgnoreCase) || v.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
                    return new Uri(v).Host;
                var n = ConfigBuilder.DisplayName(v);
                if (n.Length > 0) return n.Length > 40 ? n.Substring(0, 40) : n;
            }
            catch (Exception) { }
            return "لینک " + index;
        }
    }
}
