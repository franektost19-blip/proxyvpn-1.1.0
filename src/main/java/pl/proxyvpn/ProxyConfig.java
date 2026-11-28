package pl.proxyvpn;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

/**
 * Konfiguracja proxy. Czysta Java (bez Fabric/Minecraft), dzięki temu da się ją testować osobno.
 *
 * Stan proxy to NIEZMIENNY {@link Snapshot} trzymany w jednym polu volatile. Każde nowe połączenie
 * odczytuje {@link #current()} dokładnie w chwili nawiązywania połączenia - nic nie jest cache'owane,
 * więc po zmianie IP kolejne połączenie zawsze idzie przez nowe proxy.
 */
public final class ProxyConfig {

    public static final int DEFAULT_TIMEOUT_MS = 10_000;
    public static final int MAX_HISTORY = 20;

    /** Niezmienny zapis ustawień proxy. Hasło NIGDY nie trafia do toString(). */
    public record Snapshot(boolean enabled, String host, int port, String user, String pass,
                           boolean dnsViaProxy, int timeoutMs) {

        public Snapshot {
            host = host == null ? "" : host.trim();
            user = user == null ? "" : user;
            pass = pass == null ? "" : pass;
        }

        /** @return opis błędu albo null, gdy ustawienia są poprawne. */
        public String validate() {
            if (host.isEmpty()) return "Brak adresu IP / hosta proxy";
            if (!validHost(host)) return "Nieprawidłowy adres proxy: " + host;
            if (port < 1 || port > 65535) return "Nieprawidłowy port (dozwolone 1-65535)";
            if (user.getBytes(StandardCharsets.UTF_8).length > 255
                    || pass.getBytes(StandardCharsets.UTF_8).length > 255)
                return "Login lub hasło za długie (max 255 bajtów)";
            if (user.isEmpty() && !pass.isEmpty()) return "Podano hasło bez loginu";
            return null;
        }

        /** VPN jest "aktywny" tylko, gdy włączony ORAZ poprawnie skonfigurowany. */
        public boolean active() { return enabled && validate() == null; }

        public boolean hasAuth() { return !user.isEmpty(); }

        public String label() { return (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + ":" + port; }

        public Snapshot withEnabled(boolean e) { return new Snapshot(e, host, port, user, pass, dnsViaProxy, timeoutMs); }

        @Override public String toString() {
            return "Snapshot[enabled=" + enabled + ", proxy=" + label() + ", auth=" + hasAuth()
                    + ", dns=" + dnsViaProxy + ", timeoutMs=" + timeoutMs + "]";
        }
    }

    /** Wpis historii użytych proxy (bez hasła). */
    public record HistoryEntry(String host, int port, String user, int ok, int fail, long lastUsed, boolean lastOk) {
        public String label() { return host + ":" + port; }
    }

    // ---------------------------------------------------------------- stan

    private static final Object LOCK = new Object();
    private static volatile Snapshot current = new Snapshot(false, "", 1080, "", "", true, DEFAULT_TIMEOUT_MS);
    private static final List<HistoryEntry> history = new ArrayList<>();
    private static Path file;

    public static volatile boolean animations = true;
    public static volatile boolean notifications = true;
    public static volatile int glow = 70; // 0..100

    private static final ScheduledExecutorService SAVER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "proxyvpn-saver");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean savePending = new AtomicBoolean();

    private ProxyConfig() {}

    public static Snapshot current() { return current; }

    /** Ustawia nowe proxy. Efekt: od razu dla następnego połączenia. */
    public static void set(Snapshot s) {
        synchronized (LOCK) { current = s; }
        saveSoon();
    }

    public static void mutate(UnaryOperator<Snapshot> f) {
        synchronized (LOCK) { current = f.apply(current); }
        saveSoon();
    }

    // ---------------------------------------------------------------- historia

    public static List<HistoryEntry> history() {
        synchronized (LOCK) { return new ArrayList<>(history); }
    }

    public static void recordResult(String host, int port, String user, boolean ok) {
        synchronized (LOCK) {
            HistoryEntry old = null;
            for (HistoryEntry e : history) {
                if (e.host().equalsIgnoreCase(host) && e.port() == port && e.user().equals(user)) { old = e; break; }
            }
            history.remove(old);
            HistoryEntry n = old == null
                    ? new HistoryEntry(host, port, user, ok ? 1 : 0, ok ? 0 : 1, System.currentTimeMillis(), ok)
                    : new HistoryEntry(host, port, user, old.ok() + (ok ? 1 : 0), old.fail() + (ok ? 0 : 1),
                    System.currentTimeMillis(), ok);
            history.add(0, n);
            while (history.size() > MAX_HISTORY) history.remove(history.size() - 1);
        }
        saveSoon();
    }

    public static void removeHistory(HistoryEntry e) {
        synchronized (LOCK) { history.remove(e); }
        saveSoon();
    }

    public static void clearHistory() {
        synchronized (LOCK) { history.clear(); }
        saveSoon();
    }

    // ---------------------------------------------------------------- walidacja

    private static final Pattern HOSTNAME = Pattern.compile(
            "^(?=.{1,253}$)[A-Za-z0-9_]([A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?(\\.[A-Za-z0-9_]([A-Za-z0-9_-]{0,61}[A-Za-z0-9_])?)*$");
    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern DIGITS_DOTS = Pattern.compile("^[0-9.]+$");

    public static boolean validHost(String h) {
        if (h == null || h.isEmpty()) return false;
        if (h.indexOf(':') >= 0) { // IPv6 - literał, nie robi DNS
            if (!h.matches("[0-9A-Fa-f:.]+")) return false;
            try { InetAddress.getByName(h); return true; } catch (Exception e) { return false; }
        }
        if (IPV4.matcher(h).matches()) {
            for (String p : h.split("\\.")) if (Integer.parseInt(p) > 255) return false;
            return true;
        }
        if (DIGITS_DOTS.matcher(h).matches()) return false; // np. "1.2.3" albo "300.1.1.1"
        return HOSTNAME.matcher(h).matches();
    }

    public static boolean isIpLiteral(String h) {
        if (h == null) return false;
        if (h.indexOf(':') >= 0) return h.matches("[0-9A-Fa-f:.%a-zA-Z0-9]+");
        return IPV4.matcher(h).matches();
    }

    /** Parsuje "host:port", "1.2.3.4", "[::1]:1080". Zwraca {host, port} lub rzuca IllegalArgumentException. */
    public static Object[] parseHostPort(String in) {
        String s = in == null ? "" : in.trim();
        if (s.isEmpty()) throw new IllegalArgumentException("Brak adresu proxy");
        String host = s; int port = 1080;
        if (s.startsWith("[")) {
            int end = s.indexOf(']');
            if (end < 0) throw new IllegalArgumentException("Brak ']' w adresie IPv6");
            host = s.substring(1, end);
            if (end + 1 < s.length()) {
                if (s.charAt(end + 1) != ':') throw new IllegalArgumentException("Nieprawidłowy adres");
                port = parsePort(s.substring(end + 2));
            }
        } else {
            int c = s.lastIndexOf(':');
            if (c >= 0 && s.indexOf(':') == c) { host = s.substring(0, c); port = parsePort(s.substring(c + 1)); }
        }
        return new Object[]{host, port};
    }

    public static int parsePort(String p) {
        try {
            int v = Integer.parseInt(p.trim());
            if (v < 1 || v > 65535) throw new NumberFormatException();
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Nieprawidłowy port: \"" + p + "\" (dozwolone 1-65535)");
        }
    }

    // ---------------------------------------------------------------- zapis / odczyt

    public static void init(Path configFile) {
        synchronized (LOCK) { file = configFile; }
        load();
    }

    public static void load() {
        Path f;
        synchronized (LOCK) { f = file; }
        if (f == null || !Files.exists(f)) return;
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(f)) {
            p.load(new java.io.InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            System.err.println("[proxyvpn] Nie udało się wczytać configu: " + e.getMessage());
            return;
        }
        synchronized (LOCK) {
            int port = safeInt(p.getProperty("port"), 1080);
            int timeout = Math.max(2000, Math.min(60000, safeInt(p.getProperty("timeout"), DEFAULT_TIMEOUT_MS)));
            Snapshot s = new Snapshot(Boolean.parseBoolean(p.getProperty("enabled", "false")),
                    p.getProperty("host", ""), port, p.getProperty("user", ""), p.getProperty("pass", ""),
                    Boolean.parseBoolean(p.getProperty("dns", "true")), timeout);
            if (s.enabled() && s.validate() != null) s = s.withEnabled(false); // nigdy "ON" z błędną konfiguracją
            current = s;
            animations = Boolean.parseBoolean(p.getProperty("anim", "true"));
            notifications = Boolean.parseBoolean(p.getProperty("notify", "true"));
            glow = Math.max(0, Math.min(100, safeInt(p.getProperty("glow"), 70)));
            history.clear();
            int n = safeInt(p.getProperty("history.count"), 0);
            for (int i = 0; i < n && i < MAX_HISTORY; i++) {
                String k = "history." + i + ".";
                String h = p.getProperty(k + "host");
                if (h == null || !validHost(h)) continue;
                history.add(new HistoryEntry(h, safeInt(p.getProperty(k + "port"), 1080), p.getProperty(k + "user", ""),
                        safeInt(p.getProperty(k + "ok"), 0), safeInt(p.getProperty(k + "fail"), 0),
                        safeLong(p.getProperty(k + "last"), 0), Boolean.parseBoolean(p.getProperty(k + "lastOk", "false"))));
            }
        }
    }

    public static void saveSoon() {
        if (savePending.compareAndSet(false, true)) {
            SAVER.schedule(() -> { savePending.set(false); saveNow(); }, 400, TimeUnit.MILLISECONDS);
        }
    }

    public static void saveNow() {
        Properties p = new Properties();
        Path f;
        synchronized (LOCK) {
            f = file;
            if (f == null) return;
            Snapshot s = current;
            p.setProperty("enabled", String.valueOf(s.enabled()));
            p.setProperty("host", s.host());
            p.setProperty("port", String.valueOf(s.port()));
            p.setProperty("user", s.user());
            p.setProperty("pass", s.pass());
            p.setProperty("dns", String.valueOf(s.dnsViaProxy()));
            p.setProperty("timeout", String.valueOf(s.timeoutMs()));
            p.setProperty("anim", String.valueOf(animations));
            p.setProperty("notify", String.valueOf(notifications));
            p.setProperty("glow", String.valueOf(glow));
            p.setProperty("history.count", String.valueOf(history.size()));
            for (int i = 0; i < history.size(); i++) {
                HistoryEntry e = history.get(i);
                String k = "history." + i + ".";
                p.setProperty(k + "host", e.host());
                p.setProperty(k + "port", String.valueOf(e.port()));
                p.setProperty(k + "user", e.user());
                p.setProperty(k + "ok", String.valueOf(e.ok()));
                p.setProperty(k + "fail", String.valueOf(e.fail()));
                p.setProperty(k + "last", String.valueOf(e.lastUsed()));
                p.setProperty(k + "lastOk", String.valueOf(e.lastOk()));
            }
        }
        try {
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            try (OutputStream out = Files.newOutputStream(tmp)) {
                p.store(new java.io.OutputStreamWriter(out, StandardCharsets.UTF_8), "ProxyVPN (zawiera haslo proxy - nie udostepniaj!)");
            }
            try { Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------")); } catch (Exception ignored) { }
            try {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            System.err.println("[proxyvpn] Nie udało się zapisać configu: " + e.getMessage());
        }
    }

    private static int safeInt(String s, int def) {
        try { return s == null ? def : Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static long safeLong(String s, long def) {
        try { return s == null ? def : Long.parseLong(s.trim()); } catch (NumberFormatException e) { return def; }
    }

    /** Tylko do testów: czyści stan w pamięci. */
    public static void resetForTests() {
        synchronized (LOCK) {
            current = new Snapshot(false, "", 1080, "", "", true, DEFAULT_TIMEOUT_MS);
            history.clear();
            file = null;
            animations = true; notifications = true; glow = 70;
        }
    }

    public static String lower(String s) { return s.toLowerCase(Locale.ROOT); }
}
