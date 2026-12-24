using System;
using System.Collections.Generic;
using System.Web.Script.Serialization;

namespace MyVpnWin
{
    /// <summary>JSON کمکی روی JavaScriptSerializer (بدون وابستگی NuGet؛ روی ویندوز ۷ تا ۱۱ کار می‌کند).</summary>
    internal static class Json
    {
        private static JavaScriptSerializer Make()
        {
            var s = new JavaScriptSerializer();
            s.MaxJsonLength = int.MaxValue;
            s.RecursionLimit = 200;
            return s;
        }

        public static string Dump(object o) { return Make().Serialize(o); }

        public static T Load<T>(string json) { return Make().Deserialize<T>(json); }

        public static Dictionary<string, object> ParseObject(string json)
        {
            return Make().Deserialize<Dictionary<string, object>>(json);
        }

        public static string Str(Dictionary<string, object> d, string key, string def = "")
        {
            object v;
            if (d != null && d.TryGetValue(key, out v) && v != null) return Convert.ToString(v);
            return def;
        }

        public static int Int(Dictionary<string, object> d, string key, int def = 0)
        {
            object v;
            if (d != null && d.TryGetValue(key, out v) && v != null)
            {
                int r;
                if (int.TryParse(Convert.ToString(v), out r)) return r;
            }
            return def;
        }

        public static Dictionary<string, object> D(params object[] kv)
        {
            var d = new Dictionary<string, object>();
            for (int i = 0; i + 1 < kv.Length; i += 2) d[(string)kv[i]] = kv[i + 1];
            return d;
        }

        public static List<object> L(params object[] items) { return new List<object>(items); }
    }
}
