package pl.proxyvpn.gui;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.util.Util;
import pl.proxyvpn.ConnectionLog;
import pl.proxyvpn.ProxyConfig;

import java.util.ArrayList;
import java.util.List;

/** Powiadomienia o udanym / nieudanym połączeniu w prawym dolnym rogu (ten sam styl: zaokrąglone + poświata). */
public final class Toasts {
    private record Toast(boolean ok, String title, String line, long created) {}

    private static final List<Toast> LIST = new ArrayList<>();
    private static final long SHOW_MS = 4500, ANIM_MS = 250;

    private Toasts() {}

    public static void init() {
        ConnectionLog.addListener(e -> {
            if (!ProxyConfig.notifications) return;
            String title = e.ok() ? "Połączono przez proxy" : "Połączenie nieudane";
            String line = e.ok()
                    ? e.proxy() + " -> " + e.target() + (e.ms() > 0 ? "  (" + e.ms() + " ms)" : "")
                    : e.message();
            push(e.ok(), title, line);
        });
    }

    public static void push(boolean ok, String title, String line) {
        synchronized (LIST) {
            // lista nie rośnie w nieskończoność (ping listy serwerów = wiele zdarzeń naraz)
            LIST.removeIf(t -> t.title.equals(title) && t.line.equals(line));
            LIST.add(new Toast(ok, title, line, Util.getMeasuringTimeMs()));
            while (LIST.size() > 2) LIST.remove(0);
        }
    }

    public static void render(DrawContext c, int sw, int sh) {
        long now = Util.getMeasuringTimeMs();
        List<Toast> copy;
        synchronized (LIST) {
            LIST.removeIf(t -> now - t.created > SHOW_MS + ANIM_MS);
            copy = new ArrayList<>(LIST);
        }
        int y = sh - 10;
        for (int i = copy.size() - 1; i >= 0; i--) {
            Toast t = copy.get(i);
            int w = 200, h = 34;
            long age = now - t.created;
            float in = Ui.ease(age / (float) ANIM_MS);
            float out = age > SHOW_MS ? Ui.ease((age - SHOW_MS) / (float) ANIM_MS) : 0;
            float slide = ProxyConfig.animations ? (1 - in) + out : 0;
            int x = sw - w - 10 + (int) (slide * (w + 20));
            int accent = t.ok ? Ui.GREEN : Ui.RED;
            y -= h;
            Ui.panel(c, x, y, w, h, 8, Ui.mix(Ui.PANEL, accent, 0.06f), Ui.mix(Ui.PANEL, accent, 0.85f), accent,
                    Ui.glowAmount(true, now));
            Ui.rrect(c, x + 8, y + 9, 5, 5, 2, 0xFF000000 | accent);
            Ui.text(c, t.title, x + 18, y + 7, accent);
            Ui.text(c, Ui.fit(t.line, w - 18), x + 10, y + 20, Ui.WHITE);
            y -= 8;
        }
    }
}
