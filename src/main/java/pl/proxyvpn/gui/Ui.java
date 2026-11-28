package pl.proxyvpn.gui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import pl.proxyvpn.ProxyConfig;

/** Rysowanie zaokrąglonych paneli z zieloną poświatą (bez shaderów - zwykłe fill() po wierszach). */
public final class Ui {
    public static final int GREEN = 0x33F273;
    public static final int RED = 0xFF5555;
    public static final int WHITE = 0xE6F2EA;
    public static final int GRAY = 0x8A9490;
    public static final int DARK = 0x0E1112;
    public static final int PANEL = 0x0F1213;
    public static final int FIELD = 0x161A1B;
    public static final int SIDEBAR = 0x0B0D0E;

    private Ui() {}

    public static int argb(int rgb, int a) { return (Math.max(0, Math.min(255, a)) << 24) | (rgb & 0xFFFFFF); }

    public static int mix(int a, int b, float t) {
        t = Math.max(0, Math.min(1, t));
        int r = (int) (((a >> 16) & 255) * (1 - t) + ((b >> 16) & 255) * t);
        int g = (int) (((a >> 8) & 255) * (1 - t) + ((b >> 8) & 255) * t);
        int bl = (int) ((a & 255) * (1 - t) + (b & 255) * t);
        return (r << 16) | (g << 8) | bl;
    }

    public static TextRenderer tr() { return MinecraftClient.getInstance().textRenderer; }

    /** Wypełniony prostokąt z zaokrąglonymi rogami (promień r w pikselach GUI). */
    public static void rrect(DrawContext c, int x, int y, int w, int h, int r, int color) {
        if (w <= 0 || h <= 0) return;
        r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
        for (int i = 0; i < r; i++) {
            double dy = r - i - 0.5;
            int inset = r - (int) Math.round(Math.sqrt(Math.max(0, (double) r * r - dy * dy)));
            c.fill(x + inset, y + i, x + w - inset, y + i + 1, color);
            c.fill(x + inset, y + h - i - 1, x + w - inset, y + h - i, color);
        }
        c.fill(x, y + r, x + w, y + h - r, color);
    }

    /** Panel: poświata + ramka + wypełnienie. glow 0..1. */
    public static void panel(DrawContext c, int x, int y, int w, int h, int r, int fill, int border, int glowRgb, float glow) {
        int g = Math.round(7 * glow);
        for (int k = g; k >= 1; k--) {
            int a = (int) (26 * glow * Math.pow(1.0 - (double) k / (g + 1), 1.6));
            rrect(c, x - k, y - k, w + 2 * k, h + 2 * k, r + k, argb(glowRgb, a));
        }
        rrect(c, x, y, w, h, r, 0xFF000000 | border);
        rrect(c, x + 1, y + 1, w - 2, h - 2, Math.max(0, r - 1), 0xFF000000 | fill);
    }

    public static void text(DrawContext c, String s, int x, int y, int rgb) {
        c.drawText(tr(), s, x, y, 0xFF000000 | rgb, false);
    }

    public static void textR(DrawContext c, String s, int right, int y, int rgb) {
        c.drawText(tr(), s, right - tr().getWidth(s), y, 0xFF000000 | rgb, false);
    }

    public static void textC(DrawContext c, String s, int cx, int y, int rgb) {
        c.drawText(tr(), s, cx - tr().getWidth(s) / 2, y, 0xFF000000 | rgb, false);
    }

    public static String fit(String s, int maxW) {
        TextRenderer t = tr();
        if (t.getWidth(s) <= maxW) return s;
        return t.trimToWidth(s, Math.max(0, maxW - t.getWidth("..."))) + "...";
    }

    public static float glowAmount(boolean pulse, long nowMs) {
        float base = ProxyConfig.glow / 100f;
        if (!pulse || !ProxyConfig.animations) return base;
        return base * (0.85f + 0.15f * (float) Math.sin(nowMs / 450.0));
    }

    public static float ease(float t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }
}
