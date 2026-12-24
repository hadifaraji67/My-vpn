using System;
using System.Linq;
using System.Threading;
using System.Windows.Forms;

namespace MyVpnWin
{
    internal static class Program
    {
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
