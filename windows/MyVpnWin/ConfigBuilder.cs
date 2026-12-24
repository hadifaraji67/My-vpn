using System;
using System.Collections.Generic;
using System.Linq;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.RegularExpressions;

namespace MyVpnWin
{
    internal sealed class BuildOptions
    {
        public int SocksPort = 10808;
        public int HttpPort = 10809;
        public int ApiPort = 0;              // 0 = بدون API آمار
        public bool DirectIran = true;       // .ir و IPهای ایران مستقیم
        public string Fragment = "off";      // off | normal | soft | severe | aggressive
        public string LogLevel = "warning";
        public bool TestOnly = false;        // فقط اینباند HTTP (برای تست کانفیگ‌ها)
    }

    internal sealed class BuiltConfig
    {
        public string Json;
        public string Address;
        public int Port;
        public string Protocol;
    }

    internal sealed class LinkInfo
    {
        public string Scheme = "";
        public string UserInfo = "";
        public string Host = "";
        public int Port = -1;
        public string Fragment = "";
        public Dictionary<string, string> Query = new Dictionary<string, string>(StringComparer.Ordinal);

        public string Q(string key, string def = "")
        {
            string v;
            return Query.TryGetValue(key, out v) ? v : def;
        }
    }

    /// <summary>پورت ساخت‌کننده کانفیگ نسخه اندروید (VLESS / VMess / Trojan / Shadowsocks → کانفیگ Xray).</summary>
    internal static class ConfigBuilder
    {
        public static readonly string[] Prefixes = { "vless://", "vmess://", "trojan://", "ss://" };

        private static readonly Regex UrlRx = new Regex(
            @"^(?<scheme>[a-zA-Z][a-zA-Z0-9+.\-]*)://(?:(?<user>[^@/?#]*)@)?(?<host>\[[^\]]+\]|[^:/?#]*)(?::(?<port>\d+))?(?<path>/[^?#]*)?(?:\?(?<query>[^#]*))?(?:#(?<frag>.*))?$",
            RegexOptions.Singleline | RegexOptions.Compiled);

        // ---------------------------------------------------------------- پارس لینک
        public static LinkInfo ParseUrl(string link)
        {
            var m = UrlRx.Match(link.Trim());
            if (!m.Success) throw new ArgumentException("لینک نامعتبر است");
            var li = new LinkInfo();
            li.Scheme = m.Groups["scheme"].Value.ToLowerInvariant();
            li.UserInfo = Unesc(m.Groups["user"].Value);
            var host = m.Groups["host"].Value;
            if (host.StartsWith("[") && host.EndsWith("]")) host = host.Substring(1, host.Length - 2);
            li.Host = host;
            if (m.Groups["port"].Success && m.Groups["port"].Value.Length > 0)
            {
                int p;
                if (int.TryParse(m.Groups["port"].Value, out p)) li.Port = p;
            }
            li.Fragment = Unesc(m.Groups["frag"].Value);
            var q = m.Groups["query"].Value;
            if (!string.IsNullOrEmpty(q))
            {
                foreach (var pair in q.Split('&'))
                {
                    if (pair.Length == 0) continue;
                    int eq = pair.IndexOf('=');
                    string k = eq < 0 ? pair : pair.Substring(0, eq);
                    string v = eq < 0 ? "" : pair.Substring(eq + 1);
                    li.Query[Unesc(k)] = Unesc(v);
                }
            }
            return li;
        }

        private static string Unesc(string s)
        {
            if (string.IsNullOrEmpty(s)) return "";
            try { return Uri.UnescapeDataString(s.Replace("+", " ")); }
            catch (Exception) { return s; }
        }

        public static byte[] B64(string s)
        {
            s = s.Trim().Replace("\r", "").Replace("\n", "").Replace('-', '+').Replace('_', '/');
            int pad = s.Length % 4;
            if (pad > 0) s += new string('=', 4 - pad);
            return Convert.FromBase64String(s);
        }

        private static string B64Text(string s) { return Encoding.UTF8.GetString(B64(s)); }

        private static string DecodeMaybeBase64(string s)
        {
            try { return B64Text(s); } catch (Exception) { return s; }
        }

        // ---------------------------------------------------------------- استخراج لینک‌ها از متن اشتراک
        public static List<string> ExtractLinks(string text)
        {
            text = (text ?? "").Trim();
            Func<string, List<string>> pick = t => t.Split(new[] { '\r', '\n' }, StringSplitOptions.RemoveEmptyEntries)
                .Select(l => l.Trim()).Where(l => Prefixes.Any(p => l.StartsWith(p, StringComparison.OrdinalIgnoreCase)))
                .Distinct().ToList();

            if (Prefixes.Any(p => text.StartsWith(p, StringComparison.OrdinalIgnoreCase))) return pick(text);
            try
            {
                var decoded = Encoding.UTF8.GetString(B64(Regex.Replace(text, @"\s+", "")));
                if (decoded.Contains("://")) return pick(decoded);
            }
            catch (Exception) { }
            return pick(text);
        }

        public static List<string> Sort(List<string> links)
        {
            Func<string, int> score = link =>
            {
                int s = 0;
                if (link.StartsWith("vless://")) s += 100;
                if (link.StartsWith("trojan://")) s += 80;
                if (link.StartsWith("vmess://")) s += 70;
                if (link.StartsWith("ss://")) s += 40;
                if (link.Contains("security=reality")) s += 200;
                if (link.Contains("flow=xtls-rprx-vision")) s += 120;
                if (link.Contains("security=tls")) s += 60;
                if (link.StartsWith("vless://") && !link.Contains("security=tls") && !link.Contains("security=reality")) s -= 150;
                return s;
            };
            // مرتب‌سازی پایدار (مثل sortedByDescending)
            return links.Select((l, i) => new { l, i, s = score(l) })
                .OrderByDescending(x => x.s).ThenBy(x => x.i).Select(x => x.l).ToList();
        }

        public static string ProtocolName(string link)
        {
            if (link.StartsWith("vless://")) return "VLESS";
            if (link.StartsWith("vmess://")) return "VMess";
            if (link.StartsWith("trojan://")) return "Trojan";
            if (link.StartsWith("ss://")) return "SS";
            return "?";
        }

        public static string DisplayName(string link)
        {
            try
            {
                if (link.StartsWith("vmess://"))
                {
                    var o = Json.ParseObject(B64Text(link.Substring(8)));
                    var ps = Json.Str(o, "ps");
                    if (ps.Length > 0) return ps;
                }
                else
                {
                    int i = link.IndexOf('#');
                    if (i >= 0 && i + 1 < link.Length) return Unesc(link.Substring(i + 1));
                }
            }
            catch (Exception) { }
            return "";
        }

        public static string Tags(string link)
        {
            var sec = Regex.Match(link, "[?&]security=([^&#]+)");
            var typ = Regex.Match(link, "[?&]type=([^&#]+)");
            var parts = new List<string>();
            if (sec.Success) parts.Add(sec.Groups[1].Value);
            if (typ.Success) parts.Add(typ.Groups[1].Value);
            return string.Join(" • ", parts.ToArray());
        }

        public static bool TryAddressPort(string link, out string host, out int port)
        {
            host = ""; port = 0;
            try
            {
                if (link.StartsWith("vless://") || link.StartsWith("trojan://"))
                {
                    var li = ParseUrl(link);
                    if (li.Host.Length == 0) return false;
                    host = li.Host; port = li.Port > 0 ? li.Port : 443; return true;
                }
                if (link.StartsWith("vmess://"))
                {
                    var o = Json.ParseObject(B64Text(link.Substring(8)));
                    host = Json.Str(o, "add"); port = Json.Int(o, "port", 443);
                    return host.Length > 0;
                }
                if (link.StartsWith("ss://"))
                {
                    string address, method, password; int p;
                    ParseSs(link, out address, out p, out method, out password);
                    host = address; port = p; return true;
                }
            }
            catch (Exception) { }
            return false;
        }

        // ---------------------------------------------------------------- پروفایل‌های Fragment
        private static void FragmentOf(string id, out string packets, out string length, out string interval)
        {
            switch (id)
            {
                case "soft": packets = "1-1"; length = "100-200"; interval = "1-1"; break;
                case "severe": packets = "tlshello"; length = "1-3"; interval = "1-3"; break;
                case "aggressive": packets = "1-5"; length = "1-3"; interval = "1-1"; break;
                default: packets = "tlshello"; length = "100-200"; interval = "10-20"; break;
            }
        }

        // ---------------------------------------------------------------- ساخت کانفیگ
        public static BuiltConfig Build(string link, BuildOptions opts)
        {
            if (link.StartsWith("vless://")) return BuildVless(link, opts);
            if (link.StartsWith("vmess://")) return BuildVmess(link, opts);
            if (link.StartsWith("trojan://")) return BuildTrojan(link, opts);
            if (link.StartsWith("ss://")) return BuildSs(link, opts);
            throw new ArgumentException("پروتکل پشتیبانی نمی‌شود");
        }

        private static Dictionary<string, object> Stream(string net, string security, string sni, string fp, string pbk,
            string sid, string spx, string path, string host, string alpn, bool insecure, string serviceName, BuildOptions opts)
        {
            var st = Json.D("network", net, "security", security);
            if (security == "reality")
            {
                st["realitySettings"] = Json.D("serverName", sni, "fingerprint", fp.Length == 0 ? "chrome" : fp,
                    "publicKey", pbk, "shortId", sid, "spiderX", spx);
            }
            else if (security == "tls")
            {
                var tls = Json.D("serverName", sni, "allowInsecure", insecure);
                if (alpn.Length > 0)
                    tls["alpn"] = alpn.Split(',').Select(a => a.Trim()).Where(a => a.Length > 0).Cast<object>().ToList();
                st["tlsSettings"] = tls;
            }
            if (net == "ws") st["wsSettings"] = Json.D("path", path.Length == 0 ? "/" : path, "host", host.Length == 0 ? sni : host);
            else if (net == "grpc") st["grpcSettings"] = Json.D("serviceName", serviceName.Length == 0 ? path.TrimStart('/') : serviceName);
            else if (net == "httpupgrade") st["httpupgradeSettings"] = Json.D("path", path.Length == 0 ? "/" : path, "host", host.Length == 0 ? sni : host);

            var sock = Json.D("domainStrategy", "UseIPv4", "tcpKeepAliveIdle", 45, "tcpKeepAliveInterval", 30);
            if (opts.Fragment != "off" && (security == "tls" || security == "reality")) sock["dialerProxy"] = "fragment";
            st["sockopt"] = sock;
            return st;
        }

        private static BuiltConfig BuildVless(string link, BuildOptions opts)
        {
            var li = ParseUrl(link);
            string uuid = li.UserInfo;
            if (uuid.Length == 0) throw new ArgumentException("UUID ندارد");
            string address = li.Host;
            if (address.Length == 0) throw new ArgumentException("آدرس سرور ندارد");
            int port = li.Port > 0 ? li.Port : 443;
            string security = li.Q("security", "none").ToLowerInvariant();
            string flow = li.Q("flow");
            if (port < 1 || port > 65535) throw new ArgumentException("پورت VLESS نامعتبر است");
            if (!Regex.IsMatch(uuid, "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$"))
                throw new ArgumentException("UUID سرور VLESS نامعتبر است");
            if (security != "none" && security != "tls" && security != "reality")
                throw new ArgumentException("نوع امنیت VLESS پشتیبانی نمی‌شود: " + security);
            if (security == "none" && IsPublicIpLiteral(address))
                throw new ArgumentException("VLESS بدون TLS/Reality روی IP عمومی مجاز نیست؛ این کانفیگ را بررسی کنید");
            if (security == "reality" && li.Q("pbk").Trim().Length == 0)
                throw new ArgumentException("کلید عمومی Reality (pbk) وجود ندارد");

            string sni = li.Q("sni", li.Q("host", address));
            string host = li.Q("host", sni);
            var stream = Stream(li.Q("type", "tcp"), security, sni, li.Q("fp", "chrome"), li.Q("pbk"), li.Q("sid"),
                li.Q("spx", "/"), li.Q("path", "/"), host, li.Q("alpn"),
                li.Q("allowInsecure") == "1" || li.Q("insecure") == "1", li.Q("serviceName"), opts);

            var user = Json.D("id", uuid, "encryption", li.Q("encryption", "none"));
            if (flow.Length > 0) user["flow"] = flow;
            var settings = Json.D("vnext", Json.L(Json.D("address", address, "port", port, "users", Json.L(user))));
            return Finish("vless", settings, stream, address, port, "VLESS/" + security, opts, flow);
        }

        private static BuiltConfig BuildVmess(string link, BuildOptions opts)
        {
            var o = Json.ParseObject(B64Text(link.Substring(8)));
            string address = Json.Str(o, "add");
            int port = Json.Int(o, "port", 443);
            string uuid = Json.Str(o, "id");
            if (address.Length == 0) throw new ArgumentException("آدرس سرور ندارد");
            string host0 = Json.Str(o, "host");
            string sni = Json.Str(o, "sni", host0.Length > 0 ? host0 : address);
            string tls = Json.Str(o, "tls");
            string net = Json.Str(o, "net", "tcp");
            string path = Json.Str(o, "path", "/");
            string host = host0.Length > 0 ? host0 : sni;
            var stream = Stream(net, tls == "tls" ? "tls" : "none", sni, "chrome", "", "", "/", path, host, "", false, "", opts);
            var user = Json.D("id", uuid, "alterId", Json.Int(o, "aid", 0), "security", Json.Str(o, "scy", "auto"));
            var settings = Json.D("vnext", Json.L(Json.D("address", address, "port", port, "users", Json.L(user))));
            return Finish("vmess", settings, stream, address, port, "VMess", opts, "");
        }

        private static BuiltConfig BuildTrojan(string link, BuildOptions opts)
        {
            var li = ParseUrl(link);
            if (li.UserInfo.Length == 0) throw new ArgumentException("پسورد Trojan ندارد");
            if (li.Host.Length == 0) throw new ArgumentException("آدرس سرور ندارد");
            int port = li.Port > 0 ? li.Port : 443;
            string security = li.Q("security", "tls");
            string sni = li.Q("sni", li.Q("host", li.Host));
            string host = li.Q("host", sni);
            var stream = Stream(li.Q("type", "tcp"), security, sni, li.Q("fp", "chrome"), li.Q("pbk"), li.Q("sid"),
                li.Q("spx", "/"), li.Q("path", "/"), host, li.Q("alpn"),
                li.Q("allowInsecure") == "1" || li.Q("insecure") == "1", "", opts);
            var settings = Json.D("servers", Json.L(Json.D("address", li.Host, "port", port, "password", li.UserInfo)));
            return Finish("trojan", settings, stream, li.Host, port, "Trojan/" + security, opts, "");
        }

        private static void ParseSs(string link, out string address, out int port, out string method, out string password)
        {
            string body = link.Substring(5);
            int h = body.IndexOf('#'); if (h >= 0) body = body.Substring(0, h);
            int q = body.IndexOf('?'); if (q >= 0) body = body.Substring(0, q);
            string userInfo, hostPort;
            int at = body.IndexOf('@');
            if (at >= 0)
            {
                userInfo = DecodeMaybeBase64(body.Substring(0, at));
                hostPort = body.Substring(at + 1);
            }
            else
            {
                string decoded = DecodeMaybeBase64(body);
                int last = decoded.LastIndexOf('@');
                if (last < 0) throw new ArgumentException("لینک Shadowsocks نامعتبر است");
                userInfo = decoded.Substring(0, last);
                hostPort = decoded.Substring(last + 1);
            }
            int colon = userInfo.IndexOf(':');
            method = colon < 0 ? userInfo : userInfo.Substring(0, colon);
            password = colon < 0 ? "" : userInfo.Substring(colon + 1);
            int pc = hostPort.LastIndexOf(':');
            if (pc < 0) throw new ArgumentException("پورت Shadowsocks ندارد");
            address = hostPort.Substring(0, pc).Trim('[', ']');
            port = int.Parse(hostPort.Substring(pc + 1));
        }

        private static BuiltConfig BuildSs(string link, BuildOptions opts)
        {
            string address, method, password; int port;
            ParseSs(link, out address, out port, out method, out password);
            var settings = Json.D("servers", Json.L(Json.D("address", address, "port", port, "method", method, "password", password)));
            return Finish("shadowsocks", settings, null, address, port, "Shadowsocks/" + method, opts, "");
        }

        private static bool IsPublicIpLiteral(string host)
        {
            IPAddress ip;
            if (!IPAddress.TryParse(host, out ip)) return false;
            if (IPAddress.IsLoopback(ip)) return false;
            if (ip.AddressFamily == AddressFamily.InterNetworkV6)
            {
                if (ip.IsIPv6LinkLocal || ip.IsIPv6SiteLocal) return false;
                return (ip.GetAddressBytes()[0] & 0xfe) != 0xfc;
            }
            var b = ip.GetAddressBytes();
            if (b[0] == 0 || b[0] == 10 || b[0] == 127) return false;
            if (b[0] == 172 && b[1] >= 16 && b[1] <= 31) return false;
            if (b[0] == 192 && b[1] == 168) return false;
            if (b[0] == 169 && b[1] == 254) return false;
            if (b[0] == 100 && b[1] >= 64 && b[1] <= 127) return false;
            return true;
        }

        // ---------------------------------------------------------------- کانفیگ کامل Xray
        private static BuiltConfig Finish(string protocol, Dictionary<string, object> settings, Dictionary<string, object> stream,
            string address, int port, string label, BuildOptions opts, string flow)
        {
            var proxy = Json.D("tag", "proxy", "protocol", protocol, "settings", settings);
            proxy["streamSettings"] = stream ?? Json.D("sockopt", Json.D("domainStrategy", "UseIPv4"));

            var outbounds = Json.L(
                proxy,
                Json.D("tag", "direct", "protocol", "freedom", "streamSettings", Json.D("sockopt", Json.D("domainStrategy", "UseIPv4"))),
                Json.D("tag", "block", "protocol", "blackhole"));

            if (opts.Fragment != "off")
            {
                string packets, length, interval;
                FragmentOf(opts.Fragment, out packets, out length, out interval);
                outbounds.Add(Json.D("tag", "fragment", "protocol", "freedom",
                    "settings", Json.D("fragment", Json.D("packets", packets, "length", length, "interval", interval)),
                    "streamSettings", Json.D("sockopt", Json.D("tcpNoDelay", true))));
            }

            var sniffing = Json.D("enabled", true, "destOverride", Json.L("http", "tls", "quic"));
            var inbounds = new List<object>();
            if (!opts.TestOnly)
            {
                inbounds.Add(Json.D("tag", "socks-in", "port", opts.SocksPort, "listen", "127.0.0.1", "protocol", "socks",
                    "settings", Json.D("udp", true), "sniffing", sniffing));
            }
            inbounds.Add(Json.D("tag", "http-in", "port", opts.HttpPort, "listen", "127.0.0.1", "protocol", "http",
                "settings", Json.D(), "sniffing", sniffing));
            if (opts.ApiPort > 0)
            {
                inbounds.Add(Json.D("tag", "api", "port", opts.ApiPort, "listen", "127.0.0.1", "protocol", "dokodemo-door",
                    "settings", Json.D("address", "127.0.0.1")));
            }

            var rules = new List<object>();
            if (opts.ApiPort > 0) rules.Add(Json.D("type", "field", "inboundTag", Json.L("api"), "outboundTag", "api"));
            if (flow.Contains("xtls-rprx-vision"))
                rules.Add(Json.D("type", "field", "network", "udp", "port", "443", "outboundTag", "block"));
            rules.Add(Json.D("type", "field", "ip", Json.L("1.1.1.1/32", "8.8.8.8/32"), "port", "53", "outboundTag", "direct"));
            if (opts.DirectIran)
            {
                rules.Add(Json.D("type", "field", "ip", Json.L("geoip:private", "geoip:ir"), "outboundTag", "direct"));
                rules.Add(Json.D("type", "field", "domain", Json.L("domain:ir"), "outboundTag", "direct"));
            }
            else
            {
                rules.Add(Json.D("type", "field", "ip", Json.L("geoip:private"), "outboundTag", "direct"));
            }

            var root = Json.D(
                "log", Json.D("loglevel", opts.LogLevel),
                "dns", Json.D("servers", Json.L("1.1.1.1", "8.8.8.8", "localhost"), "queryStrategy", "UseIPv4"),
                "inbounds", inbounds,
                "outbounds", outbounds,
                "routing", Json.D("domainStrategy", "AsIs", "rules", rules));
            if (opts.ApiPort > 0)
            {
                root["stats"] = Json.D();
                root["api"] = Json.D("tag", "api", "services", Json.L("StatsService"));
                root["policy"] = Json.D("system", Json.D("statsOutboundUplink", true, "statsOutboundDownlink", true));
            }
            return new BuiltConfig { Json = Json.Dump(root), Address = address, Port = port, Protocol = label };
        }
    }
}
