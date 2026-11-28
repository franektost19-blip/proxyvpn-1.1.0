package pl.proxyvpn;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;

/**
 * Prawdziwy klient SOCKS5 (RFC 1928 + RFC 1929) na zwykłych gniazdach JDK.
 * Służy do przycisków "Testuj" i "Sprawdź IP" w GUI. Wysyła nazwę hosta jako DOMAIN (DNS po stronie proxy).
 */
public final class ProxyTester {

    public record Result(boolean ok, String message, long ms, String body) {}

    private ProxyTester() {}

    /** Łączy się z proxy, robi handshake SOCKS5 i CONNECT do targetHost:targetPort. Jeśli httpGet - pobiera body. */
    public static Result run(ProxyConfig.Snapshot s, String targetHost, int targetPort, boolean httpGet) {
        String err = s.validate();
        if (err != null) return new Result(false, err, 0, "");
        long t0 = System.nanoTime();
        int timeout = Math.max(1000, s.timeoutMs());
        try (Socket sock = new Socket()) {
            InetSocketAddress proxy = new InetSocketAddress(s.host(), s.port());
            if (proxy.isUnresolved()) return new Result(false, "Nie znaleziono hosta proxy: " + s.host(), 0, "");
            sock.connect(proxy, timeout);
            sock.setSoTimeout(timeout);
            sock.setTcpNoDelay(true);
            InputStream in0 = sock.getInputStream();
            DataInputStream in = new DataInputStream(in0);
            OutputStream out = sock.getOutputStream();

            // --- 1. wybór metody uwierzytelniania
            if (s.hasAuth()) out.write(new byte[]{5, 2, 0, 2}); else out.write(new byte[]{5, 1, 0});
            out.flush();
            int ver = in.readUnsignedByte();
            int method = in.readUnsignedByte();
            if (ver != 5) return fail("To nie jest serwer SOCKS5 (zła odpowiedź na handshake)", t0);
            if (method == 0xFF) return fail("Proxy odrzuciło metody uwierzytelniania (wymaga innej metody)", t0);
            if (method == 2) {
                if (!s.hasAuth()) return fail("Proxy wymaga loginu i hasła", t0);
                byte[] u = s.user().getBytes(StandardCharsets.UTF_8);
                byte[] p = s.pass().getBytes(StandardCharsets.UTF_8);
                ByteArrayOutputStream b = new ByteArrayOutputStream();
                b.write(1); b.write(u.length); b.write(u); b.write(p.length); b.write(p);
                out.write(b.toByteArray()); out.flush();
                int av = in.readUnsignedByte();
                int st = in.readUnsignedByte();
                if (av != 1 || st != 0) return fail("Zły login lub hasło do proxy", t0);
            } else if (method != 0) {
                return fail("Proxy wybrało nieobsługiwaną metodę uwierzytelniania (" + method + ")", t0);
            }

            // --- 2. CONNECT (DOMAIN gdy nazwa, IP gdy literał)
            ByteArrayOutputStream req = new ByteArrayOutputStream();
            req.write(5); req.write(1); req.write(0);
            if (ProxyConfig.isIpLiteral(targetHost)) {
                byte[] a = InetAddress.getByName(targetHost).getAddress();
                req.write(a.length == 4 ? 1 : 4); req.write(a);
            } else {
                byte[] h = targetHost.getBytes(StandardCharsets.US_ASCII);
                if (h.length > 255) return new Result(false, "Za długa nazwa hosta docelowego", 0, "");
                req.write(3); req.write(h.length); req.write(h);
            }
            req.write(targetPort >> 8); req.write(targetPort & 0xFF);
            out.write(req.toByteArray()); out.flush();

            int rv = in.readUnsignedByte();
            int rep = in.readUnsignedByte();
            in.readUnsignedByte(); // RSV
            int atyp = in.readUnsignedByte();
            if (rv != 5) return fail("Nieprawidłowa odpowiedź SOCKS5 na CONNECT", t0);
            if (rep != 0) return fail(replyText(rep), t0);
            int skip = switch (atyp) {
                case 1 -> 4;
                case 4 -> 16;
                case 3 -> in.readUnsignedByte();
                default -> throw new IOException("Nieznany typ adresu w odpowiedzi proxy: " + atyp);
            };
            in.readFully(new byte[skip + 2]);
            long ms = (System.nanoTime() - t0) / 1_000_000;

            if (!httpGet) return new Result(true, "Proxy działa - połączono z " + targetHost + ":" + targetPort, ms, "");

            // --- 3. proste HTTP GET przez tunel (do sprawdzenia IP wyjściowego)
            out.write(("GET / HTTP/1.1\r\nHost: " + targetHost + "\r\nUser-Agent: ProxyVPN\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.flush();
            ByteArrayOutputStream resp = new ByteArrayOutputStream();
            byte[] buf = new byte[1024];
            int n;
            try {
                while (resp.size() < 8192 && (n = in0.read(buf)) > 0) resp.write(buf, 0, n);
            } catch (SocketTimeoutException e) {
                if (resp.size() == 0) throw e;
            }
            String text = resp.toString(StandardCharsets.UTF_8);
            int i = text.indexOf("\r\n\r\n");
            String body = (i >= 0 ? text.substring(i + 4) : text).trim();
            if (body.contains("\n")) body = body.substring(0, body.indexOf('\n')).trim();
            if (!body.matches("[0-9a-fA-F:.]{3,45}"))
                return new Result(false, "Serwer sprawdzający IP zwrócił nieoczekiwaną odpowiedź", ms, "");
            return new Result(true, "IP wyjściowe: " + body, ms, body);
        } catch (SocketTimeoutException e) {
            return fail("Przekroczono czas - proxy nie odpowiada (" + (timeout / 1000.0) + " s)", t0);
        } catch (ConnectException e) {
            return fail("Proxy odrzuciło połączenie - sprawdź IP i port", t0);
        } catch (UnknownHostException e) {
            return fail("Nie znaleziono hosta: " + ProxyErrors.sanitize(e.getMessage(), s), t0);
        } catch (NoRouteToHostException e) {
            return fail("Brak trasy do proxy - sprawdź adres", t0);
        } catch (EOFException e) {
            return fail("Proxy zamknęło połączenie (czy to na pewno SOCKS5?)", t0);
        } catch (IOException e) {
            return fail(ProxyErrors.describe(e, s), t0);
        }
    }

    private static Result fail(String msg, long t0) {
        return new Result(false, msg, (System.nanoTime() - t0) / 1_000_000, "");
    }

    static String replyText(int rep) {
        return switch (rep) {
            case 1 -> "Proxy zgłosiło ogólny błąd SOCKS";
            case 2 -> "Reguły proxy zabraniają tego połączenia";
            case 3 -> "Proxy: sieć docelowa nieosiągalna";
            case 4 -> "Proxy: host docelowy nieosiągalny";
            case 5 -> "Serwer docelowy odrzucił połączenie (proxy działa)";
            case 6 -> "Proxy: wygasł TTL";
            case 7 -> "Proxy nie obsługuje komendy CONNECT";
            case 8 -> "Proxy nie obsługuje tego typu adresu";
            default -> "Proxy zwróciło nieznany kod błędu " + rep;
        };
    }
}
