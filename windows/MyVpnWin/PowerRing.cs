using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

namespace MyVpnWin
{
    internal enum RingMode { Idle, Searching, Connected }

    /// <summary>دکمه پاور با حلقه گرافیکی: نشانه‌های ساعتی، کمان پیشرفت و حلقه سبز حالت متصل (مثل نسخه اندروید).</summary>
    internal sealed class PowerRing : Control
    {
        private RingMode mode = RingMode.Idle;
        private float shown, target, clock;
        private readonly System.Windows.Forms.Timer timer = new System.Windows.Forms.Timer();
        private bool hover;
        public event EventHandler ButtonClicked;

        private static Color C(string hex) { return ColorTranslator.FromHtml(hex); }
        private static readonly Color Sage = C("#B7C9A2"), Orange = C("#E6B07A"), Pink = C("#C897AE");
        private static readonly Color Track = C("#D4E0C2"), Tick = C("#A4B496"), TickOn = C("#6E9B3F");
        private static readonly Color GreenA = C("#A9D262"), GreenB = C("#6EA33C");
        private static readonly float[] SearchPos = { 0f, 0.30f, 0.62f, 0.90f, 1f };
        private static readonly Color[] SearchCol = { Sage, Orange, Pink, Pink, Sage };

        public PowerRing()
        {
            SetStyle(ControlStyles.AllPaintingInWmPaint | ControlStyles.UserPaint | ControlStyles.OptimizedDoubleBuffer
                | ControlStyles.ResizeRedraw | ControlStyles.SupportsTransparentBackColor, true);
            BackColor = Color.Transparent;
            timer.Interval = 40;
            timer.Tick += delegate
            {
                float step = mode == RingMode.Connected ? 40f / 60000f : 40f / 1400f;
                clock = (clock + step) % 1f;
                if (Math.Abs(shown - target) > 0.2f) shown += (target - shown) * 0.18f; else shown = target;
                Invalidate();
            };
        }

        public RingMode Mode
        {
            get { return mode; }
            set
            {
                if (mode == value) return;
                mode = value;
                if (mode != RingMode.Searching) { shown = 0; target = 0; }
                if (mode == RingMode.Idle) timer.Stop(); else timer.Start();
                Invalidate();
            }
        }

        public void SetProgress(int percent)
        {
            target = Math.Max(0, Math.Min(100, percent));
            if (!timer.Enabled) timer.Start();
        }

        protected override void Dispose(bool disposing)
        {
            if (disposing) timer.Dispose();
            base.Dispose(disposing);
        }

        private float Scale() { return Math.Min(Width, Height) / (2f * 156f); }

        private Color GradientAt(float t)
        {
            t = Math.Max(0f, Math.Min(1f, t));
            for (int i = 0; i < SearchPos.Length - 1; i++)
            {
                if (t <= SearchPos[i + 1])
                {
                    float f = (t - SearchPos[i]) / (SearchPos[i + 1] - SearchPos[i]);
                    return Blend(SearchCol[i], SearchCol[i + 1], f);
                }
            }
            return SearchCol[SearchCol.Length - 1];
        }

        private static Color Blend(Color a, Color b, float f)
        {
            return Color.FromArgb(
                (int)(a.R + (b.R - a.R) * f), (int)(a.G + (b.G - a.G) * f), (int)(a.B + (b.B - a.B) * f));
        }

        private bool InsideButton(Point p)
        {
            float s = Scale();
            float dx = p.X - Width / 2f, dy = p.Y - Height / 2f;
            return Math.Sqrt(dx * dx + dy * dy) <= 115f * s;
        }

        protected override void OnMouseMove(MouseEventArgs e)
        {
            base.OnMouseMove(e);
            bool h = InsideButton(e.Location);
            if (h != hover) { hover = h; Cursor = h ? Cursors.Hand : Cursors.Default; Invalidate(); }
        }

        protected override void OnMouseLeave(EventArgs e)
        {
            base.OnMouseLeave(e);
            if (hover) { hover = false; Cursor = Cursors.Default; Invalidate(); }
        }

        protected override void OnMouseClick(MouseEventArgs e)
        {
            base.OnMouseClick(e);
            if (e.Button == MouseButtons.Left && InsideButton(e.Location) && ButtonClicked != null) ButtonClicked(this, EventArgs.Empty);
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            var g = e.Graphics;
            g.SmoothingMode = SmoothingMode.AntiAlias;
            float s = Scale();
            float cx = Width / 2f, cy = Height / 2f;
            float sweep = 360f * shown / 100f;

            // نشانه‌های ساعتی
            using (var pen = new Pen(Tick) { StartCap = LineCap.Round, EndCap = LineCap.Round })
            {
                for (int i = 0; i < 60; i++)
                {
                    float deg = i * 6f;
                    double rad = (deg - 90) * Math.PI / 180.0;
                    bool lng = i % 5 == 0;
                    float r1 = (lng ? 140f : 143f) * s, r2 = (lng ? 154f : 150f) * s;
                    Color c = Tick;
                    if (mode == RingMode.Connected) c = TickOn;
                    else if (mode == RingMode.Searching && deg <= sweep) c = GradientAt(deg / 360f);
                    pen.Color = mode == RingMode.Idle ? Color.FromArgb(150, c) : c;
                    pen.Width = (lng ? 2.4f : 1.5f) * s;
                    g.DrawLine(pen, cx + r1 * (float)Math.Cos(rad), cy + r1 * (float)Math.Sin(rad),
                        cx + r2 * (float)Math.Cos(rad), cy + r2 * (float)Math.Sin(rad));
                }
            }

            // حلقه
            float rr = 128f * s, sw = 10f * s;
            var rect = new RectangleF(cx - rr, cy - rr, rr * 2, rr * 2);
            using (var tp = new Pen(Track, sw)) g.DrawEllipse(tp, rect);

            if (mode == RingMode.Searching && sweep > 0.5f)
            {
                using (var ap = new Pen(Sage, sw) { StartCap = LineCap.Round, EndCap = LineCap.Round })
                {
                    for (float a = 0; a < sweep; a += 2f)
                    {
                        ap.Color = GradientAt(a / 360f);
                        g.DrawArc(ap, rect, -90f + a, Math.Min(2.6f, sweep - a + 0.6f));
                    }
                }
                double ang = (-90f + sweep) * Math.PI / 180.0;
                float pulse = 0.85f + 0.3f * (0.5f + 0.5f * (float)Math.Sin(clock * 2 * Math.PI));
                DrawDot(g, cx + rr * (float)Math.Cos(ang), cy + rr * (float)Math.Sin(ang), sw * 0.78f * pulse, GradientAt(sweep / 360f), s);
            }
            else if (mode == RingMode.Connected)
            {
                using (var ap = new Pen(GreenB, sw) { StartCap = LineCap.Round, EndCap = LineCap.Round })
                {
                    for (float a = 0; a < 360f; a += 2f)
                    {
                        float t = a / 360f;
                        ap.Color = Blend(GreenB, GreenA, (float)(Math.Sin(t * 4 * Math.PI) + 1) / 2f);
                        g.DrawArc(ap, rect, -90f + a, 2.8f);
                    }
                }
                double ang = (-90f + clock * 360f) * Math.PI / 180.0;
                DrawDot(g, cx + rr * (float)Math.Cos(ang), cy + rr * (float)Math.Sin(ang), sw * 0.78f, GreenB, s);
            }

            // حلقه دور دکمه و کره
            Color a1, a2, ringFill, ringEdge;
            switch (mode)
            {
                case RingMode.Connected: a1 = C("#34D399"); a2 = C("#059669"); ringFill = C("#CFF3E3"); ringEdge = C("#9FE3C6"); break;
                case RingMode.Searching: a1 = C("#E4BBCD"); a2 = C("#DDA27C"); ringFill = C("#FDEFD2"); ringEdge = C("#F8D48A"); break;
                default: a1 = C("#FFFFFF"); a2 = C("#E9EEF5"); ringFill = C("#E6ECF4"); ringEdge = C("#D3DCE8"); break;
            }
            float r1b = 115f * s;
            using (var b = new SolidBrush(ringFill)) g.FillEllipse(b, cx - r1b, cy - r1b, r1b * 2, r1b * 2);
            using (var p = new Pen(ringEdge, 3f * s)) g.DrawEllipse(p, cx - r1b, cy - r1b, r1b * 2, r1b * 2);

            float r2b = (hover ? 93f : 91f) * s;
            using (var path = new GraphicsPath())
            {
                path.AddEllipse(cx - r2b, cy - r2b, r2b * 2, r2b * 2);
                using (var pg = new PathGradientBrush(path))
                {
                    pg.CenterPoint = new PointF(cx - 0.28f * r2b, cy - 0.30f * r2b);
                    pg.CenterColor = a1;
                    pg.SurroundColors = new[] { a2 };
                    g.FillPath(pg, path);
                }
                using (var p = new Pen(Color.FromArgb(120, 255, 255, 255), 2f * s)) g.DrawPath(p, path);
            }

            // آیکون پاور
            Color ic = mode == RingMode.Idle ? C("#64748B") : Color.White;
            float ir = 24f * s;
            using (var p = new Pen(ic, 5f * s) { StartCap = LineCap.Round, EndCap = LineCap.Round })
            {
                g.DrawArc(p, cx - ir, cy - ir + 3f * s, ir * 2, ir * 2, -60f, 300f);
                g.DrawLine(p, cx, cy - 30f * s, cx, cy - 4f * s);
            }
        }

        private static void DrawDot(Graphics g, float x, float y, float r, Color edge, float s)
        {
            using (var b = new SolidBrush(Color.White)) g.FillEllipse(b, x - r, y - r, r * 2, r * 2);
            using (var p = new Pen(edge, 3f * s)) g.DrawEllipse(p, x - r, y - r, r * 2, r * 2);
        }
    }
}
