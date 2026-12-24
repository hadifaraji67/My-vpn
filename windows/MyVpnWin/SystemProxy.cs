using System;
using System.Runtime.InteropServices;
using Microsoft.Win32;

namespace MyVpnWin
{
    /// <summary>تنظیم و بازگردانی پروکسی سیستم ویندوز (WinINET).</summary>
    internal static class SystemProxy
    {
        private const string KeyPath = @"Software\Microsoft\Windows\CurrentVersion\Internet Settings";

        [DllImport("wininet.dll", SetLastError = true)]
        private static extern bool InternetSetOption(IntPtr hInternet, int option, IntPtr buffer, int length);

        private static void Notify()
        {
            InternetSetOption(IntPtr.Zero, 39, IntPtr.Zero, 0); // SETTINGS_CHANGED
            InternetSetOption(IntPtr.Zero, 37, IntPtr.Zero, 0); // REFRESH
        }

        public static void Enable(string server)
        {
            using (var k = Registry.CurrentUser.OpenSubKey(KeyPath, true))
            {
                if (k == null) return;
                if (!Store.Data.ProxyApplied)
                {
                    Store.Data.PrevProxyEnable = Convert.ToInt32(k.GetValue("ProxyEnable", 0));
                    Store.Data.PrevProxyServer = Convert.ToString(k.GetValue("ProxyServer", ""));
                    Store.Data.PrevProxyOverride = Convert.ToString(k.GetValue("ProxyOverride", ""));
                    Store.Data.ProxyApplied = true;
                    Store.Save();
                }
                k.SetValue("ProxyEnable", 1, RegistryValueKind.DWord);
                k.SetValue("ProxyServer", server, RegistryValueKind.String);
                k.SetValue("ProxyOverride", "localhost;127.*;10.*;172.16.*;172.17.*;172.18.*;172.19.*;172.2*;172.30.*;172.31.*;192.168.*;<local>", RegistryValueKind.String);
            }
            Notify();
        }

        public static void Restore()
        {
            if (!Store.Data.ProxyApplied) return;
            try
            {
                using (var k = Registry.CurrentUser.OpenSubKey(KeyPath, true))
                {
                    if (k != null)
                    {
                        k.SetValue("ProxyEnable", Store.Data.PrevProxyEnable, RegistryValueKind.DWord);
                        if (string.IsNullOrEmpty(Store.Data.PrevProxyServer)) { try { k.DeleteValue("ProxyServer", false); } catch (Exception) { } }
                        else k.SetValue("ProxyServer", Store.Data.PrevProxyServer, RegistryValueKind.String);
                        if (string.IsNullOrEmpty(Store.Data.PrevProxyOverride)) { try { k.DeleteValue("ProxyOverride", false); } catch (Exception) { } }
                        else k.SetValue("ProxyOverride", Store.Data.PrevProxyOverride, RegistryValueKind.String);
                    }
                }
            }
            catch (Exception) { }
            Store.Data.ProxyApplied = false;
            Store.Save();
            Notify();
        }

        public static void SetAutoStart(bool on)
        {
            try
            {
                using (var k = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Run", true))
                {
                    if (k == null) return;
                    if (on) k.SetValue("MyVPN", "\"" + System.Windows.Forms.Application.ExecutablePath + "\" --minimized");
                    else k.DeleteValue("MyVPN", false);
                }
            }
            catch (Exception) { }
        }
    }
}
