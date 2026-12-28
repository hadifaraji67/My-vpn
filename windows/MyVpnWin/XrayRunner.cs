using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

namespace MyVpnWin
{
    /// <summary>اگر برنامه ببندد/کرش کند، ویندوز پردازش‌های Xray را هم می‌بندد.</summary>
    internal static class JobObject
    {
        private static IntPtr job = IntPtr.Zero;

        [StructLayout(LayoutKind.Sequential)]
        private struct IO_COUNTERS { public ulong a, b, c, d, e, f; }

        [StructLayout(LayoutKind.Sequential)]
        private struct BASIC_LIMITS
        {
            public long PerProcessUserTimeLimit, PerJobUserTimeLimit;
            public uint LimitFlags;
            public UIntPtr MinimumWorkingSetSize, MaximumWorkingSetSize;
            public uint ActiveProcessLimit;
            public UIntPtr Affinity;
            public uint PriorityClass, SchedulingClass;
        }

        [StructLayout(LayoutKind.Sequential)]
        private struct EXTENDED_LIMITS
        {
            public BASIC_LIMITS Basic;
            public IO_COUNTERS Io;
            public UIntPtr ProcessMemoryLimit, JobMemoryLimit, PeakProcessMemoryUsed, PeakJobMemoryUsed;
        }

        [DllImport("kernel32.dll", CharSet = CharSet.Unicode)]
        private static extern IntPtr CreateJobObject(IntPtr attrs, string name);
        [DllImport("kernel32.dll")]
        private static extern bool SetInformationJobObject(IntPtr job, int infoClass, IntPtr info, uint len);
        [DllImport("kernel32.dll")]
        private static extern bool AssignProcessToJobObject(IntPtr job, IntPtr process);

        public static void Add(Process p)
        {
            try
            {
                if (job == IntPtr.Zero)
                {
                    job = CreateJobObject(IntPtr.Zero, null);
                    var info = new EXTENDED_LIMITS();
                    info.Basic.LimitFlags = 0x2000; // JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
                    int size = Marshal.SizeOf(typeof(EXTENDED_LIMITS));
                    IntPtr ptr = Marshal.AllocHGlobal(size);
                    Marshal.StructureToPtr(info, ptr, false);
                    SetInformationJobObject(job, 9, ptr, (uint)size);
                    Marshal.FreeHGlobal(ptr);
                }
                AssignProcessToJobObject(job, p.Handle);
            }
            catch (Exception) { /* ویندوز ۷ بدون Job تو در تو: اشکالی ندارد */ }
        }
    }

    internal sealed class XrayProcess
    {
        public static string CoreDir { get { return Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "core"); } }
        public static string ExePath { get { return Path.Combine(CoreDir, "xray.exe"); } }
        public static bool CoreExists() { return File.Exists(ExePath); }

        private Process proc;
        public event Action<string> Output;

        public bool Running { get { try { return proc != null && !proc.HasExited; } catch (Exception) { return false; } } }
        public int ExitCode { get { try { return proc != null && proc.HasExited ? proc.ExitCode : 0; } catch (Exception) { return 0; } } }

        /// <summary>کانفیگ را با خود Xray (run -test) بررسی می‌کند. خروجی: null یعنی سالم، وگرنه متن خطا.</summary>
        public static string TestConfig(string configPath)
        {
            try
            {
                var psi = new ProcessStartInfo(ExePath, "run -test -c \"" + configPath + "\"");
                psi.WorkingDirectory = CoreDir;
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.RedirectStandardOutput = true;
                psi.RedirectStandardError = true;
                psi.EnvironmentVariables["XRAY_LOCATION_ASSET"] = CoreDir;
                var sb = new StringBuilder();
                DataReceivedEventHandler h = (s, e) => { if (e.Data != null) lock (sb) { sb.AppendLine(e.Data); } };
                using (var p = new Process { StartInfo = psi })
                {
                    p.OutputDataReceived += h; p.ErrorDataReceived += h;
                    p.Start();
                    p.BeginOutputReadLine(); p.BeginErrorReadLine();
                    if (!p.WaitForExit(10000)) { try { p.Kill(); } catch (Exception) { } return "بررسی کانفیگ زمان‌بر شد"; }
                    p.WaitForExit();
                }
                string text; lock (sb) { text = sb.ToString(); }
                if (text.Contains("Configuration OK")) return null;
                string best = null;
                foreach (var raw in text.Split('\n'))
                {
                    var l = raw.Trim();
                    if (l.Length == 0) continue;
                    if (l.IndexOf("ailed", StringComparison.Ordinal) >= 0 || l.IndexOf("error", StringComparison.OrdinalIgnoreCase) >= 0) best = l;
                }
                if (best == null) best = text.Trim();
                int gt = best.LastIndexOf("> ", StringComparison.Ordinal);   // آخرین علت در زنجیره خطا
                if (gt >= 0 && gt + 2 < best.Length) best = best.Substring(gt + 2);
                return best.Length > 230 ? best.Substring(0, 230) : best;
            }
            catch (Exception e) { return e.Message; }
        }

        public bool Start(string configPath)
        {
            Stop();
            var psi = new ProcessStartInfo(ExePath, "run -c \"" + configPath + "\"");
            psi.WorkingDirectory = CoreDir;
            psi.UseShellExecute = false;
            psi.CreateNoWindow = true;
            psi.RedirectStandardOutput = true;
            psi.RedirectStandardError = true;
            psi.StandardOutputEncoding = Encoding.UTF8;
            psi.StandardErrorEncoding = Encoding.UTF8;
            psi.EnvironmentVariables["XRAY_LOCATION_ASSET"] = CoreDir;
            proc = new Process { StartInfo = psi, EnableRaisingEvents = true };
            DataReceivedEventHandler h = (s, e) => { if (!string.IsNullOrEmpty(e.Data) && Output != null) Output(e.Data); };
            proc.OutputDataReceived += h;
            proc.ErrorDataReceived += h;
            try
            {
                proc.Start();
                JobObject.Add(proc);
                proc.BeginOutputReadLine();
                proc.BeginErrorReadLine();
                return true;
            }
            catch (Exception e)
            {
                if (Output != null) Output("[خطا] اجرای هسته ممکن نشد: " + e.Message);
                return false;
            }
        }

        public bool WaitPort(int port, int timeoutMs)
        {
            var sw = Stopwatch.StartNew();
            while (sw.ElapsedMilliseconds < timeoutMs)
            {
                if (!Running) return false;
                try
                {
                    using (var c = new TcpClient())
                    {
                        var ar = c.BeginConnect("127.0.0.1", port, null, null);
                        if (ar.AsyncWaitHandle.WaitOne(250) && c.Connected) { c.EndConnect(ar); return true; }
                    }
                }
                catch (Exception) { }
                Thread.Sleep(120);
            }
            return false;
        }

        public void Stop()
        {
            try
            {
                if (proc != null)
                {
                    if (!proc.HasExited) { proc.Kill(); proc.WaitForExit(2500); }
                    proc.Dispose();
                }
            }
            catch (Exception) { }
            proc = null;
        }
    }

    internal static class XrayStats
    {
        /// <summary>جمع بایت‌های آپلود/دانلود خروجی proxy از API آمار Xray.</summary>
        public static bool Query(int apiPort, out long up, out long down)
        {
            up = 0; down = 0;
            try
            {
                var psi = new ProcessStartInfo(XrayProcess.ExePath,
                    "api statsquery -s 127.0.0.1:" + apiPort + " -pattern \"outbound>>>proxy>>>traffic\"");
                psi.WorkingDirectory = XrayProcess.CoreDir;
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.RedirectStandardOutput = true;
                psi.RedirectStandardError = true;
                using (var p = Process.Start(psi))
                {
                    string output = p.StandardOutput.ReadToEnd();
                    if (!p.WaitForExit(4000)) { try { p.Kill(); } catch (Exception) { } return false; }
                    var root = Json.ParseObject(output);
                    object statObj;
                    if (!root.TryGetValue("stat", out statObj)) return true;
                    var list = statObj as System.Collections.ArrayList;
                    if (list == null) return true;
                    foreach (var item in list)
                    {
                        var d = item as Dictionary<string, object>;
                        if (d == null) continue;
                        string name = Json.Str(d, "name");
                        long v;
                        if (!long.TryParse(Json.Str(d, "value", "0"), out v)) v = 0;
                        if (name.EndsWith(">>>uplink")) up += v;
                        else if (name.EndsWith(">>>downlink")) down += v;
                    }
                    return true;
                }
            }
            catch (Exception) { return false; }
        }
    }
}
