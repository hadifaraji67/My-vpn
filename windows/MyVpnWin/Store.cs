using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Text;
using System.Web.Script.Serialization;

namespace MyVpnWin
{
    internal sealed class Sub
    {
        public string Id = Guid.NewGuid().ToString("N");
        public string Name = "";
        public string Value = "";
        public bool Enabled = true;

        public bool GetIsUrl()
        {
            return Value.StartsWith("http://", StringComparison.OrdinalIgnoreCase)
                || Value.StartsWith("https://", StringComparison.OrdinalIgnoreCase);
        }
    }

    /// <summary>همه تنظیمات و داده‌های ماندگار برنامه (یک فایل JSON در %APPDATA%\MyVPN).</summary>
    internal sealed class AppData
    {
        public bool SystemProxy = true;
        public bool SmartConnect = true;
        public bool StartWithWindows = false;
        public bool StartMinimized = false;
        public bool CloseToTray = true;
        public bool DirectIran = true;
        public int SocksPort = 10808;
        public int HttpPort = 10809;
        public string Fragment = "off";

        public List<Sub> Subs = new List<Sub>();
        public List<string> Favorites = new List<string>();
        public Dictionary<string, long> Pings = new Dictionary<string, long>();
        public Dictionary<string, long> Fails = new Dictionary<string, long>();   // کلید -> زمان (ms از 1970)
        public Dictionary<string, int> ProfileOk = new Dictionary<string, int>();
        public Dictionary<string, int> ProfileFail = new Dictionary<string, int>();
        public string LastGood = "";

        // پروکسی قبلی ویندوز برای بازگردانی
        public bool ProxyApplied = false;
        public int PrevProxyEnable = 0;
        public string PrevProxyServer = "";
        public string PrevProxyOverride = "";

        // آمار ترافیک
        public string Day = "";
        public long DayRx = 0;
        public long DayTx = 0;
        public long TotalRx = 0;
        public long TotalTx = 0;
    }

    internal static class Store
    {
        private static readonly object Gate = new object();
        public static AppData Data = new AppData();

        // اگر فایل portable.txt کنار MyVPN.exe باشد، داده‌ها در پوشه data کنار برنامه ذخیره می‌شوند (نسخه قابل‌حمل)
        public static bool Portable
        {
            get { return File.Exists(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "portable.txt")); }
        }

        public static string Dir
        {
            get
            {
                string d = Portable
                    ? Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "data")
                    : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "MyVPN");
                Directory.CreateDirectory(d);
                return d;
            }
        }

        /// <summary>همه تنظیمات، اشتراک‌ها، کش و آمار را پاک می‌کند.</summary>
        public static void ResetAll()
        {
            lock (Gate)
            {
                try
                {
                    var dir = Dir;
                    foreach (var f in Directory.GetFiles(dir)) { try { File.Delete(f); } catch (Exception) { } }
                    var cache = Path.Combine(dir, "cache");
                    if (Directory.Exists(cache)) { try { Directory.Delete(cache, true); } catch (Exception) { } }
                }
                catch (Exception) { }
                Data = new AppData();
            }
            Save();
        }

        private static string FilePath { get { return Path.Combine(Dir, "settings.json"); } }

        public static void Load()
        {
            lock (Gate)
            {
                try
                {
                    if (File.Exists(FilePath))
                    {
                        var s = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
                        var d = s.Deserialize<AppData>(File.ReadAllText(FilePath, Encoding.UTF8));
                        if (d != null) Data = d;
                    }
                }
                catch (Exception) { Data = new AppData(); }
                Normalize();
            }
        }

        private static void Normalize()
        {
            if (Data.Subs == null) Data.Subs = new List<Sub>();
            if (Data.Favorites == null) Data.Favorites = new List<string>();
            if (Data.Pings == null) Data.Pings = new Dictionary<string, long>();
            if (Data.Fails == null) Data.Fails = new Dictionary<string, long>();
            if (Data.ProfileOk == null) Data.ProfileOk = new Dictionary<string, int>();
            if (Data.ProfileFail == null) Data.ProfileFail = new Dictionary<string, int>();
            if (string.IsNullOrEmpty(Data.Fragment)) Data.Fragment = "off";
            if (Data.SocksPort < 1024 || Data.SocksPort > 65535) Data.SocksPort = 10808;
            if (Data.HttpPort < 1024 || Data.HttpPort > 65535) Data.HttpPort = 10809;
            if (Data.SocksPort == Data.HttpPort) Data.HttpPort = Data.SocksPort + 1;
        }

        public static void Save()
        {
            lock (Gate)
            {
                try
                {
                    var s = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
                    var tmp = FilePath + ".tmp";
                    File.WriteAllText(tmp, s.Serialize(Data), Encoding.UTF8);
                    if (File.Exists(FilePath)) File.Delete(FilePath);
                    File.Move(tmp, FilePath);
                }
                catch (Exception) { }
            }
        }

        public static string Key(string host, int port) { return host + ":" + port; }

        public static long NowMs() { return (long)(DateTime.UtcNow - new DateTime(1970, 1, 1)).TotalMilliseconds; }

        // ----------------------------------------------------------------- علاقه‌مندی‌ها
        public static bool IsFavorite(string key) { lock (Gate) { return Data.Favorites.Contains(key); } }

        public static bool ToggleFavorite(string key)
        {
            lock (Gate)
            {
                bool now;
                if (Data.Favorites.Contains(key)) { Data.Favorites.Remove(key); now = false; }
                else { Data.Favorites.Add(key); now = true; }
                Save();
                return now;
            }
        }

        // ----------------------------------------------------------------- نتیجه تست‌ها
        public static void SavePings(Dictionary<string, long> ok)
        {
            lock (Gate)
            {
                foreach (var kv in ok) Data.Pings[kv.Key] = kv.Value;
                if (Data.Pings.Count > 400)
                {
                    foreach (var k in Data.Pings.Keys.Where(k => !ok.ContainsKey(k)).Take(Data.Pings.Count - 400).ToList())
                        Data.Pings.Remove(k);
                }
                Save();
            }
        }

        public static long Ping(string key)
        {
            lock (Gate) { long v; return Data.Pings.TryGetValue(key, out v) ? v : -1; }
        }

        public static void MarkSmart(string key, bool ok, string profileTag)
        {
            lock (Gate)
            {
                long cutoff = NowMs() - 30L * 60L * 1000L;
                foreach (var k in Data.Fails.Where(kv => kv.Value < cutoff).Select(kv => kv.Key).ToList()) Data.Fails.Remove(k);
                if (ok) Data.Fails.Remove(key); else Data.Fails[key] = NowMs();
                var dict = ok ? Data.ProfileOk : Data.ProfileFail;
                int c; dict.TryGetValue(profileTag, out c); dict[profileTag] = c + 1;
                Save();
            }
        }

        public static bool RecentlyFailed(string key)
        {
            lock (Gate)
            {
                long t;
                return Data.Fails.TryGetValue(key, out t) && NowMs() - t <= 30L * 60L * 1000L;
            }
        }

        public static double ProfileScore(string tag)
        {
            lock (Gate)
            {
                int ok, fail;
                Data.ProfileOk.TryGetValue(tag, out ok);
                Data.ProfileFail.TryGetValue(tag, out fail);
                return (ok + 1.0) / (ok + fail + 2.0);
            }
        }

        // ----------------------------------------------------------------- ترافیک
        public static void AddTraffic(long rx, long tx)
        {
            if (rx <= 0 && tx <= 0) return;
            lock (Gate)
            {
                string day = DateTime.Now.ToString("yyyyMMdd");
                if (Data.Day != day) { Data.Day = day; Data.DayRx = 0; Data.DayTx = 0; }
                Data.DayRx += Math.Max(0, rx); Data.DayTx += Math.Max(0, tx);
                Data.TotalRx += Math.Max(0, rx); Data.TotalTx += Math.Max(0, tx);
            }
        }

        public static long TodayRx() { lock (Gate) { return Data.Day == DateTime.Now.ToString("yyyyMMdd") ? Data.DayRx : 0; } }
        public static long TodayTx() { lock (Gate) { return Data.Day == DateTime.Now.ToString("yyyyMMdd") ? Data.DayTx : 0; } }

        public static string FormatBytes(long bytes)
        {
            double b = Math.Max(0, bytes);
            if (b < 1024) return ((long)b) + " B";
            if (b < 1024 * 1024) return (b / 1024).ToString("0.0") + " KB";
            if (b < 1024.0 * 1024 * 1024) return (b / (1024 * 1024)).ToString("0.00") + " MB";
            return (b / (1024.0 * 1024 * 1024)).ToString("0.00") + " GB";
        }
    }
}
