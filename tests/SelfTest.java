import pl.proxyvpn.*;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Test rdzenia na PRAWDZIWYCH gniazdach: fałszywe serwery SOCKS5 (z auth i bez) + serwery HTTP "jaki mam IP". */
public class SelfTest {
    static int pass = 0, failCnt = 0;
    static void check(String name, boolean ok, String extra) {
        if (ok) { pass++; System.out.println("  OK   " + name); }
        else { failCnt++; System.out.println("  FAIL " + name + "  -> " + extra); }
    }

    // ------------------------------------------------ fake HTTP "ip" server
    static ServerSocket httpServer(String ip) throws IOException {
        ServerSocket ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            while (!ss.isClosed()) {
                try (Socket c = ss.accept()) {
                    c.setSoTimeout(2000);
                    InputStream in = c.getInputStream();
                    byte[] b = new byte[2048]; in.read(b);
                    byte[] body = (ip + "\n").getBytes();
                    c.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " + body.length + "\r\nConnection: close\r\n\r\n" + ip + "\n").getBytes());
                } catch (IOException ignored) { }
            }
        }); t.setDaemon(true); t.start();
        return ss;
    }

    // ------------------------------------------------ fake SOCKS5 server
    static class Socks {
        final ServerSocket ss; final String user, pass; final Map<String,Integer> dns = new HashMap<>();
        volatile String lastDomain; volatile int lastAtyp; volatile int connections; volatile int forceRep = 0;
        Socks(String user, String pass) throws IOException {
            this.user = user; this.pass = pass;
            ss = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
            Thread t = new Thread(() -> { while (!ss.isClosed()) { try { Socket c = ss.accept(); connections++; Thread h = new Thread(() -> handle(c)); h.setDaemon(true); h.start(); } catch (IOException e) { } } });
            t.setDaemon(true); t.start();
        }
        int port() { return ss.getLocalPort(); }
        void handle(Socket c) {
            try {
                DataInputStream in = new DataInputStream(c.getInputStream()); OutputStream out = c.getOutputStream();
                in.readUnsignedByte(); int n = in.readUnsignedByte(); byte[] m = new byte[n]; in.readFully(m);
                boolean has0 = false, has2 = false; for (byte x : m) { if (x == 0) has0 = true; if (x == 2) has2 = true; }
                if (user != null) {
                    if (!has2) { out.write(new byte[]{5, (byte) 0xFF}); return; }
                    out.write(new byte[]{5, 2}); in.readUnsignedByte();
                    int ul = in.readUnsignedByte(); byte[] u = new byte[ul]; in.readFully(u);
                    int pl = in.readUnsignedByte(); byte[] p = new byte[pl]; in.readFully(p);
                    boolean ok = new String(u, StandardCharsets.UTF_8).equals(user) && new String(p, StandardCharsets.UTF_8).equals(pass);
                    out.write(new byte[]{1, (byte) (ok ? 0 : 1)}); if (!ok) return;
                } else { if (!has0) { out.write(new byte[]{5, (byte) 0xFF}); return; } out.write(new byte[]{5, 0}); }
                in.readUnsignedByte(); in.readUnsignedByte(); in.readUnsignedByte(); int atyp = in.readUnsignedByte();
                lastAtyp = atyp; String host; byte[] addr;
                if (atyp == 3) { int l = in.readUnsignedByte(); addr = new byte[l]; in.readFully(addr); host = new String(addr); lastDomain = host; }
                else if (atyp == 1) { addr = new byte[4]; in.readFully(addr); host = InetAddress.getByAddress(addr).getHostAddress(); lastDomain = null; }
                else { addr = new byte[16]; in.readFully(addr); host = InetAddress.getByAddress(addr).getHostAddress(); lastDomain = null; }
                int port = (in.readUnsignedByte() << 8) | in.readUnsignedByte();
                if (forceRep != 0) { out.write(new byte[]{5, (byte) forceRep, 0, 1, 0,0,0,0, 0,0}); return; }
                Integer mapped = dns.get(host);
                Socket target;
                try { target = mapped != null ? new Socket(InetAddress.getLoopbackAddress(), mapped) : new Socket(host, port); }
                catch (IOException e) { out.write(new byte[]{5, 5, 0, 1, 0,0,0,0, 0,0}); return; }
                out.write(new byte[]{5, 0, 0, 1, 127,0,0,1, 0,0});
                Thread a = new Thread(() -> pipe(c, target)); a.setDaemon(true); a.start();
                pipe(target, c);
            } catch (IOException ignored) { } finally { try { c.close(); } catch (IOException e) { } }
        }
        static void pipe(Socket from, Socket to) { try { InputStream i = from.getInputStream(); OutputStream o = to.getOutputStream(); byte[] b = new byte[4096]; int n; while ((n = i.read(b)) > 0) { o.write(b, 0, n); o.flush(); } } catch (IOException e) { } finally { try { to.shutdownOutput(); } catch (IOException e) { } } }
        void close() throws IOException { ss.close(); }
    }

    static ProxyConfig.Snapshot snap(int port, String user, String pass) {
        return new ProxyConfig.Snapshot(true, "127.0.0.1", port, user, pass, true, 1500);
    }

    public static void main(String[] a) throws Exception {
        Path dir = Files.createTempDirectory("proxyvpn-test");
        Path cfg = dir.resolve("proxyvpn.properties");

        ServerSocket httpA = httpServer("198.51.100.10"), httpB = httpServer("203.0.113.77");
        Socks A = new Socks(null, null);            // proxy 1: bez hasła
        Socks B = new Socks("jan", "sekret!ąę");    // proxy 2: z loginem i hasłem (znaki UTF-8)
        A.dns.put("checkip.test", httpA.getLocalPort());
        B.dns.put("checkip.test", httpB.getLocalPort());

        System.out.println("== 1. SOCKS5 bez loginu i hasła, DNS przez proxy");
        var r = ProxyTester.run(snap(A.port(), "", ""), "checkip.test", 80, true);
        check("połączenie + IP wyjściowe z proxy A", r.ok() && r.body().equals("198.51.100.10"), r.message());
        check("nazwa hosta przekazana jako DOMAIN (ATYP=3), nie IP", A.lastAtyp == 3 && "checkip.test".equals(A.lastDomain), "atyp=" + A.lastAtyp);

        System.out.println("== 2. SOCKS5 z loginem i hasłem");
        r = ProxyTester.run(snap(B.port(), "jan", "sekret!ąę"), "checkip.test", 80, true);
        check("poprawne dane -> IP z proxy B", r.ok() && r.body().equals("203.0.113.77"), r.message());
        r = ProxyTester.run(snap(B.port(), "jan", "zlehaslo"), "checkip.test", 80, false);
        check("złe hasło -> czytelny błąd", !r.ok() && r.message().contains("login lub hasło"), r.message());
        r = ProxyTester.run(snap(B.port(), "", ""), "checkip.test", 80, false);
        check("brak danych, a proxy wymaga -> błąd", !r.ok() && r.message().toLowerCase().contains("odrzuciło metody"), r.message());
        r = ProxyTester.run(snap(A.port(), "jan", "x"), "checkip.test", 80, false);
        check("login podany, proxy bez auth -> i tak działa", r.ok(), r.message());

        System.out.println("== 3. Zmiana IP z proxy A na B w locie (jak ProxyConfig.current() przy każdym połączeniu)");
        ProxyConfig.resetForTests();
        ProxyConfig.set(snap(A.port(), "", ""));
        var s1 = ProxyConfig.current();
        var ip1 = ProxyTester.run(s1, "checkip.test", 80, true).body();
        ProxyConfig.set(snap(B.port(), "jan", "sekret!ąę"));
        var s2 = ProxyConfig.current();
        var ip2 = ProxyTester.run(s2, "checkip.test", 80, true).body();
        check("po set() następne połączenie używa nowego proxy", ip1.equals("198.51.100.10") && ip2.equals("203.0.113.77"), ip1 + " / " + ip2);
        ProxyConfig.set(snap(A.port(), "", ""));
        check("powrót na A", ProxyTester.run(ProxyConfig.current(), "checkip.test", 80, true).body().equals("198.51.100.10"), "");

        System.out.println("== 4. Wyłączanie / włączanie");
        ProxyConfig.mutate(s -> s.withEnabled(false));
        check("po wyłączeniu active()==false", !ProxyConfig.current().active(), "");
        ProxyConfig.mutate(s -> s.withEnabled(true));
        check("po włączeniu active()==true", ProxyConfig.current().active(), "");

        System.out.println("== 5. Błędne dane i niedziałające proxy");
        ServerSocket closed = new ServerSocket(0); int deadPort = closed.getLocalPort(); closed.close();
        r = ProxyTester.run(snap(deadPort, "", ""), "checkip.test", 80, false);
        check("zamknięty port -> 'odrzuciło połączenie'", !r.ok() && r.message().contains("odrzuciło połączenie"), r.message());
        ServerSocket hole = new ServerSocket(0, 5, InetAddress.getLoopbackAddress()); // przyjmuje, nic nie odpowiada
        long t0 = System.currentTimeMillis();
        r = ProxyTester.run(snap(hole.getLocalPort(), "", ""), "checkip.test", 80, false);
        long dt = System.currentTimeMillis() - t0;
        check("proxy milczy -> timeout (~1.5 s), nie wisi", !r.ok() && r.message().contains("czas") && dt < 4000, r.message() + " " + dt + "ms");
        ServerSocket junk = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Thread jt = new Thread(() -> { try (Socket c = junk.accept()) { c.getOutputStream().write("HTTP/1.0 400 Bad\r\n\r\n".getBytes()); Thread.sleep(300); } catch (Exception e) { } }); jt.setDaemon(true); jt.start();
        r = ProxyTester.run(snap(junk.getLocalPort(), "", ""), "checkip.test", 80, false);
        check("serwer nie-SOCKS5 -> rozpoznany", !r.ok() && r.message().contains("nie jest serwer SOCKS5"), r.message());
        r = ProxyTester.run(new ProxyConfig.Snapshot(true, "999.1.1.1", 1080, "", "", true, 1500), "x.test", 80, false);
        check("zły IP 999.1.1.1 -> walidacja", !r.ok() && r.message().contains("Nieprawidłowy adres"), r.message());
        r = ProxyTester.run(new ProxyConfig.Snapshot(true, "127.0.0.1", 70000, "", "", true, 1500), "x.test", 80, false);
        check("zły port 70000 -> walidacja", !r.ok() && r.message().contains("port"), r.message());
        r = ProxyTester.run(new ProxyConfig.Snapshot(true, "", 1080, "", "", true, 1500), "x.test", 80, false);
        check("pusty host -> walidacja", !r.ok(), r.message());
        r = ProxyTester.run(new ProxyConfig.Snapshot(true, "nie-istnieje.invalid", 1080, "", "", true, 1500), "x.test", 80, false);
        check("nieistniejący host proxy -> błąd DNS", !r.ok() && r.message().contains("Nie znaleziono"), r.message());
        A.forceRep = 5;
        r = ProxyTester.run(snap(A.port(), "", ""), "checkip.test", 80, false);
        check("proxy: serwer docelowy odrzuca -> osobny komunikat", !r.ok() && r.message().contains("docelowy odrzucił"), r.message());
        A.forceRep = 0;
        check("hasło bez loginu odrzucone", new ProxyConfig.Snapshot(true, "1.2.3.4", 1080, "", "x", true, 1000).validate() != null, "");
        check("1.2.3 odrzucone, 1.2.3.4 ok, host ok, IPv6 ok", !ProxyConfig.validHost("1.2.3") && ProxyConfig.validHost("1.2.3.4")
                && ProxyConfig.validHost("proxy.example.com") && ProxyConfig.validHost("::1") && !ProxyConfig.validHost("a b"), "");
        check("włączone + błędne = NIE active()", !new ProxyConfig.Snapshot(true, "", 1080, "", "", true, 1000).active(), "");

        System.out.println("== 6. Parsowanie 'host:port'");
        check("1.2.3.4:1080", Arrays.equals(ProxyConfig.parseHostPort("1.2.3.4:1080"), new Object[]{"1.2.3.4", 1080}), "");
        check("1.2.3.4 -> port 1080", ((Integer) ProxyConfig.parseHostPort("1.2.3.4")[1]) == 1080, "");
        check("[::1]:9050", Arrays.equals(ProxyConfig.parseHostPort("[::1]:9050"), new Object[]{"::1", 9050}), "");
        boolean thrown = false; try { ProxyConfig.parseHostPort("1.2.3.4:abc"); } catch (IllegalArgumentException e) { thrown = true; }
        check("zły port rzuca czytelny błąd", thrown, "");

        System.out.println("== 7. Zapis / odczyt configu i historia (bez hasła w historii i logach)");
        ProxyConfig.resetForTests();
        ProxyConfig.init(cfg);
        ProxyConfig.set(new ProxyConfig.Snapshot(true, "10.0.0.5", 1081, "jan", "tajne-haslo", true, 7000));
        ProxyConfig.recordResult("10.0.0.5", 1081, "jan", true);
        ProxyConfig.recordResult("10.0.0.6", 1080, "", false);
        ProxyConfig.recordResult("10.0.0.5", 1081, "jan", true);
        ProxyConfig.glow = 33; ProxyConfig.animations = false;
        ProxyConfig.saveNow();
        ProxyConfig.resetForTests();
        ProxyConfig.init(cfg);
        var c = ProxyConfig.current();
        check("odczyt: host/port/user/pass/timeout", c.host().equals("10.0.0.5") && c.port() == 1081 && c.user().equals("jan") && c.pass().equals("tajne-haslo") && c.timeoutMs() == 7000 && c.enabled(), c.toString());
        var h = ProxyConfig.history();
        check("historia: 2 wpisy, najnowszy pierwszy, liczniki", h.size() == 2 && h.get(0).host().equals("10.0.0.5") && h.get(0).ok() == 2 && h.get(1).fail() == 1, h.toString());
        check("ustawienia GUI zapisane", ProxyConfig.glow == 33 && !ProxyConfig.animations, "");
        check("toString/etykiety nie zawierają hasła", !c.toString().contains("tajne-haslo") && !h.toString().contains("tajne-haslo"), c.toString());
        String file = Files.readString(cfg);
        check("historia w pliku bez hasła (hasło tylko w polu pass)", file.split("tajne-haslo", -1).length == 2, "");
        // uszkodzony config
        Files.writeString(cfg, "enabled=true\nhost=\nport=abc\n");
        ProxyConfig.resetForTests(); ProxyConfig.init(cfg);
        check("config z błędami -> enabled wymuszone na false", !ProxyConfig.current().enabled() && !ProxyConfig.current().active(), ProxyConfig.current().toString());

        System.out.println("== 8. Komunikaty błędów nie ujawniają hasła");
        var sn = new ProxyConfig.Snapshot(true, "1.2.3.4", 1080, "u", "supersekret", true, 5000);
        String m = ProxyErrors.describe(new IOException("cos supersekret cos"), sn);
        check("sanitize usuwa hasło", !m.contains("supersekret"), m);
        check("ConnectException -> czytelnie", ProxyErrors.describe(new ConnectException("Connection refused"), sn).contains("odrzuciło"), "");

        System.out.println("== 9. Dziennik zdarzeń + historia");
        ProxyConfig.resetForTests(); ConnectionLog.clearForTests();
        AtomicReference<ConnectionLog.Event> got = new AtomicReference<>();
        ConnectionLog.addListener(got::set);
        ConnectionLog.report(snap(1080, "", ""), true, "mc.example.com:25565", "OK", 42);
        check("listener (toast) dostał zdarzenie, log i historia zapisane", got.get() != null && got.get().ok() && ConnectionLog.latest(5).size() == 1 && ProxyConfig.history().size() == 1, "");

        System.out.println("\nWYNIK: " + pass + " OK, " + failCnt + " FAIL");
        System.exit(failCnt == 0 ? 0 : 1);
    }
}
