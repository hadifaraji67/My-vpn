using System;
using System.Linq;
using System.Threading;
using System.Windows.Forms;

namespace MyVpnWin
{
    internal static class Program
    {
        private static void CrashLog(Exception ex)
        {
            try
            {
                var f = System.IO.Path.Combine(Store.Dir, "crash.log");
                System.IO.File.AppendAllText(f, DateTime.Now.ToString("u") + "\r\n" + (ex == null ? "?" : ex.ToString()) + "\r\n\r\n");
            }
            catch (Exception) { }
        }

        [STAThread]
        private static void Main(string[] args)
        {
            bool createdNew;
            using (var mutex = new Mutex(true, "MyVPN.Windows.SingleInstance", out createdNew))
            {
                if (!createdNew)
                {
                    MessageBox.Show("MyVPN از قبل در حال اجراست؛ آیکون آن را در سینی سیستم (کنار ساعت) ببینید.", "MyVPN",
                        MessageBoxButtons.OK, MessageBoxIcon.Information, MessageBoxDefaultButton.Button1,
                        MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign);
                    return;
                }
                ThreadPool.SetMinThreads(32, 32);
                Application.SetUnhandledExceptionMode(UnhandledExceptionMode.CatchException);
                Application.ThreadException += (s, e) => CrashLog(e.Exception);
                AppDomain.CurrentDomain.UnhandledException += (s, e) => CrashLog(e.ExceptionObject as Exception);
                Application.EnableVisualStyles();
                Application.SetCompatibleTextRenderingDefault(false);
                Subscriptions.InitNetwork();
                Store.Load();
                bool minimized = args.Any(a => a == "--minimized") || Store.Data.StartMinimized;
                Application.Run(new MainForm(minimized));
            }
        }
    }
}
