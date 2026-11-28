package pl.proxyvpn.gui;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;
import pl.proxyvpn.ConnectionLog;
import pl.proxyvpn.ProxyConfig;
import pl.proxyvpn.ProxyConfig.HistoryEntry;
import pl.proxyvpn.ProxyConfig.Snapshot;
import pl.proxyvpn.ProxyTester;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.DoubleConsumer;

/** Panel ProxyVPN: Proxy / Historia / Informacje / Ustawienia. Rysowany "na bieżąco" (immediate mode). */
public class ProxyScreen extends Screen {
    private static final int W = 430, H = 262, SIDE = 104;
    private static final String[] TABS = {"Proxy", "Historia", "Informacje", "Ustawienia"};
    private static final String CHECK_HOST = "checkip.amazonaws.com";
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");

    private record Hit(int x, int y, int w, int h, DoubleConsumer action) {}

    private final Screen parent;
    private final long openMs = Util.getMeasuringTimeMs();
    private final List<Hit> hits = new ArrayList<>();
    private final Map<String, Float> anim = new HashMap<>();

    private int tab;
    private float tabPos;
    private int scroll;
    private TextFieldWidget fHost, fPort, fUser, fPass;
    private String vHost, vPort, vUser, vPass;

    private volatile String flash = "";
    private volatile boolean flashOk;
    private volatile long flashUntil;
    private volatile String exitIp = "";
    private volatile boolean busy;

    private DoubleConsumer dragSetter;
    private int dragX = 0, dragW = 1;

    public ProxyScreen(Screen parent) {
        super(Text.literal("ProxyVPN"));
        this.parent = parent;
    }

    // ------------------------------------------------------------------ init

    @Override
    protected void init() {
        captureFields();
        Snapshot s = ProxyConfig.current();
        if (vHost == null) { vHost = s.host(); vPort = String.valueOf(s.port()); vUser = s.user(); vPass = s.pass(); }
        fHost = field("np. 1.2.3.4 lub host", 253, vHost);
        fPort = field("1080", 5, vPort);
        fUser = field("(opcjonalnie)", 255, vUser);
        fPass = field("(opcjonalnie)", 255, vPass);
        fPass.setRenderTextProvider((str, idx) -> OrderedText.styledForwardsVisitedString("*".repeat(str.length()), Style.EMPTY));
    }

    private void captureFields() {
        if (fHost == null) return;
        vHost = fHost.getText(); vPort = fPort.getText(); vUser = fUser.getText(); vPass = fPass.getText();
    }

    private TextFieldWidget field(String placeholder, int max, String value) {
        TextFieldWidget f = new TextFieldWidget(textRenderer, 0, 0, 100, 10, Text.empty());
        f.setMaxLength(max);
        f.setDrawsBackground(false);
        f.setPlaceholder(Text.literal(placeholder));
        f.setText(value == null ? "" : value);
        f.setEditableColor(0xFFE6F2EA);
        addDrawableChild(f);
        return f;
    }

    @Override public boolean shouldPause() { return false; }

    @Override public void renderBackground(DrawContext c, int mx, int my, float delta) { /* własne tło w render() */ }

    @Override
    public void close() {
        captureFields();
        ProxyConfig.saveSoon();
        client.setScreen(parent);
    }

    // ------------------------------------------------------------------ pomocnicze

    private float a(String key, float target) {
        float v = anim.getOrDefault(key, target);
        v = ProxyConfig.animations ? v + (target - v) * 0.3f : target;
        if (Math.abs(v - target) < 0.02f) v = target;
        anim.put(key, v);
        return v;
    }

    private void flash(String msg, boolean ok) { flash = msg; flashOk = ok; flashUntil = Util.getMeasuringTimeMs() + 7000; }

    private static boolean in(double mx, double my, int x, int y, int w, int h) { return mx >= x && mx < x + w && my >= y && my < y + h; }

    private void hit(int x, int y, int w, int h, DoubleConsumer r) { hits.add(new Hit(x, y, w, h, r)); }

    private static String ago(long t) {
        if (t <= 0) return "nigdy";
        long s = (System.currentTimeMillis() - t) / 1000;
        if (s < 60) return "przed chwilą";
        if (s < 3600) return (s / 60) + " min temu";
        if (s < 86400) return (s / 3600) + " godz. temu";
        return (s / 86400) + " dni temu";
    }

    private static String clock(long t) { return LocalTime.ofInstant(Instant.ofEpochMilli(t), ZoneId.systemDefault()).format(TIME); }

    // ------------------------------------------------------------------ widgety

    private void button(DrawContext c, int mx, int my, int x, int y, int w, int h, String label, boolean enabled,
                        boolean primary, Runnable r) {
        boolean hov = enabled && in(mx, my, x, y, w, h);
        float hv = a("btn" + x + "_" + y, hov ? 1 : 0);
        int fill, border, txt;
        if (!enabled) { fill = Ui.FIELD; border = Ui.mix(Ui.FIELD, 0x555555, .4f); txt = 0x5C6460; }
        else if (primary) { fill = Ui.mix(0x1F9E4C, Ui.GREEN, hv); border = Ui.GREEN; txt = 0x04140A; }
        else { fill = Ui.mix(Ui.FIELD, 0x1C3A27, hv); border = Ui.mix(0x2A3A31, Ui.GREEN, .35f + .5f * hv); txt = Ui.WHITE; }
        if (enabled && hv > 0) Ui.panel(c, x, y, w, h, 6, fill, border, Ui.GREEN, hv * Ui.glowAmount(false, 0) * .8f);
        else Ui.panel(c, x, y, w, h, 6, fill, border, Ui.GREEN, 0);
        Ui.textC(c, Ui.fit(label, w - 8), x + w / 2, y + (h - 8) / 2, txt);
        if (enabled) hit(x, y, w, h, d -> r.run());
    }

    private void toggle(DrawContext c, int x, int y, boolean on, String key, Runnable r) {
        float v = a(key, on ? 1 : 0);
        if (v > 0) Ui.rrect(c, x - 2, y - 2, 30, 16, 8, Ui.argb(Ui.GREEN, (int) (60 * v * ProxyConfig.glow / 100f)));
        Ui.rrect(c, x, y, 26, 12, 6, 0xFF000000 | Ui.mix(0x2A2F30, 0x2BD066, v));
        Ui.rrect(c, x + 2 + (int) (14 * v), y + 2, 8, 8, 4, 0xFFF2F7F4);
        hit(x - 4, y - 4, 34, 20, d -> r.run());
    }

    private void slider(DrawContext c, int x, int y, int w, float v, DoubleConsumer setter) {
        Ui.rrect(c, x, y + 4, w, 4, 2, 0xFF2A2F30);
        Ui.rrect(c, x, y + 4, Math.max(4, (int) (w * v)), 4, 2, 0xFF000000 | Ui.mix(Ui.GREEN, 0x1F9E4C, .3f));
        int kx = x + (int) (w * v);
        Ui.rrect(c, kx - 6, y - 1, 12, 14, 6, Ui.argb(Ui.GREEN, (int) (50 * ProxyConfig.glow / 100f)));
        Ui.rrect(c, kx - 4, y + 1, 8, 10, 4, 0xFFF2F7F4);
        hit(x - 6, y - 4, w + 12, 20, mx -> { dragSetter = setter; dragX = x; dragW = w; setter.accept(Math.max(0, Math.min(1, (mx - x) / w))); });
    }

    // ------------------------------------------------------------------ render

    @Override
    public void render(DrawContext c, int mx, int my, float delta) {
        hits.clear();
        long now = Util.getMeasuringTimeMs();
        float open = ProxyConfig.animations ? Ui.ease((now - openMs) / 320f) : 1f;
        int wx = (width - W) / 2;
        int wy = (height - H) / 2 + (int) ((1 - open) * 14);
        Snapshot cur = ProxyConfig.current();
        boolean active = cur.active();

        c.fill(0, 0, width, height, Ui.argb(0x000000, (int) (175 * open)));
        Ui.panel(c, wx, wy, W, H, 12, Ui.PANEL, Ui.mix(Ui.PANEL, Ui.GREEN, .75f), Ui.GREEN, Ui.glowAmount(true, now) * open);

        // pasek boczny (zaokrąglony tylko z lewej)
        Ui.rrect(c, wx + 1, wy + 1, SIDE, H - 2, 11, 0xFF000000 | Ui.SIDEBAR);
        c.fill(wx + SIDE - 11, wy + 1, wx + SIDE + 1, wy + H - 1, 0xFF000000 | Ui.SIDEBAR);
        float pulse = ProxyConfig.animations ? 0.75f + 0.25f * (float) Math.sin(now / 350.0) : 1f;
        int dot = active ? Ui.mix(Ui.PANEL, Ui.GREEN, pulse) : 0x555B58;
        if (active) Ui.rrect(c, wx + 11, wy + 15, 11, 11, 5, Ui.argb(Ui.GREEN, 40));
        Ui.rrect(c, wx + 14, wy + 18, 5, 5, 2, 0xFF000000 | dot);
        Ui.text(c, "ProxyVPN", wx + 26, wy + 16, Ui.WHITE);

        tabPos = ProxyConfig.animations ? tabPos + (tab - tabPos) * 0.3f : tab;
        int py = wy + 40 + Math.round(tabPos * 26);
        Ui.panel(c, wx + 8, py, SIDE - 16, 20, 8, Ui.mix(Ui.PANEL, Ui.GREEN, .13f), Ui.mix(Ui.PANEL, Ui.GREEN, .85f), Ui.GREEN, .55f * Ui.glowAmount(false, 0));
        for (int i = 0; i < TABS.length; i++) {
            int ty = wy + 40 + i * 26;
            float sel = 1 - Math.min(1, Math.abs(tabPos - i));
            Ui.text(c, TABS[i], wx + 18, ty + 6, Ui.mix(Ui.GRAY, 0xE8FFF0, sel));
            final int idx = i;
            hit(wx + 8, ty, SIDE - 16, 20, d -> { captureFields(); tab = idx; scroll = 0; setFocused(null); });
        }
        Ui.text(c, "R-Shift: panel", wx + 12, wy + H - 16, 0x4F5754);

        int cx = wx + SIDE + 16, cw = W - SIDE - 32;
        boolean t0 = tab == 0;
        for (TextFieldWidget f : new TextFieldWidget[]{fHost, fPort, fUser, fPass}) f.visible = t0;

        switch (tab) {
            case 0 -> tabProxy(c, mx, my, cx, wy, cw, cur, active);
            case 1 -> tabHistory(c, mx, my, cx, wy, cw, cur);
            case 2 -> tabInfo(c, mx, my, cx, wy, cw, cur, active);
            default -> tabSettings(c, mx, my, cx, wy, cw, cur);
        }
        super.render(c, mx, my, delta); // pola tekstowe
    }

    private void fieldBox(DrawContext c, TextFieldWidget f, int x, int y, int w, boolean focusGlow) {
        boolean foc = f.isFocused();
        float fv = a("foc" + x + "_" + (y & 0xFF), foc ? 1 : 0);
        Ui.panel(c, x, y, w, 22, 6, Ui.FIELD, Ui.mix(0x252B2C, Ui.GREEN, .85f * fv), Ui.GREEN, fv * .5f * Ui.glowAmount(false, 0));
        f.setX(x + 7); f.setY(y + 7); f.setWidth(w - 14);
    }

    private void tabProxy(DrawContext c, int mx, int my, int cx, int wy, int cw, Snapshot cur, boolean active) {
        Ui.text(c, "Proxy SOCKS5", cx, wy + 14, Ui.WHITE);
        Ui.text(c, "VPN włączony", cx, wy + 37, Ui.GRAY);
        toggle(c, cx + cw - 28, wy + 35, active, "t_vpn", this::toggleVpn);

        int hostW = cw * 62 / 100, portW = cw - hostW - 8;
        Ui.text(c, "Adres IP / host", cx, wy + 56, Ui.GRAY);
        Ui.text(c, "Port", cx + hostW + 8, wy + 56, Ui.GRAY);
        fieldBox(c, fHost, cx, wy + 66, hostW, true);
        fieldBox(c, fPort, cx + hostW + 8, wy + 66, portW, true);
        Ui.text(c, "Login", cx, wy + 94, Ui.GRAY);
        Ui.text(c, "Hasło", cx + cw / 2 + 4, wy + 94, Ui.GRAY);
        fieldBox(c, fUser, cx, wy + 104, cw / 2 - 4, true);
        fieldBox(c, fPass, cx + cw / 2 + 4, wy + 104, cw / 2 - 4, true);

        int bw = (cw - 12) / 3;
        button(c, mx, my, cx, wy + 136, bw, 20, "Zapisz", true, true, this::save);
        button(c, mx, my, cx + bw + 6, wy + 136, bw, 20, busy ? "Trwa..." : "Testuj", !busy, false, () -> runTest(false));
        button(c, mx, my, cx + 2 * (bw + 6), wy + 136, bw, 20, "Sprawdź IP", !busy, false, () -> runTest(true));
        boolean inGame = client.world != null && client.getCurrentServerEntry() != null;
        button(c, mx, my, cx, wy + 162, cw, 20, "Rozłącz i połącz ponownie przez proxy", inGame, false, this::reconnect);

        // status
        int sy = wy + 190;
        int accent = active ? Ui.GREEN : 0x5C6460;
        Ui.panel(c, cx, sy, cw, 44, 8, Ui.mix(Ui.PANEL, accent, active ? .07f : .02f), Ui.mix(Ui.PANEL, accent, .8f), accent,
                active ? Ui.glowAmount(true, Util.getMeasuringTimeMs()) * .8f : 0);
        String l1 = active ? "AKTYWNE  " + cur.label() + (cur.hasAuth() ? "  (z loginem)" : "") : "WYŁĄCZONE (połączenia bezpośrednie)";
        Ui.text(c, Ui.fit(l1, cw - 20), cx + 10, sy + 9, active ? Ui.GREEN : Ui.GRAY);
        String l2; int col2;
        long now = Util.getMeasuringTimeMs();
        if (busy) { l2 = "Trwa łączenie z proxy..."; col2 = Ui.GRAY; }
        else if (!flash.isEmpty() && now < flashUntil) { l2 = flash; col2 = flashOk ? Ui.GREEN : Ui.RED; }
        else if (!exitIp.isEmpty()) { l2 = "IP wyjściowe: " + exitIp; col2 = Ui.WHITE; }
        else { l2 = "Kliknij serwer na liście - połączy przez to proxy"; col2 = 0x5C6460; }
        Ui.text(c, Ui.fit(l2, cw - 20), cx + 10, sy + 26, col2);
    }

    private void tabHistory(DrawContext c, int mx, int my, int cx, int wy, int cw, Snapshot cur) {
        Ui.text(c, "Historia proxy", cx, wy + 14, Ui.WHITE);
        List<HistoryEntry> list = ProxyConfig.history();
        button(c, mx, my, cx + cw - 70, wy + 9, 70, 18, "Wyczyść", !list.isEmpty(), false, ProxyConfig::clearHistory);
        if (list.isEmpty()) {
            Ui.textC(c, "Brak historii", cx + cw / 2, wy + 100, Ui.GRAY);
            Ui.textC(c, "Połączone adresy proxy pojawią się tutaj", cx + cw / 2, wy + 114, 0x5C6460);
            return;
        }
        int rowH = 26, visible = 8, top = wy + 36;
        scroll = Math.max(0, Math.min(scroll, Math.max(0, list.size() - visible)));
        for (int i = 0; i < visible && i + scroll < list.size(); i++) {
            HistoryEntry e = list.get(i + scroll);
            int y = top + i * rowH, h = rowH - 3;
            boolean current = e.host().equalsIgnoreCase(cur.host()) && e.port() == cur.port();
            boolean hov = in(mx, my, cx, y, cw, h);
            float hv = a("h" + i, hov ? 1 : 0);
            int accent = e.lastOk() ? Ui.GREEN : Ui.RED;
            Ui.panel(c, cx, y, cw, h, 6, Ui.mix(Ui.FIELD, 0x1C3A27, hv), Ui.mix(0x252B2C, current ? Ui.GREEN : accent, current ? .9f : .35f + .4f * hv), Ui.GREEN, current ? .4f * Ui.glowAmount(false, 0) : 0);
            Ui.rrect(c, cx + 7, y + 8, 5, 5, 2, 0xFF000000 | accent);
            Ui.text(c, e.label(), cx + 18, y + 3, Ui.WHITE);
            Ui.text(c, Ui.fit((e.user().isEmpty() ? "bez loginu" : "login: " + e.user()) + "  -  " + ago(e.lastUsed()), cw - 100), cx + 18, y + 13, Ui.GRAY);
            Ui.textR(c, "x", cx + cw - 8, y + 8, hov && in(mx, my, cx + cw - 20, y, 20, h) ? Ui.RED : 0x6A7470);
            Ui.textR(c, "+" + e.ok(), cx + cw - 52, y + 3, Ui.GREEN);
            Ui.textR(c, "-" + e.fail(), cx + cw - 52, y + 13, Ui.RED);
            hit(cx + cw - 22, y, 22, h, d -> ProxyConfig.removeHistory(e));
            hit(cx, y, cw - 22, h, d -> loadFromHistory(e));
        }
        if (list.size() > visible)
            Ui.textR(c, (scroll + 1) + "-" + Math.min(list.size(), scroll + visible) + " / " + list.size(), cx + cw, wy + H - 14, 0x5C6460);
    }

    private void tabInfo(DrawContext c, int mx, int my, int cx, int wy, int cw, Snapshot cur, boolean active) {
        Ui.text(c, "Informacje", cx, wy + 14, Ui.WHITE);
        Ui.text(c, "Status:", cx, wy + 34, Ui.GRAY);
        Ui.text(c, active ? "AKTYWNE" : "WYŁĄCZONE", cx + 60, wy + 34, active ? Ui.GREEN : Ui.GRAY);
        Ui.text(c, "Proxy:", cx, wy + 46, Ui.GRAY);
        Ui.text(c, cur.host().isEmpty() ? "-" : cur.label(), cx + 60, wy + 46, Ui.WHITE);
        Ui.text(c, "Logowanie:", cx, wy + 58, Ui.GRAY);
        Ui.text(c, cur.hasAuth() ? "login: " + cur.user() : "brak", cx + 60, wy + 58, Ui.WHITE);
        Ui.text(c, "DNS:", cx, wy + 70, Ui.GRAY);
        Ui.text(c, cur.dnsViaProxy() ? "przez proxy" : "lokalnie", cx + 60, wy + 70, Ui.WHITE);
        Ui.text(c, "IP wyjściowe:", cx, wy + 82, Ui.GRAY);
        Ui.text(c, exitIp.isEmpty() ? "(kliknij Sprawdź)" : exitIp, cx + 60, wy + 82, exitIp.isEmpty() ? 0x5C6460 : Ui.WHITE);
        button(c, mx, my, cx + cw - 70, wy + 78, 70, 16, busy ? "Trwa..." : "Sprawdź", !busy && cur.validate() == null, false, () -> runTest(true));

        Ui.text(c, "Ostatnie połączenia", cx, wy + 102, Ui.WHITE);
        List<ConnectionLog.Event> ev = ConnectionLog.latest(5);
        if (ev.isEmpty()) Ui.text(c, "Brak - wejdź na serwer lub kliknij Testuj", cx, wy + 120, 0x5C6460);
        for (int i = 0; i < ev.size(); i++) {
            ConnectionLog.Event e = ev.get(i);
            int y = wy + 114 + i * 25;
            int accent = e.ok() ? Ui.GREEN : Ui.RED;
            Ui.panel(c, cx, y, cw, 22, 6, Ui.mix(Ui.PANEL, accent, .05f), Ui.mix(Ui.PANEL, accent, .55f), accent, 0);
            Ui.text(c, e.ok() ? "UDANE" : "BŁĄD", cx + 8, y + 3, accent);
            Ui.textR(c, clock(e.time()) + (e.ms() > 0 ? "  " + e.ms() + " ms" : ""), cx + cw - 8, y + 3, Ui.GRAY);
            Ui.text(c, Ui.fit(e.ok() ? e.proxy() + " -> " + e.target() : e.message(), cw - 16), cx + 8, y + 12, e.ok() ? Ui.WHITE : 0xFFB0B0);
        }
    }

    private void tabSettings(DrawContext c, int mx, int my, int cx, int wy, int cw, Snapshot cur) {
        Ui.text(c, "Ustawienia", cx, wy + 14, Ui.WHITE);
        int tx = cx + cw - 28;
        Ui.text(c, "DNS przez proxy (zalecane)", cx, wy + 37, Ui.WHITE);
        toggle(c, tx, wy + 35, cur.dnsViaProxy(), "t_dns", () -> ProxyConfig.mutate(s -> new Snapshot(s.enabled(), s.host(), s.port(), s.user(), s.pass(), !s.dnsViaProxy(), s.timeoutMs())));
        Ui.text(c, "Animacje", cx, wy + 61, Ui.WHITE);
        toggle(c, tx, wy + 59, ProxyConfig.animations, "t_anim", () -> { ProxyConfig.animations = !ProxyConfig.animations; ProxyConfig.saveSoon(); });
        Ui.text(c, "Powiadomienia (prawy dolny róg)", cx, wy + 85, Ui.WHITE);
        toggle(c, tx, wy + 83, ProxyConfig.notifications, "t_notify", () -> { ProxyConfig.notifications = !ProxyConfig.notifications; ProxyConfig.saveSoon(); });

        int sec = Math.max(3, Math.min(30, cur.timeoutMs() / 1000));
        Ui.text(c, "Limit czasu połączenia: " + sec + " s", cx, wy + 110, Ui.WHITE);
        slider(c, cx, wy + 123, cw, (sec - 3) / 27f, v -> {
            int ns = 3 + (int) Math.round(v * 27);
            ProxyConfig.mutate(s -> new Snapshot(s.enabled(), s.host(), s.port(), s.user(), s.pass(), s.dnsViaProxy(), ns * 1000));
        });
        Ui.text(c, "Poświata: " + ProxyConfig.glow + "%", cx, wy + 147, Ui.WHITE);
        slider(c, cx, wy + 160, cw, ProxyConfig.glow / 100f, v -> ProxyConfig.glow = (int) Math.round(v * 100));

        button(c, mx, my, cx, wy + 190, cw / 2 - 3, 20, "Test: udane", true, false, () -> Toasts.push(true, "Połączono przez proxy", "1.2.3.4:1080 -> mc.example.pl:25565  (84 ms)"));
        button(c, mx, my, cx + cw / 2 + 3, wy + 190, cw / 2 - 3, 20, "Test: nieudane", true, false, () -> Toasts.push(false, "Połączenie nieudane", "Zły login lub hasło do proxy"));
        Ui.text(c, "Zmiany zapisują się automatycznie.", cx, wy + 218, 0x5C6460);
    }

    // ------------------------------------------------------------------ akcje

    /** Buduje Snapshot z pól tekstowych. Przy błędzie pokazuje komunikat i zwraca null. */
    private Snapshot fromFields(boolean enabled) {
        captureFields();
        String host = vHost.trim();
        String portTxt = vPort;
        if (host.indexOf(':') > 0 && host.indexOf(':') == host.lastIndexOf(':')) { // wklejone "ip:port"
            try {
                Object[] hp = ProxyConfig.parseHostPort(host);
                host = (String) hp[0]; portTxt = String.valueOf(hp[1]);
                fHost.setText(host); fPort.setText(portTxt); vHost = host; vPort = portTxt;
            } catch (IllegalArgumentException e) { flash(e.getMessage(), false); return null; }
        }
        int port;
        try { port = ProxyConfig.parsePort(portTxt); }
        catch (IllegalArgumentException e) { flash(e.getMessage(), false); return null; }
        Snapshot cur = ProxyConfig.current();
        Snapshot s = new Snapshot(enabled, host, port, vUser, vPass, cur.dnsViaProxy(), cur.timeoutMs());
        String err = s.validate();
        if (err != null) { flash(err, false); return null; }
        return s;
    }

    private void save() {
        Snapshot s = fromFields(ProxyConfig.current().enabled());
        if (s == null) return;
        ProxyConfig.set(s);
        flash(s.enabled() ? "Zapisano. Nowe połączenia pójdą przez " + s.label()
                : "Zapisano " + s.label() + " (VPN wyłączony - włącz przełącznikiem)", true);
    }

    private void toggleVpn() {
        Snapshot cur = ProxyConfig.current();
        if (cur.active()) {
            ProxyConfig.set(cur.withEnabled(false));
            flash("VPN wyłączony - następne połączenia będą bezpośrednie", true);
            return;
        }
        Snapshot s = fromFields(true);
        if (s == null) return; // błąd pokazany; VPN pozostaje wyłączony
        ProxyConfig.set(s);
        flash("VPN włączony: " + s.label() + ". Kliknij serwer, aby połączyć.", true);
    }

    private void runTest(boolean wantIp) {
        Snapshot s = fromFields(ProxyConfig.current().enabled());
        if (s == null || busy) return;
        busy = true;
        Thread t = new Thread(() -> {
            try {
                ProxyTester.Result r = ProxyTester.run(s, CHECK_HOST, 80, wantIp);
                ConnectionLog.report(s, r.ok(), "(test) " + CHECK_HOST, r.message(), r.ms());
                if (r.ok() && wantIp) exitIp = r.body();
                flash(r.ok() ? (wantIp ? "IP wyjściowe: " + r.body() + "  (" + r.ms() + " ms)" : r.message() + " (" + r.ms() + " ms)") : r.message(), r.ok());
            } finally { busy = false; }
        }, "proxyvpn-test");
        t.setDaemon(true);
        t.start();
    }

    private void loadFromHistory(HistoryEntry e) {
        fHost.setText(e.host()); fPort.setText(String.valueOf(e.port())); fUser.setText(e.user());
        if (!e.user().equals(ProxyConfig.current().user())) fPass.setText(""); // hasła nie ma w historii
        captureFields();
        tab = 0;
        flash(e.user().isEmpty() ? "Wczytano z historii. Włącz VPN." : "Wczytano z historii. Wpisz hasło i włącz VPN.", true);
    }

    /** Bezpieczne rozłączenie z aktualnym serwerem i ponowne wejście - tym razem przez aktualne proxy. */
    private void reconnect() {
        MinecraftClient mc = client;
        ServerInfo info = mc.getCurrentServerEntry();
        if (info == null || mc.world == null) { flash("Nie jesteś na serwerze", false); return; }
        ServerAddress addr = ServerAddress.parse(info.address);
        mc.world.disconnect();
        mc.disconnect();
        ConnectScreen.connect(new MultiplayerScreen(new TitleScreen()), mc, addr, info, false, null);
    }

    // ------------------------------------------------------------------ wejście

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0) {
            for (int i = hits.size() - 1; i >= 0; i--) {
                Hit h = hits.get(i);
                if (in(mx, my, h.x, h.y, h.w, h.h)) { h.action.accept(mx); return true; }
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (dragSetter != null) { dragSetter.accept(Math.max(0, Math.min(1, (mx - dragX) / dragW))); return true; }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (dragSetter != null) { dragSetter = null; ProxyConfig.saveSoon(); return true; }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double hAmount, double vAmount) {
        if (tab == 1) { scroll -= (int) Math.signum(vAmount); return true; }
        return super.mouseScrolled(mx, my, hAmount, vAmount);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (tab == 0 && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) { save(); return true; }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}
