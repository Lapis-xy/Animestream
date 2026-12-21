<#
.SYNOPSIS
    Generates the AnimeStream brand assets (launcher icons + Fire TV banner).

.DESCRIPTION
    Draws a 1024 px master icon with GDI+ and downsamples it to every Android mipmap
    density, plus the round variant used by launchers that ask for it. The Fire TV
    banner is drawn at 1280x720 and exported opaque (no alpha) to
    `drawable-nodpi/banner.png`: Fire TV uses this 16:9 image as the app tile in its
    launcher, Appstore library and grid (Amazon's Fire TV UI icon spec: 1280x720 PNG,
    no transparency).

    Requires Windows PowerShell 5.1+ (System.Drawing). Re-run after tweaking colours:

        powershell -ExecutionPolicy Bypass -File tools\generate-branding.ps1

    The adaptive icon (API 26+) lives in XML (drawable/ic_launcher_foreground.xml +
    drawable/ic_launcher_background.xml) and shares the same palette/glyph geometry.
#>
[CmdletBinding()]
param(
    [string]$ResDir = "",
    [string]$BrandingDir = ""
)

if (-not $ResDir) { $ResDir = Join-Path $PSScriptRoot "..\app\src\main\res" }
if (-not $BrandingDir) { $BrandingDir = Join-Path $PSScriptRoot "..\branding" }

$ErrorActionPreference = "Stop"
Add-Type -AssemblyName System.Drawing

Add-Type -ReferencedAssemblies System.Drawing -TypeDefinition @"
using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;

public static class AnimeStreamBrand
{
    // Shared palette (matches app/src/main/res/values/colors.xml).
    static readonly Color BgTop = ColorTranslator.FromHtml("#1E3252");
    static readonly Color BgMid = ColorTranslator.FromHtml("#101A2C");
    static readonly Color BgBottom = ColorTranslator.FromHtml("#0A0E14");
    static readonly Color PlayStart = ColorTranslator.FromHtml("#4C9AFF");
    static readonly Color PlayEnd = ColorTranslator.FromHtml("#A8D4FF");
    static readonly Color BarStart = ColorTranslator.FromHtml("#56D364");
    static readonly Color BarEnd = ColorTranslator.FromHtml("#2EA043");
    static readonly Color TextMain = ColorTranslator.FromHtml("#F0F6FC");
    static readonly Color TextMuted = ColorTranslator.FromHtml("#8B949E");
    static readonly Color PillBg = ColorTranslator.FromHtml("#16321F");
    static readonly Color PillText = ColorTranslator.FromHtml("#56D364");

    static GraphicsPath RoundedRect(float x, float y, float w, float h, float r)
    {
        var p = new GraphicsPath();
        float d = Math.Min(2 * r, Math.Min(w, h));
        if (d <= 0.01f) { p.AddRectangle(new RectangleF(x, y, w, h)); return p; }
        p.AddArc(x, y, d, d, 180, 90);
        p.AddArc(x + w - d, y, d, d, 270, 90);
        p.AddArc(x + w - d, y + h - d, d, d, 0, 90);
        p.AddArc(x, y + h - d, d, d, 90, 90);
        p.CloseFigure();
        return p;
    }

    static LinearGradientBrush DiagonalBrush(RectangleF r)
    {
        var b = new LinearGradientBrush(r, BgTop, BgBottom, 55f);
        var blend = new ColorBlend(3);
        blend.Colors = new[] { BgTop, BgMid, BgBottom };
        blend.Positions = new[] { 0f, 0.52f, 1f };
        b.InterpolationColors = blend;
        return b;
    }

    static void AddGlow(Graphics g, float cx, float cy, float radius, int alpha)
    {
        using (var path = new GraphicsPath())
        {
            path.AddEllipse(cx - radius, cy - radius, 2 * radius, 2 * radius);
            using (var pgb = new PathGradientBrush(path))
            {
                pgb.CenterColor = Color.FromArgb(alpha, 88, 166, 255);
                pgb.SurroundColors = new[] { Color.FromArgb(0, 88, 166, 255) };
                g.FillPath(pgb, path);
            }
        }
    }

    /// <summary>Draws the play glyph + green bar using a 108x108 design grid.</summary>
    /// <param name="k">Pixels per design unit.</param>
    /// <param name="cx">X of design-grid point (54,54).</param>
    /// <param name="cy">Y of design-grid point (54,54).</param>
    static PointF P(float ox, float oy, float k, float gx, float gy)
    {
        return new PointF(ox + gx * k, oy + gy * k);
    }

    static void DrawGlyph(Graphics g, float cx, float cy, float k)
    {
        float ox = cx - 54f * k;
        float oy = cy - 54f * k;

        // Play triangle with rounded corners: filled + stroked polygon (round join).
        var tri = new[]
        {
            P(ox, oy, k, 40.2f, 29.4f),
            P(ox, oy, k, 72.6f, 48.2f),
            P(ox, oy, k, 40.2f, 67.0f),
        };
        var triRect = new RectangleF(ox + 36f * k, oy + 25f * k, 42f * k, 48f * k);
        using (var playBrush = new LinearGradientBrush(triRect, PlayStart, PlayEnd, 25f))
        using (var pen = new Pen(playBrush, 6.4f * k))
        {
            pen.LineJoin = LineJoin.Round;
            g.FillPolygon(playBrush, tri);
            g.DrawPolygon(pen, tri);
        }

        // Green progress bar under the play button.
        var barRect = new RectangleF(ox + 37.4f * k, oy + 75.6f * k, 33.2f * k, 6.2f * k);
        var bar = RoundedRect(barRect.X, barRect.Y, barRect.Width, barRect.Height, 3.1f * k);
        using (var barBrush = new LinearGradientBrush(barRect, BarStart, BarEnd, 0f))
        {
            g.FillPath(barBrush, bar);
        }
        bar.Dispose();
    }

    /// <summary>App icon: rounded square, circle or full square.</summary>
    public static void DrawIcon(Graphics g, float x, float y, float size, string shape, float glyphScale)
    {
        var state = g.Save();
        g.SmoothingMode = SmoothingMode.AntiAlias;
        g.PixelOffsetMode = PixelOffsetMode.HighQuality;
        g.CompositingQuality = CompositingQuality.HighQuality;

        GraphicsPath bg;
        if (shape == "circle")
        {
            bg = new GraphicsPath();
            bg.AddEllipse(x, y, size, size);
        }
        else
        {
            float radius = shape == "square" ? 0f : size * 0.225f;
            bg = RoundedRect(x, y, size, size, radius);
        }

        using (var brush = DiagonalBrush(new RectangleF(x, y, size, size)))
        {
            g.FillPath(brush, bg);
        }

        var clipState = g.Save();
        g.SetClip(bg, CombineMode.Intersect);
        float s = size / 108f;
        AddGlow(g, x + 54f * s, y + 45f * s, 42f * s, 70);

        DrawGlyph(g, x + size / 2f, y + size / 2f, s * glyphScale);
        g.Restore(clipState);
        bg.Dispose();
        g.Restore(state);
    }

    static void DrawText(Graphics g, string text, string family, float px, FontStyle style, Color color, float x, float y)
    {
        using (var familyObj = new FontFamily(family))
        using (var font = new Font(familyObj, px, style, GraphicsUnit.Pixel))
        using (var brush = new SolidBrush(color))
        {
            g.DrawString(text, font, brush, new PointF(x, y), StringFormat.GenericTypographic);
        }
    }

    static float MeasureText(Graphics g, string text, string family, float px, FontStyle style)
    {
        using (var familyObj = new FontFamily(family))
        using (var font = new Font(familyObj, px, style, GraphicsUnit.Pixel))
        {
            return g.MeasureString(text, font, 10000, StringFormat.GenericTypographic).Width;
        }
    }

    static Bitmap RenderBanner(int width, int height)
    {
        var bmp = new Bitmap(width, height, PixelFormat.Format32bppArgb);
        float u = width / 1280f; // design units: 1280x720
        using (var g = Graphics.FromImage(bmp))
        {
            g.SmoothingMode = SmoothingMode.AntiAlias;
            g.PixelOffsetMode = PixelOffsetMode.HighQuality;
            g.CompositingQuality = CompositingQuality.HighQuality;
            g.TextRenderingHint = System.Drawing.Text.TextRenderingHint.AntiAliasGridFit;
            g.Clear(Color.FromArgb(255, 10, 14, 20));

            // Background gradient + soft blue glow on the right + faint large play watermark.
            var full = new RectangleF(0, 0, width, height);
            using (var bgBrush = DiagonalBrush(full))
            {
                g.FillRectangle(bgBrush, full);
            }
            var bgState = g.Save();
            g.SetClip(new RectangleF(0, 0, width, height));
            AddGlow(g, 1090f * u, 380f * u, 560f * u, 60);
            using (var watermark = new LinearGradientBrush(
                       new RectangleF(980f * u, 190f * u, 300f * u, 360f * u),
                       Color.FromArgb(22, 88, 166, 255), Color.FromArgb(6, 88, 166, 255), 25f))
            {
                var wm = new[]
                {
                    new PointF(1010f * u, 214f * u),
                    new PointF(1250f * u, 368f * u),
                    new PointF(1010f * u, 522f * u),
                };
                using (var wmPen = new Pen(watermark, 26f * u))
                {
                    wmPen.LineJoin = LineJoin.Round;
                    g.DrawPolygon(wmPen, wm);
                }
            }
            g.Restore(bgState);

            // App icon tile on the left.
            float iconSize = 236f * u;
            DrawIcon(g, 72f * u, (height - iconSize) / 2f, iconSize, "rounded", 1.18f);

            // Text block.
            float textX = 352f * u;

            string pill = "FIRE TV";
            float pillFont = 23f * u;
            float pillW = MeasureText(g, pill, "Segoe UI", pillFont, FontStyle.Bold) + 40f * u;
            float pillH = 46f * u;
            float pillY = 222f * u;
            var pillRect = RoundedRect(textX, pillY, pillW, pillH, pillH / 2f);
            using (var pillBrush = new SolidBrush(PillBg))
            using (var pillPen = new Pen(Color.FromArgb(90, 86, 211, 100), Math.Max(1f, 2f * u)))
            {
                g.FillPath(pillBrush, pillRect);
                g.DrawPath(pillPen, pillRect);
            }
            pillRect.Dispose();
            DrawText(g, pill, "Segoe UI", pillFont, FontStyle.Bold, PillText, textX + 20f * u, pillY + 10f * u);

            string title = "AnimeStream";
            float titleSize = 112f * u;
            float titleW = MeasureText(g, title, "Segoe UI", titleSize, FontStyle.Bold);
            if (titleW > 860f * u) { titleSize *= 860f * u / titleW; }
            DrawText(g, title, "Segoe UI", titleSize, FontStyle.Bold, TextMain, textX - 2f * u, 276f * u);

            string tagline = "Anime in streaming, nessun file salvato";
            float tagSize = 36f * u;
            float tagW = MeasureText(g, tagline, "Segoe UI", tagSize, FontStyle.Regular);
            if (tagW > 860f * u) { tagSize *= 860f * u / tagW; }
            DrawText(g, tagline, "Segoe UI", tagSize, FontStyle.Regular, TextMuted, textX, 436f * u);
        }
        return bmp;
    }

    public static Bitmap Banner(int width, int height)
    {
        return RenderBanner(width, height);
    }

    /// <summary>
    /// Saves an opaque 24 bpp PNG (no alpha channel) suitable for Fire TV tiles/banners.
    /// Applies a light 4x4 ordered dither to avoid visible banding on dark TV gradients.
    /// </summary>
    public static void SaveOpaquePng(Bitmap src, int width, int height, string path)
    {
        using (var scaled = new Bitmap(width, height, PixelFormat.Format32bppArgb))
        using (var dst = new Bitmap(width, height, PixelFormat.Format24bppRgb))
        {
            using (var g = Graphics.FromImage(scaled))
            {
                g.CompositingMode = CompositingMode.SourceCopy;
                g.CompositingQuality = CompositingQuality.HighQuality;
                g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                g.SmoothingMode = SmoothingMode.HighQuality;
                g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                using (var attrs = new ImageAttributes())
                {
                    attrs.SetWrapMode(WrapMode.TileFlipXY);
                    g.DrawImage(src, new Rectangle(0, 0, width, height), 0, 0, src.Width, src.Height, GraphicsUnit.Pixel, attrs);
                }
            }
            var rect = new Rectangle(0, 0, width, height);
            var sData = scaled.LockBits(rect, ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
            var dData = dst.LockBits(rect, ImageLockMode.WriteOnly, PixelFormat.Format24bppRgb);
            try
            {
                int sStride = sData.Stride;
                int dStride = dData.Stride;
                var sBuf = new byte[Math.Abs(sStride) * height];
                var dBuf = new byte[Math.Abs(dStride) * height];
                System.Runtime.InteropServices.Marshal.Copy(sData.Scan0, sBuf, 0, sBuf.Length);
                int[] bayer = { 0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5 };
                for (int y = 0; y < height; y++)
                {
                    int sRow = y * sStride;
                    int dRow = y * dStride;
                    int bRow = (y & 3) << 2;
                    for (int x = 0; x < width; x++)
                    {
                        int si = sRow + x * 4;
                        int di = dRow + x * 3;
                        int n = bayer[bRow + (x & 3)] - 8;
                        int dither = n > 0 ? 1 : (n < -4 ? -1 : 0);
                        dBuf[di]     = (byte)Math.Max(0, Math.Min(255, sBuf[si]     + dither));
                        dBuf[di + 1] = (byte)Math.Max(0, Math.Min(255, sBuf[si + 1] + dither));
                        dBuf[di + 2] = (byte)Math.Max(0, Math.Min(255, sBuf[si + 2] + dither));
                    }
                }
                System.Runtime.InteropServices.Marshal.Copy(dBuf, 0, dData.Scan0, dBuf.Length);
            }
            finally
            {
                scaled.UnlockBits(sData);
                dst.UnlockBits(dData);
            }
            dst.Save(path, ImageFormat.Png);
        }
    }

    public static void SavePng(Bitmap src, int width, int height, string path)
    {
        using (var dst = new Bitmap(width, height, PixelFormat.Format32bppArgb))
        {
            using (var g = Graphics.FromImage(dst))
            {
                g.CompositingMode = CompositingMode.SourceCopy;
                g.CompositingQuality = CompositingQuality.HighQuality;
                g.InterpolationMode = InterpolationMode.HighQualityBicubic;
                g.SmoothingMode = SmoothingMode.HighQuality;
                g.PixelOffsetMode = PixelOffsetMode.HighQuality;
                using (var attrs = new ImageAttributes())
                {
                    attrs.SetWrapMode(WrapMode.TileFlipXY);
                    g.DrawImage(src, new Rectangle(0, 0, width, height), 0, 0, src.Width, src.Height, GraphicsUnit.Pixel, attrs);
                }
            }
            dst.Save(path, ImageFormat.Png);
        }
    }
}
"@

function Ensure-Dir([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { New-Item -ItemType Directory -Force -Path $path | Out-Null }
}

Ensure-Dir $BrandingDir

# ---------------------------------------------------------------- launcher icons
$densities = [ordered]@{
    "mdpi"   = 48
    "hdpi"   = 72
    "xhdpi"  = 96
    "xxhdpi" = 144
    "xxxhdpi" = 192
}

$masterSquare = New-Object System.Drawing.Bitmap(1024, 1024, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
$mg = [System.Drawing.Graphics]::FromImage($masterSquare)
$mg.Clear([System.Drawing.Color]::FromArgb(255, 10, 14, 20))
# Full-bleed opaque square: optimal for Fire TV sideloaded app tiles (no transparent corners).
# API 26+ launchers still apply their own mask via mipmap-anydpi-v26/ic_launcher.xml.
[AnimeStreamBrand]::DrawIcon($mg, 0, 0, 1024, "square", 1.16)
$mg.Dispose()

$masterRound = New-Object System.Drawing.Bitmap(1024, 1024, [System.Drawing.Imaging.PixelFormat]::Format32bppArgb)
$mr = [System.Drawing.Graphics]::FromImage($masterRound)
$mr.Clear([System.Drawing.Color]::Transparent)
[AnimeStreamBrand]::DrawIcon($mr, 0, 0, 1024, "circle", 1.10)
$mr.Dispose()

foreach ($d in $densities.GetEnumerator()) {
    $dir = Join-Path $ResDir ("mipmap-" + $d.Key)
    Ensure-Dir $dir
    [AnimeStreamBrand]::SaveOpaquePng($masterSquare, $d.Value, $d.Value, (Join-Path $dir "ic_launcher.png"))
    [AnimeStreamBrand]::SavePng($masterRound, $d.Value, $d.Value, (Join-Path $dir "ic_launcher_round.png"))
}

[AnimeStreamBrand]::SaveOpaquePng($masterSquare, 512, 512, (Join-Path $BrandingDir "ic_launcher-512.png"))
[AnimeStreamBrand]::SaveOpaquePng($masterSquare, 1024, 1024, (Join-Path $BrandingDir "ic_launcher-1024.png"))

# ---------------------------------------------------------------- Fire TV banner
$bannerDir = Join-Path $ResDir "drawable-nodpi"
Ensure-Dir $bannerDir
Ensure-Dir $BrandingDir

$bannerMaster = [AnimeStreamBrand]::Banner(1280, 720)
[AnimeStreamBrand]::SaveOpaquePng($bannerMaster, 1280, 720, (Join-Path $BrandingDir "banner-1280x720.png"))
[AnimeStreamBrand]::SaveOpaquePng($bannerMaster, 1280, 720, (Join-Path $bannerDir "banner.png"))
[AnimeStreamBrand]::SaveOpaquePng($bannerMaster, 320, 180, (Join-Path $BrandingDir "banner-320x180.png"))
$bannerMaster.Dispose()

$masterSquare.Dispose()
$masterRound.Dispose()

Write-Host "Branding generated:"
Write-Host "  icons   -> $ResDir\mipmap-* (ic_launcher full-bleed opaque square)"
Write-Host "  banner  -> $bannerDir\banner.png (1280x720, opaque)"
Write-Host "  masters -> $BrandingDir"
