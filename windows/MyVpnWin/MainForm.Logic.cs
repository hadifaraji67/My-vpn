using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Linq;
using System.Threading;
using System.Windows.Forms;

namespace MyVpnWin
{
    /// <summary>منطق برنامه (بخش دوم): اتصال، قطع، اتصال هوشمند، آمار، اشتراک‌ها و سینی سیستم.</summary>
    internal sealed partial class MainForm
    {
        private bool exiting, trayHintShown, loadingSubs, statsBusy, hiddenInit;
        private volatile bool connected, searching, busy;

        private XrayProcess core;
        private string currentLink = "";
        private BuiltConfig currentConfig;
        private int apiPort;
        private DateTime connectedAt;
        private long lastUp, lastDown, sessionUp, sessionDown, lastDownDelta;
        private readonly Stopwatch statsWatch = new Stopwatch();
        private int watchdogFails;
        private List<string> links = new List<string>();

        private System.Windows.Forms.Timer clockTimer, statsTimer, watchdogTimer;

        public MainForm(bool minimized)
        {
            hiddenInit = minimized;
            InitializeUi();
            LoadSettingsToUi();
            var h = Handle; // ساخت دستگیره برای UI() حتی وقتی پنجره پنهان است
            Subscriptions.Log += AppLog;

            clockTimer = new System.Windows.Forms.Timer { Interval = 1000 };
            clockTimer.Tick += (s, e) => { if (connected) lblTimer.Text = (DateTime.Now - connectedAt).ToString(@"hh\:mm\:ss"); };
            statsTimer = new System.Windows.Forms.Timer { Interval = 2000 };
            statsTimer.Tick += (s, e) => PollStats();
            watchdogTimer = new System.Windows.Forms.Timer { Interval = 20000 };
            watchdogTimer.Tick += (s, e) => WatchdogTick();

            FormClosing += OnFormClosing;
            Microsoft.Win32.SystemEvents.SessionEnding += (s, e) => { try { Disconnect(); } catch (Exception) { } };
            AppDomain.CurrentDomain.ProcessExit += (s, e) => { try { StopCore(); SystemProxy.Restore(); } catch (Exception) { } };

            // اگر دفعه قبل برنامه ناگهانی بسته شده و پروکسی سیستم مانده، پاکش کن
            if (Store.Data.ProxyApplied) SystemProxy.Restore();
            if (!XrayProcess.CoreExists()) AppLog("[هشدار] فایل هسته (core\\xray.exe) کنار برنامه پیدا نشد.");
            else AppLog("MyVPN آماده است.");
            UpdateTotals(0, 0);
        }

        protected override void SetVisibleCore(bool value)
        {
            if (hiddenInit) { hiddenInit = false; value = false; }
            base.SetVisibleCore(value);
        }

        // ------------------------------------------------------------------ ابزار
        private void UI(Action a)
        {
            try
            {
                if (IsDisposed || !IsHandleCreated) return;
                if (InvokeRequired) BeginInvoke(a); else a();
            }
            catch (Exception) { }
        }

        public void AppLog(string line)
        {
            var s = DateTime.Now.ToString("HH:mm:ss") + "  " + line;
            UI(() =>
            {
                txtLog.AppendText(s + Environment.NewLine);
                if (txtLog.TextLength > 60000) txtLog.Text = txtLog.Text.Substring(txtLog.TextLength - 40000);
            });
        }

        private void LogXray(string line) { AppLog("[Xray] " + line); }

        private void Info(string msg, MessageBoxIcon icon = MessageBoxIcon.Information)
        {
            MessageBox.Show(this, msg, "MyVPN", MessageBoxButtons.OK, icon, MessageBoxDefaultButton.Button1,
                MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign);
        }

        private BuildOptions MakeOptions()
        {
            var d = Store.Data;
            return new BuildOptions { SocksPort = d.SocksPort, HttpPort = d.HttpPort, ApiPort = apiPort, DirectIran = d.DirectIran, Fragment = d.Fragment, LogLevel = "warning" };
        }

        // ------------------------------------------------------------------ وضعیت‌های UI
        private void SetUiIdle()
        {
            ring.Mode = RingMode.Idle;
            lblStatus.Text = "●  قطع"; lblStatus.ForeColor = Muted;
            lblTimer.Text = "00:00:00";
            lblHint.Text = "برای اتصال لمس کنید";
            lblDownSpeed.Text = "0.00 MB/s"; lblUpSpeed.Text = "0.00 MB/s";
            UpdateTotals(0, 0);
            lblCurrent.Text = "کانفیگ فعلی: —";
            tray.Text = "MyVPN - قطع";
            miToggle.Text = "اتصال";
        }

        private void SetUiSearching()
        {
            ring.Mode = RingMode.Searching; ring.SetProgress(3);
            lblStatus.Text = "●  در حال اتصال..."; lblStatus.ForeColor = ColorTranslator.FromHtml("#D97706");
            lblTimer.Text = "3%";
            lblHint.Text = "برای لغو بزنید";
            tray.Text = "MyVPN - در حال اتصال";
        }

        private void SetUiConnected()
        {
            ring.Mode = RingMode.Connected;
            lblStatus.Text = "●  متصل"; lblStatus.ForeColor = Accent;
            lblHint.Text = "برای قطع اتصال بزنید";
            lblCurrent.Text = "کانفیگ فعلی: " + currentConfig.Address + ":" + currentConfig.Port + "  (" + currentConfig.Protocol + ")";
            tray.Text = "MyVPN - متصل";
            miToggle.Text = "قطع";
        }

        private void SetProgress(int pct, string msg)
        {
            UI(() =>
            {
                ring.SetProgress(pct);
                lblTimer.Text = pct + "%";
                if (!string.IsNullOrEmpty(msg)) lblCurrent.Text = msg;
            });
        }

        private void UpdateTotals(long sessDown, long sessUp)
        {
            lblDownTotal.Text = "جلسه: " + Store.FormatBytes(sessDown) + "\nامروز: " + Store.FormatBytes(Store.TodayRx());
            lblUpTotal.Text = "جلسه: " + Store.FormatBytes(sessUp) + "\nامروز: " + Store.FormatBytes(Store.TodayTx());
        }

        // ------------------------------------------------------------------ اتصال و قطع
        private void ToggleConnection()
        {
            if (searching) { NodeTester.Cancelled = true; AppLog("لغو جستجو..."); return; }
            if (connected) { Disconnect(); return; }
            if (busy) return;
            StartConnect(null);
        }

        private void StartConnect(string forcedLink)
        {
            if (!XrayProcess.CoreExists())
            {
                Info("هسته Xray پیدا نشد. پوشه «core» باید کنار MyVPN.exe باشد.", MessageBoxIcon.Warning);
                return;
            }
            if (Store.Data.Subs.Count == 0)
            {
                Info("اول یک اشتراک یا کانفیگ اضافه کنید.");
                ShowPage(2);
                return;
            }
            searching = true; busy = true;
            NodeTester.Cancelled = false;
            SetUiSearching();
            var th = new Thread(() =>
            {
                try { ConnectWorker(forcedLink); }
                catch (Exception e) { AppLog("[خطا] " + e.Message); UI(SetUiIdle); }
                finally { searching = false; busy = false; }
            });
            th.IsBackground = true;
            th.Start();
        }

        private void ConnectWorker(string forcedLink)
        {
            SetProgress(3, "در حال دریافت اشتراک‌ها...");
            AppLog("[اتصال] آماده‌سازی اشتراک‌ها...");
            var all = Subscriptions.AllLinks(false, AppLog);
            AppLog("[اتصال] " + all.Count + " کانفیگ آماده شد");
            UI(() => { links = all; RenderConfigs(); });
            if (all.Count == 0)
            {
                UI(() => { SetUiIdle(); Info("هیچ کانفیگ معتبری در اشتراک‌ها پیدا نشد. اشتراک‌ها را بروزرسانی کنید."); ShowPage(2); });
                return;
            }
            string link = forcedLink;
            if (link == null)
            {
                if (Store.Data.SmartConnect && all.Count > 1)
                {
                    var r = NodeTester.SmartFind(all, MakeOptions(), SetProgress, AppLog);
                    if (r == null)
                    {
                        bool cancelled = NodeTester.Cancelled;
                        AppLog(cancelled ? "[هوشمند] لغو شد" : "[هوشمند] کانفیگ سالمی پیدا نشد؛ اشتراک را بروزرسانی کنید یا بعداً دوباره تلاش کنید");
                        UI(() => { SetUiIdle(); lblCurrent.Text = cancelled ? "جستجو لغو شد" : "هیچ کانفیگی با اینترنت واقعی پیدا نشد"; });
                        return;
                    }
                    link = r.Link;
                }
                else
                {
                    link = all.FirstOrDefault(l => { try { ConfigBuilder.Build(l, new BuildOptions()); return true; } catch (Exception) { return false; } });
                    if (link == null) { UI(() => { SetUiIdle(); Info("هیچ کانفیگ معتبری پیدا نشد."); }); return; }
                }
            }
            SetProgress(92, "راه‌اندازی اتصال...");
            string err = StartCore(link);
            if (err != null)
            {
                AppLog("[خطا] " + err);
                UI(() => { SetUiIdle(); Info(err, MessageBoxIcon.Warning); });
            }
        }

        /// <summary>هسته را با این کانفیگ راه می‌اندازد. خروجی: پیام خطا یا null.</summary>
        private string StartCore(string link)
        {
            StopCore();
            apiPort = NodeTester.FreePort();
            var opts = MakeOptions();
            BuiltConfig cfg;
            try { cfg = ConfigBuilder.Build(link, opts); }
            catch (Exception e) { return "کانفیگ نامعتبر: " + e.Message; }

            string file = Path.Combine(Store.Dir, "config.json");
            File.WriteAllText(file, cfg.Json);
            string cfgErr = XrayProcess.TestConfig(file);
            if (cfgErr != null)
            {
                Store.MarkSmart(NodeTester.KeyOf(link), false, NodeTester.ProfileTag(link));
                return "Xray این کانفیگ را رد کرد: " + cfgErr;
            }
            var x = new XrayProcess();
            x.Output += LogXray;
            if (!x.Start(file)) return "اجرای هسته ممکن نشد.";
            if (!x.WaitPort(opts.HttpPort, 10000))
            {
                x.Stop();
                return "هسته روی پورت HTTP (" + opts.HttpPort + ") بالا نیامد؛ شاید پورت اشغال است. در تنظیمات پورت را عوض کنید.";
            }
            core = x; currentLink = link; currentConfig = cfg;
            if (Store.Data.SystemProxy) SystemProxy.Enable("127.0.0.1:" + opts.HttpPort);
            connectedAt = DateTime.Now;
            lastUp = 0; lastDown = 0; sessionUp = 0; sessionDown = 0; lastDownDelta = 0; watchdogFails = 0;
            statsWatch.Restart();
            connected = true;
            AppLog("[اتصال] " + cfg.Protocol + " " + cfg.Address + ":" + cfg.Port);
            UI(() =>
            {
                SetUiConnected();
                clockTimer.Start(); statsTimer.Start(); watchdogTimer.Start();
            });
            return null;
        }

        private void StopCore()
        {
            var c = core;
            core = null;
            if (c != null) { c.Output -= LogXray; c.Stop(); }
        }

        private void Disconnect()
        {
            connected = false;
            UI(() => { clockTimer.Stop(); statsTimer.Stop(); watchdogTimer.Stop(); });
            StopCore();
            SystemProxy.Restore();
            AppLog("[قطع] اتصال قطع شد.");
            UI(SetUiIdle);
        }

        // ------------------------------------------------------------------ آمار ترافیک و پایش سلامت
        private void PollStats()
        {
            if (!connected || statsBusy) return;
            statsBusy = true;
            int port = apiPort;
            ThreadPool.QueueUserWorkItem(delegate
            {
                try
                {
                    long up, down;
                    if (!XrayStats.Query(port, out up, out down)) return;
                    double secs = Math.Max(0.5, statsWatch.Elapsed.TotalSeconds);
                    statsWatch.Restart();
                    long dUp = up - lastUp, dDown = down - lastDown;
                    if (dUp < 0 || dDown < 0) { dUp = up; dDown = down; }
                    lastUp = up; lastDown = down;
                    sessionUp += dUp; sessionDown += dDown; lastDownDelta = dDown;
                    Store.AddTraffic(dDown, dUp);
                    UI(() =>
                    {
                        lblDownSpeed.Text = ((dDown / 1048576.0) / secs).ToString("0.00") + " MB/s";
                        lblUpSpeed.Text = ((dUp / 1048576.0) / secs).ToString("0.00") + " MB/s";
                        UpdateTotals(sessionDown, sessionUp);
                    });
                }
                finally { statsBusy = false; }
            });
        }

        private void WatchdogTick()
        {
            if (!connected || busy) return;
            if (lastDownDelta > 40000) { watchdogFails = 0; return; } // ترافیک واقعی در جریان است
            int port = Store.Data.HttpPort;
            ThreadPool.QueueUserWorkItem(delegate
            {
                if (!connected || busy) return;
                if (NodeTester.HealthCheck(port)) { watchdogFails = 0; return; }
                watchdogFails++;
                AppLog("[پایش] تست سلامت ناموفق (" + watchdogFails + "/3)");
                if (watchdogFails >= 3) { watchdogFails = 0; SwitchConfigAsync(false); }
            });
        }

        // ------------------------------------------------------------------ تغییر کانفیگ
        private void SwitchConfigAsync(bool manual)
        {
            if (busy) return;
            if (!connected && !manual) return;
            busy = true;
            UI(() => lblCurrent.Text = "در حال تغییر کانفیگ...");
            var th = new Thread(() =>
            {
                try
                {
                    var all = Subscriptions.AllLinks(false, AppLog);
                    if (all.Count == 0) { AppLog("[تغییر] کانفیگی وجود ندارد"); return; }
                    string cur = currentLink.Length > 0 ? NodeTester.KeyOf(currentLink) : "";
                    var cand = Enumerable.Range(0, all.Count).Where(i => NodeTester.KeyOf(all[i]) != cur)
                        .OrderBy(i => Store.RecentlyFailed(NodeTester.KeyOf(all[i])))
                        .ThenBy(i => { var p = Store.Ping(NodeTester.KeyOf(all[i])); return p < 0 ? long.MaxValue : p; })
                        .Take(6).ToList();
                    foreach (int i in cand)
                    {
                        string key = NodeTester.KeyOf(all[i]);
                        string err = StartCore(all[i]);
                        if (err != null) { Store.MarkSmart(key, false, NodeTester.ProfileTag(all[i])); continue; }
                        bool ok = NodeTester.HealthCheck(Store.Data.HttpPort);
                        Store.MarkSmart(key, ok, NodeTester.ProfileTag(all[i]));
                        if (ok) { AppLog("[تغییر] کانفیگ جدید سالم است: " + key); return; }
                    }
                    AppLog("[تغییر] کانفیگ سالمی پیدا نشد؛ اتصال قطع شد");
                    Disconnect();
                }
                catch (Exception e) { AppLog("[خطا] " + e.Message); }
                finally { busy = false; }
            });
            th.IsBackground = true;
            th.Start();
        }

        // ------------------------------------------------------------------ لیست کانفیگ‌ها
        private void RefreshConfigList(bool reload)
        {
            if (!reload && links.Count > 0) { RenderConfigs(); return; }
            lblConfigsStatus.Text = "در حال بارگذاری...";
            var th = new Thread(() =>
            {
                var all = Subscriptions.AllLinks(reload, AppLog);
                UI(() => { links = all; RenderConfigs(); });
            });
            th.IsBackground = true;
            th.Start();
        }

        private void RenderConfigs()
        {
            string q = (txtSearch.Text ?? "").Trim().ToLowerInvariant();
            var rows = new List<KeyValuePair<int, string>>();
            for (int i = 0; i < links.Count; i++)
            {
                string host; int port;
                if (!ConfigBuilder.TryAddressPort(links[i], out host, out port)) continue;
                string name = ConfigBuilder.DisplayName(links[i]);
                string title = (name.Length > 0 ? name + "  " : "") + host + ":" + port;
                if (q.Length > 0 && title.ToLowerInvariant().IndexOf(q, StringComparison.Ordinal) < 0
                    && ConfigBuilder.Tags(links[i]).ToLowerInvariant().IndexOf(q, StringComparison.Ordinal) < 0
                    && ConfigBuilder.ProtocolName(links[i]).ToLowerInvariant().IndexOf(q, StringComparison.Ordinal) < 0) continue;
                rows.Add(new KeyValuePair<int, string>(i, Store.Key(host, port)));
            }
            var ordered = rows.OrderByDescending(r => Store.IsFavorite(r.Value))
                .ThenBy(r => { var p = Store.Ping(r.Value); return p < 0 ? long.MaxValue : p; })
                .ThenBy(r => r.Key).ToList();
            lvConfigs.BeginUpdate();
            lvConfigs.Items.Clear();
            foreach (var r in ordered)
            {
                string link = links[r.Key];
                string name = ConfigBuilder.DisplayName(link);
                long ping = Store.Ping(r.Value);
                var it = new ListViewItem(Store.IsFavorite(r.Value) ? "⭐" : "");
                it.SubItems.Add((name.Length > 0 ? name + "  " : "") + r.Value);
                string tags = ConfigBuilder.Tags(link);
                it.SubItems.Add(ConfigBuilder.ProtocolName(link) + (tags.Length > 0 ? " " + tags : ""));
                it.SubItems.Add(ping > 0 ? ping + " ms" : "—");
                it.Tag = link;
                lvConfigs.Items.Add(it);
            }
            lvConfigs.EndUpdate();
            lblConfigsStatus.Text = lvConfigs.Items.Count + " کانفیگ • برای اتصال دوبار کلیک کنید";
        }

        private string SelectedLink()
        {
            return lvConfigs.SelectedItems.Count > 0 ? lvConfigs.SelectedItems[0].Tag as string : null;
        }

        private void ConnectSelected()
        {
            string link = SelectedLink();
            if (link == null) { Info("یک کانفیگ را از لیست انتخاب کنید."); return; }
            if (searching || busy) return;
            if (connected)
            {
                busy = true;
                UI(() => lblCurrent.Text = "در حال اتصال به کانفیگ انتخابی...");
                var th = new Thread(() =>
                {
                    try
                    {
                        string err = StartCore(link);
                        if (err != null) { AppLog("[خطا] " + err); UI(() => Info(err, MessageBoxIcon.Warning)); }
                    }
                    finally { busy = false; }
                });
                th.IsBackground = true; th.Start();
            }
            else StartConnect(link);
        }

        private void ToggleSelectedFavorite()
        {
            var link = SelectedLink();
            if (link == null) return;
            Store.ToggleFavorite(NodeTester.KeyOf(link));
            RenderConfigs();
        }

        private void PingAllAsync()
        {
            if (links.Count == 0) { RefreshConfigList(true); return; }
            btnPingAll.Enabled = false;
            lblConfigsStatus.Text = "در حال پینگ...";
            var copy = links.ToList();
            var th = new Thread(() =>
            {
                NodeTester.Cancelled = false;
                var subset = NodeTester.PickForPing(copy, 600);
                var res = NodeTester.PingSubset(copy, subset, 3000, (d, n) => UI(() => lblConfigsStatus.Text = "پینگ " + d + " از " + n));
                UI(() =>
                {
                    btnPingAll.Enabled = true;
                    RenderConfigs();
                    lblConfigsStatus.Text = res.Count + " از " + subset.Count + " کانفیگ پورت باز دارند"
                        + (subset.Count < copy.Count ? " (نمونه‌ای از " + copy.Count + " کانفیگ)" : "") + " • برای اتصال دوبار کلیک کنید";
                });
            });
            th.IsBackground = true; th.Start();
        }

        // ------------------------------------------------------------------ اشتراک‌ها
        private void RefreshSubsList()
        {
            loadingSubs = true;
            lvSubs.BeginUpdate();
            lvSubs.Items.Clear();
            foreach (var s in Store.Data.Subs.ToList())
            {
                var it = new ListViewItem(string.IsNullOrEmpty(s.Name) ? "بدون نام" : s.Name) { Checked = s.Enabled, Tag = s };
                it.SubItems.Add(Subscriptions.Count(s).ToString());
                it.SubItems.Add(Subscriptions.AgeLabel(s));
                lvSubs.Items.Add(it);
            }
            lvSubs.EndUpdate();
            loadingSubs = false;
            if (Store.Data.Subs.Count == 0) lblSubsStatus.Text = "هنوز اشتراکی اضافه نشده. «افزودن اشتراک» را بزنید.";
            else lblSubsStatus.Text = Store.Data.Subs.Count + " مورد • کانفیگ‌های موارد تیک‌خورده ادغام می‌شوند";
        }

        private void OnSubChecked(ListViewItem item)
        {
            if (loadingSubs) return;
            var s = item.Tag as Sub;
            if (s == null) return;
            s.Enabled = item.Checked;
            Store.Save();
            links = new List<string>();
        }

        private void AddSubscription()
        {
            string name, text;
            if (!AskSubscription(out name, out text)) return;
            var added = Subscriptions.Add(name, text);
            if (added == null) { Info("چیزی اضافه نشد (خالی یا تکراری)."); return; }
            links = new List<string>();
            RefreshSubsList();
            RefreshSubsAsync();
        }

        private void DeleteSelectedSub()
        {
            if (lvSubs.SelectedItems.Count == 0) return;
            var s = lvSubs.SelectedItems[0].Tag as Sub;
            if (s == null) return;
            if (MessageBox.Show(this, "«" + s.Name + "» حذف شود؟", "MyVPN", MessageBoxButtons.YesNo, MessageBoxIcon.Question,
                MessageBoxDefaultButton.Button2, MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign) != DialogResult.Yes) return;
            Store.Data.Subs.Remove(s);
            Store.Save();
            links = new List<string>();
            RefreshSubsList();
        }

        private void RefreshSubsAsync()
        {
            lblSubsStatus.Text = "در حال بروزرسانی...";
            var th = new Thread(() =>
            {
                int ok = 0, fail = 0, nodes = 0;
                foreach (var s in Store.Data.Subs.Where(x => x.Enabled && x.GetIsUrl()).ToList())
                {
                    try { var l = Subscriptions.FetchUrl(s.Value); if (l.Count > 0) { ok++; nodes += l.Count; } else fail++; }
                    catch (Exception e) { fail++; AppLog("[اشتراک] " + s.Name + ": " + e.Message); }
                }
                UI(() =>
                {
                    links = new List<string>();
                    RefreshSubsList();
                    lblSubsStatus.Text = "بروزرسانی شد: " + ok + " موفق" + (fail > 0 ? "، " + fail + " ناموفق" : "") + " • " + nodes + " کانفیگ";
                });
            });
            th.IsBackground = true; th.Start();
        }

        private bool AskSubscription(out string name, out string text)
        {
            name = ""; text = "";
            using (var f = new Form
            {
                Text = "افزودن اشتراک", ClientSize = new Size(440, 300), StartPosition = FormStartPosition.CenterParent,
                FormBorderStyle = FormBorderStyle.FixedDialog, MaximizeBox = false, MinimizeBox = false, ShowInTaskbar = false,
                RightToLeft = RightToLeft.Yes, RightToLeftLayout = true, Font = fText, BackColor = Bg
            })
            {
                var l1 = new Label { Text = "نام (اختیاری)", Left = 14, Top = 12, Width = 410, Height = 20 };
                var tbName = new TextBox { Left = 14, Top = 34, Width = 410 };
                var l2 = new Label { Text = "لینک اشتراک یا کانفیگ (هر خط یک مورد)", Left = 14, Top = 68, Width = 410, Height = 20 };
                var tbText = new TextBox { Left = 14, Top = 90, Width = 410, Height = 130, Multiline = true, ScrollBars = ScrollBars.Vertical, RightToLeft = RightToLeft.No };
                var paste = new Button { Text = "چسباندن از کلیپ‌بورد", Left = 14, Top = 228, Width = 150, Height = 30 };
                paste.Click += (s, e) => { if (Clipboard.ContainsText()) tbText.Text = Clipboard.GetText(); };
                var ok = new Button { Text = "افزودن", Left = 14, Top = 262, Width = 100, Height = 30, DialogResult = DialogResult.OK };
                var cancel = new Button { Text = "لغو", Left = 124, Top = 262, Width = 80, Height = 30, DialogResult = DialogResult.Cancel };
                f.Controls.AddRange(new Control[] { l1, tbName, l2, tbText, paste, ok, cancel });
                f.AcceptButton = ok; f.CancelButton = cancel;
                if (f.ShowDialog(this) != DialogResult.OK) return false;
                name = tbName.Text; text = tbText.Text;
                return text.Trim().Length > 0;
            }
        }

        // ------------------------------------------------------------------ پنجره و سینی
        private void ShowFromTray()
        {
            Show();
            WindowState = FormWindowState.Normal;
            Activate();
        }

        private void OnFormClosing(object sender, FormClosingEventArgs e)
        {
            if (!exiting && Store.Data.CloseToTray && e.CloseReason == CloseReason.UserClosing)
            {
                e.Cancel = true;
                Hide();
                if (!trayHintShown) { trayHintShown = true; tray.ShowBalloonTip(3000, "MyVPN", "برنامه در سینی سیستم در حال اجراست.", ToolTipIcon.Info); }
                return;
            }
            exiting = true;
            try { Disconnect(); } catch (Exception) { }
            tray.Visible = false;
        }

        private void ResetAllData()
        {
            if (MessageBox.Show(this, "همه اشتراک‌ها، علاقه‌مندی‌ها، تنظیمات و آمار پاک شود؟", "MyVPN", MessageBoxButtons.YesNo,
                MessageBoxIcon.Warning, MessageBoxDefaultButton.Button2, MessageBoxOptions.RtlReading | MessageBoxOptions.RightAlign) != DialogResult.Yes) return;
            if (connected) Disconnect();
            Store.ResetAll();
            SystemProxy.SetAutoStart(false);
            links = new List<string>();
            LoadSettingsToUi();
            RefreshSubsList();
            RenderConfigs();
            AppLog("[تنظیمات] همه داده‌ها پاک شد");
        }

        private void ExitApp()
        {
            exiting = true;
            Close();
            Application.Exit();
        }
    }
}
