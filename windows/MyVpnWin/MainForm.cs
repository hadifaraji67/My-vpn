using System;
using System.Collections.Generic;
using System.Drawing;
using System.Linq;
using System.Windows.Forms;

namespace MyVpnWin
{
    /// <summary>ساخت رابط کاربری (بخش اول): صفحه‌ها، ناوبری و کنترل‌ها.</summary>
    internal sealed partial class MainForm : Form
    {
        // ---- پالت (مثل نسخه اندروید، حالت روشن)
        private static readonly Color Bg = ColorTranslator.FromHtml("#F3F6FA");
        private static readonly Color Surface = Color.White;
        private static readonly Color Accent = ColorTranslator.FromHtml("#0E9F6E");
        private static readonly Color TextC = ColorTranslator.FromHtml("#0F172A");
        private static readonly Color Muted = ColorTranslator.FromHtml("#64748B");
        private static readonly Color Stroke = ColorTranslator.FromHtml("#E1E7EF");

        private readonly Font fText = new Font("Tahoma", 9f);
        private readonly Font fBold = new Font("Tahoma", 9f, FontStyle.Bold);
        private readonly Font fSmall = new Font("Tahoma", 8f);
        private readonly Font fTimer = new Font("Tahoma", 26f, FontStyle.Bold);
        private readonly Font fBig = new Font("Tahoma", 13f, FontStyle.Bold);
        private readonly Font fMono = new Font("Consolas", 8.5f);

        private Panel content;
        private readonly List<Panel> pages = new List<Panel>();
        private readonly List<Button> navButtons = new List<Button>();
        private Panel pageHome, pageConfigs, pageSubs, pageSettings, pageLog;

        // خانه
        private PowerRing ring;
        private Label lblStatus, lblTimer, lblHint, lblDownSpeed, lblDownTotal, lblUpSpeed, lblUpTotal, lblCurrent;

        // کانفیگ‌ها
        private ListView lvConfigs;
        private TextBox txtSearch;
        private Label lblConfigsStatus;
        private Button btnPingAll;

        // اشتراک‌ها
        private ListView lvSubs;
        private Label lblSubsStatus;

        // تنظیمات
        private CheckBox chkProxy, chkSmart, chkIran, chkTray, chkAuto, chkMin;
        private ComboBox cmbFragment;
        private NumericUpDown numSocks, numHttp;
        private bool loadingSettings;

        // گزارش‌ها
        private TextBox txtLog;

        private NotifyIcon tray;
        private ToolStripMenuItem miToggle;

        // ------------------------------------------------------------------ ابزار ساخت کنترل
        private Button Btn(string text, EventHandler onClick, bool primary)
        {
            var b = new Button
            {
                Text = text, FlatStyle = FlatStyle.Flat, Height = 34, AutoSize = true, AutoSizeMode = AutoSizeMode.GrowAndShrink,
                Padding = new Padding(8, 0, 8, 0), Cursor = Cursors.Hand, Font = fText, UseVisualStyleBackColor = false,
                BackColor = primary ? Accent : Surface, ForeColor = primary ? Color.White : TextC, Margin = new Padding(3)
            };
            b.FlatAppearance.BorderColor = primary ? Accent : Stroke;
            if (onClick != null) b.Click += onClick;
            return b;
        }

        private Label Lbl(string text, Font f, Color c, ContentAlignment align)
        {
            return new Label { Text = text, Font = f, ForeColor = c, TextAlign = align, AutoSize = false, Dock = DockStyle.Fill, BackColor = Color.Transparent };
        }

        private Panel Card()
        {
            var p = new Panel { BackColor = Surface, Dock = DockStyle.Fill, Margin = new Padding(4), Padding = new Padding(10, 8, 10, 8) };
            p.Paint += (s, e) =>
            {
                using (var pen = new Pen(Stroke)) e.Graphics.DrawRectangle(pen, 0, 0, p.Width - 1, p.Height - 1);
            };
            return p;
        }

        private void InitializeUi()
        {
            Text = "MyVPN";
            Font = fText;
            BackColor = Bg;
            ClientSize = new Size(440, 760);
            MinimumSize = new Size(420, 720);
            StartPosition = FormStartPosition.CenterScreen;
            RightToLeft = RightToLeft.Yes;
            RightToLeftLayout = true;
            try { Icon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch (Exception) { }

            content = new Panel { Dock = DockStyle.Fill, BackColor = Bg };
            var nav = new TableLayoutPanel { Dock = DockStyle.Bottom, Height = 44, ColumnCount = 5, RowCount = 1, BackColor = Surface };
            for (int i = 0; i < 5; i++) nav.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 20f));
            var navNames = new[] { "خانه", "کانفیگ‌ها", "اشتراک‌ها", "تنظیمات", "گزارش" };

            pageHome = BuildHome();
            pageConfigs = BuildConfigs();
            pageSubs = BuildSubs();
            pageSettings = BuildSettings();
            pageLog = BuildLog();
            pages.AddRange(new[] { pageHome, pageConfigs, pageSubs, pageSettings, pageLog });
            for (int i = 0; i < pages.Count; i++)
            {
                pages[i].Dock = DockStyle.Fill;
                pages[i].Visible = false;
                content.Controls.Add(pages[i]);
                int idx = i;
                var nb = new Button
                {
                    Text = navNames[i], Dock = DockStyle.Fill, FlatStyle = FlatStyle.Flat, Font = fText, Cursor = Cursors.Hand,
                    BackColor = Surface, ForeColor = Muted, Margin = new Padding(0), UseVisualStyleBackColor = false
                };
                nb.FlatAppearance.BorderSize = 0;
                nb.Click += (s, e) => ShowPage(idx);
                navButtons.Add(nb);
                nav.Controls.Add(nb, i, 0);
            }
            Controls.Add(content);
            Controls.Add(nav);
            nav.BringToFront();
            ShowPage(0);

            BuildTray();
        }

        private void ShowPage(int index)
        {
            for (int i = 0; i < pages.Count; i++)
            {
                pages[i].Visible = i == index;
                navButtons[i].ForeColor = i == index ? Accent : Muted;
                navButtons[i].Font = i == index ? fBold : fText;
            }
            if (index == 1) RefreshConfigList(false);
            if (index == 2) RefreshSubsList();
        }

        // ------------------------------------------------------------------ خانه
        private Panel BuildHome()
        {
            var page = new Panel { BackColor = Bg };
            var t = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 1, RowCount = 6, Padding = new Padding(12, 8, 12, 4), BackColor = Bg };
            t.RowStyles.Add(new RowStyle(SizeType.Absolute, 44));
            t.RowStyles.Add(new RowStyle(SizeType.Absolute, 54));
            t.RowStyles.Add(new RowStyle(SizeType.Absolute, 26));
            t.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            t.RowStyles.Add(new RowStyle(SizeType.Absolute, 96));
            t.RowStyles.Add(new RowStyle(SizeType.Absolute, 34));

            lblStatus = new Label
            {
                Text = "●  قطع", Font = fBold, ForeColor = Muted, BackColor = Surface, TextAlign = ContentAlignment.MiddleCenter,
                Anchor = AnchorStyles.None, AutoSize = false, Size = new Size(190, 32)
            };
            t.Controls.Add(lblStatus, 0, 0);

            lblTimer = Lbl("00:00:00", fTimer, TextC, ContentAlignment.MiddleCenter);
            lblTimer.RightToLeft = RightToLeft.No;
            t.Controls.Add(lblTimer, 0, 1);
            lblHint = Lbl("برای اتصال لمس کنید", fText, Muted, ContentAlignment.MiddleCenter);
            t.Controls.Add(lblHint, 0, 2);

            ring = new PowerRing { Dock = DockStyle.Fill, MinimumSize = new Size(200, 200) };
            ring.ButtonClicked += (s, e) => ToggleConnection();
            t.Controls.Add(ring, 0, 3);

            var cards = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 2, RowCount = 1, BackColor = Bg };
            cards.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50f));
            cards.ColumnStyles.Add(new ColumnStyle(SizeType.Percent, 50f));
            cards.Controls.Add(MakeTrafficCard("دانلود", out lblDownSpeed, out lblDownTotal), 0, 0);
            cards.Controls.Add(MakeTrafficCard("آپلود", out lblUpSpeed, out lblUpTotal), 1, 0);
            t.Controls.Add(cards, 0, 4);

            lblCurrent = Lbl("کانفیگ فعلی: —", fSmall, Muted, ContentAlignment.MiddleCenter);
            lblCurrent.Cursor = Cursors.Hand;
            lblCurrent.Click += (s, e) => ShowPage(1);
            t.Controls.Add(lblCurrent, 0, 5);

            page.Controls.Add(t);
            return page;
        }

        private Panel MakeTrafficCard(string title, out Label speed, out Label total)
        {
            var card = Card();
            var inner = new TableLayoutPanel { Dock = DockStyle.Fill, ColumnCount = 1, RowCount = 3, BackColor = Surface };
            inner.RowStyles.Add(new RowStyle(SizeType.Absolute, 18));
            inner.RowStyles.Add(new RowStyle(SizeType.Absolute, 28));
            inner.RowStyles.Add(new RowStyle(SizeType.Percent, 100));
            inner.Controls.Add(new Label { Text = title, Font = fSmall, ForeColor = Muted, Dock = DockStyle.Fill, BackColor = Surface }, 0, 0);
            speed = new Label { Text = "0.00 MB/s", Font = fBig, ForeColor = TextC, Dock = DockStyle.Fill, BackColor = Surface, RightToLeft = RightToLeft.No, TextAlign = ContentAlignment.MiddleRight };
            inner.Controls.Add(speed, 0, 1);
            total = new Label { Text = "جلسه: 0 B\nامروز: " + Store.FormatBytes(0), Font = fSmall, ForeColor = Muted, Dock = DockStyle.Fill, BackColor = Surface };
            inner.Controls.Add(total, 0, 2);
            card.Controls.Add(inner);
            return card;
        }

        // ------------------------------------------------------------------ کانفیگ‌ها
        private Panel BuildConfigs()
        {
            var page = new Panel { BackColor = Bg, Padding = new Padding(10) };
            var bar = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 44, BackColor = Bg, WrapContents = false };
            txtSearch = new TextBox { Width = 150, Font = fText, Margin = new Padding(3, 6, 3, 3) };
            txtSearch.TextChanged += (s, e) => RefreshConfigList(false);
            btnPingAll = Btn("پینگ همه", (s, e) => PingAllAsync(), false);
            var btnFav = Btn("⭐ علاقه‌مندی", (s, e) => ToggleSelectedFavorite(), false);
            var btnConn = Btn("اتصال", (s, e) => ConnectSelected(), true);
            bar.Controls.AddRange(new Control[] { txtSearch, btnPingAll, btnFav, btnConn });

            lvConfigs = new ListView
            {
                Dock = DockStyle.Fill, View = View.Details, FullRowSelect = true, HideSelection = false, MultiSelect = false,
                Font = fText, BorderStyle = BorderStyle.FixedSingle, BackColor = Surface
            };
            lvConfigs.RightToLeftLayout = true;
            lvConfigs.Columns.Add("⭐", 34);
            lvConfigs.Columns.Add("کانفیگ", 230);
            lvConfigs.Columns.Add("نوع", 90);
            lvConfigs.Columns.Add("پینگ", 60);
            lvConfigs.DoubleClick += (s, e) => ConnectSelected();

            lblConfigsStatus = new Label { Dock = DockStyle.Bottom, Height = 24, Font = fSmall, ForeColor = Muted, BackColor = Bg, TextAlign = ContentAlignment.MiddleCenter };
            page.Controls.Add(lvConfigs);
            page.Controls.Add(lblConfigsStatus);
            page.Controls.Add(bar);
            return page;
        }

        // ------------------------------------------------------------------ اشتراک‌ها
        private Panel BuildSubs()
        {
            var page = new Panel { BackColor = Bg, Padding = new Padding(10) };
            var bar = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 44, BackColor = Bg, WrapContents = false };
            bar.Controls.Add(Btn("➕ افزودن اشتراک", (s, e) => AddSubscription(), true));
            bar.Controls.Add(Btn("🔄 بروزرسانی همه", (s, e) => RefreshSubsAsync(), false));
            bar.Controls.Add(Btn("🗑 حذف", (s, e) => DeleteSelectedSub(), false));

            lvSubs = new ListView
            {
                Dock = DockStyle.Fill, View = View.Details, FullRowSelect = true, CheckBoxes = true, HideSelection = false,
                Font = fText, BorderStyle = BorderStyle.FixedSingle, BackColor = Surface
            };
            lvSubs.RightToLeftLayout = true;
            lvSubs.Columns.Add("نام", 200);
            lvSubs.Columns.Add("کانفیگ", 70);
            lvSubs.Columns.Add("بروزرسانی", 110);
            lvSubs.ItemChecked += (s, e) => OnSubChecked(e.Item);

            lblSubsStatus = new Label { Dock = DockStyle.Bottom, Height = 40, Font = fSmall, ForeColor = Muted, BackColor = Bg, TextAlign = ContentAlignment.MiddleCenter };
            page.Controls.Add(lvSubs);
            page.Controls.Add(lblSubsStatus);
            page.Controls.Add(bar);
            return page;
        }

        // ------------------------------------------------------------------ تنظیمات
        private Panel BuildSettings()
        {
            var page = new Panel { BackColor = Bg, Padding = new Padding(16), AutoScroll = true };
            var flow = new FlowLayoutPanel { Dock = DockStyle.Top, AutoSize = true, FlowDirection = FlowDirection.TopDown, WrapContents = false, BackColor = Bg };
            Func<string, CheckBox> chk = text =>
            {
                var c = new CheckBox { Text = text, AutoSize = true, Font = fText, ForeColor = TextC, Margin = new Padding(3, 6, 3, 6) };
                c.CheckedChanged += (s, e) => SaveSettingsFromUi();
                return c;
            };
            chkProxy = chk("تنظیم خودکار پروکسی سیستم هنگام اتصال");
            chkSmart = chk("اتصال هوشمند (تست واقعی چند کانفیگ و انتخاب سریع‌ترین)");
            chkIran = chk("سایت‌ها و IPهای ایران مستقیم (بدون VPN) بروند");
            chkTray = chk("با بستن پنجره، برنامه در سینی سیستم بماند");
            chkAuto = chk("اجرای خودکار با شروع ویندوز");
            chkMin = chk("شروع برنامه به‌صورت کوچک‌شده در سینی");
            flow.Controls.AddRange(new Control[] { chkProxy, chkSmart, chkIran, chkTray, chkAuto, chkMin });

            var row1 = new FlowLayoutPanel { AutoSize = true, BackColor = Bg, WrapContents = false, Margin = new Padding(0, 10, 0, 0) };
            row1.Controls.Add(new Label { Text = "Fragment (عبور از فیلترینگ TLS):", AutoSize = true, Font = fText, ForeColor = TextC, Margin = new Padding(3, 8, 6, 3) });
            cmbFragment = new ComboBox { DropDownStyle = ComboBoxStyle.DropDownList, Width = 140, Font = fText };
            cmbFragment.Items.AddRange(new object[] { "خاموش", "معمولی", "ملایم", "شدید", "تهاجمی" });
            cmbFragment.SelectedIndexChanged += (s, e) => SaveSettingsFromUi();
            row1.Controls.Add(cmbFragment);
            flow.Controls.Add(row1);

            var row2 = new FlowLayoutPanel { AutoSize = true, BackColor = Bg, WrapContents = false, Margin = new Padding(0, 10, 0, 0) };
            numSocks = new NumericUpDown { Minimum = 1024, Maximum = 65535, Width = 70, Font = fText };
            numHttp = new NumericUpDown { Minimum = 1024, Maximum = 65535, Width = 70, Font = fText };
            numSocks.ValueChanged += (s, e) => SaveSettingsFromUi();
            numHttp.ValueChanged += (s, e) => SaveSettingsFromUi();
            row2.Controls.Add(new Label { Text = "پورت SOCKS:", AutoSize = true, Font = fText, ForeColor = TextC, Margin = new Padding(3, 6, 3, 3) });
            row2.Controls.Add(numSocks);
            row2.Controls.Add(new Label { Text = "پورت HTTP:", AutoSize = true, Font = fText, ForeColor = TextC, Margin = new Padding(12, 6, 3, 3) });
            row2.Controls.Add(numHttp);
            flow.Controls.Add(row2);

            var note = new Label
            {
                Text = "تغییر پورت و Fragment بعد از اتصال مجدد اعمال می‌شود.\n"
                     + "نسخه فعلی با پروکسی سیستم کار می‌کند (مرورگرها و برنامه‌هایی که از پروکسی ویندوز استفاده می‌کنند). حالت تونل کل سیستم در نسخه بعدی اضافه می‌شود.",
                AutoSize = false, Width = 380, Height = 80, Font = fSmall, ForeColor = Muted, Margin = new Padding(3, 16, 3, 3)
            };
            flow.Controls.Add(note);

            var dataLbl = new Label
            {
                Text = "پوشه داده‌ها" + (Store.Portable ? " (حالت قابل‌حمل)" : "") + ":\n" + Store.Dir,
                AutoSize = false, Width = 390, Height = 52, Font = fSmall, ForeColor = Muted, Margin = new Padding(3, 10, 3, 3), RightToLeft = RightToLeft.No
            };
            flow.Controls.Add(dataLbl);
            var rowData = new FlowLayoutPanel { AutoSize = true, BackColor = Bg, WrapContents = false };
            rowData.Controls.Add(Btn("باز کردن پوشه داده‌ها", (s2, e2) => { try { System.Diagnostics.Process.Start("explorer.exe", "\"" + Store.Dir + "\""); } catch (Exception) { } }, false));
            rowData.Controls.Add(Btn("پاک کردن همه داده‌ها", (s2, e2) => ResetAllData(), false));
            flow.Controls.Add(rowData);
            page.Controls.Add(flow);
            return page;
        }

        private static readonly string[] FragmentIds = { "off", "normal", "soft", "severe", "aggressive" };

        private void LoadSettingsToUi()
        {
            loadingSettings = true;
            var d = Store.Data;
            chkProxy.Checked = d.SystemProxy; chkSmart.Checked = d.SmartConnect; chkIran.Checked = d.DirectIran;
            chkTray.Checked = d.CloseToTray; chkAuto.Checked = d.StartWithWindows; chkMin.Checked = d.StartMinimized;
            int fi = Array.IndexOf(FragmentIds, d.Fragment);
            cmbFragment.SelectedIndex = fi < 0 ? 0 : fi;
            numSocks.Value = d.SocksPort; numHttp.Value = d.HttpPort;
            loadingSettings = false;
        }

        private void SaveSettingsFromUi()
        {
            if (loadingSettings) return;
            var d = Store.Data;
            d.SystemProxy = chkProxy.Checked; d.SmartConnect = chkSmart.Checked; d.DirectIran = chkIran.Checked;
            d.CloseToTray = chkTray.Checked; d.StartMinimized = chkMin.Checked;
            if (d.StartWithWindows != chkAuto.Checked) { d.StartWithWindows = chkAuto.Checked; SystemProxy.SetAutoStart(d.StartWithWindows); }
            d.Fragment = FragmentIds[Math.Max(0, cmbFragment.SelectedIndex)];
            d.SocksPort = (int)numSocks.Value;
            d.HttpPort = (int)numHttp.Value;
            if (d.SocksPort == d.HttpPort) d.HttpPort = d.SocksPort + 1;
            Store.Save();
        }

        // ------------------------------------------------------------------ گزارش‌ها
        private Panel BuildLog()
        {
            var page = new Panel { BackColor = Bg, Padding = new Padding(10) };
            var bar = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 44, BackColor = Bg, WrapContents = false };
            bar.Controls.Add(Btn("کپی گزارش", (s, e) => { if (txtLog.TextLength > 0) Clipboard.SetText(txtLog.Text); }, false));
            bar.Controls.Add(Btn("پاک کردن", (s, e) => txtLog.Clear(), false));
            txtLog = new TextBox
            {
                Dock = DockStyle.Fill, Multiline = true, ReadOnly = true, ScrollBars = ScrollBars.Vertical, Font = fMono,
                BackColor = Surface, RightToLeft = RightToLeft.No, WordWrap = true
            };
            page.Controls.Add(txtLog);
            page.Controls.Add(bar);
            return page;
        }

        // ------------------------------------------------------------------ سینی سیستم
        private void BuildTray()
        {
            var menu = new ContextMenuStrip { RightToLeft = RightToLeft.Yes };
            menu.Items.Add("نمایش MyVPN", null, (s, e) => ShowFromTray());
            miToggle = new ToolStripMenuItem("اتصال", null, (s, e) => ToggleConnection());
            menu.Items.Add(miToggle);
            menu.Items.Add("تغییر کانفیگ", null, (s, e) => SwitchConfigAsync(true));
            menu.Items.Add(new ToolStripSeparator());
            menu.Items.Add("خروج", null, (s, e) => ExitApp());
            tray = new NotifyIcon { Icon = Icon ?? SystemIcons.Shield, Text = "MyVPN - قطع", ContextMenuStrip = menu, Visible = true };
            tray.DoubleClick += (s, e) => ShowFromTray();
        }
    }
}
