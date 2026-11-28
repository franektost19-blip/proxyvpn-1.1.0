package pl.proxyvpn;

import java.io.EOFException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;

/** Tłumaczy wyjątki sieciowe/Netty na czytelne komunikaty. Nigdy nie zwraca hasła. */
public final class ProxyErrors {

    private ProxyErrors() {}

    public static String describe(Throwable t, ProxyConfig.Snapshot s) {
        String raw = "";
        String low = "";
        Throwable c = t;
        for (int i = 0; c != null && i < 8; i++, c = c.getCause()) {
            String m = c.getMessage() == null ? "" : c.getMessage();
            raw = raw.isEmpty() ? m : raw;
            low += " " + c.getClass().getSimpleName().toLowerCase(Locale.ROOT) + " " + m.toLowerCase(Locale.ROOT);
            if (c instanceof UnknownHostException)
                return "Nie znaleziono hosta (DNS): " + sanitize(m, s);
        }
        if (low.contains("unsuccessful authentication") || low.contains("authentication failed")
                || low.contains("auth") && low.contains("fail") || low.contains("unauthorized"))
            return "Zły login lub hasło do proxy";
        if (low.contains("status: refused") || low.contains("status: connection_refused"))
            return "Serwer docelowy odrzucił połączenie (proxy działa)";
        if (low.contains("host_unreachable")) return "Proxy: host docelowy nieosiągalny";
        if (low.contains("network_unreachable")) return "Proxy: sieć docelowa nieosiągalna";
        if (low.contains("forbidden")) return "Proxy zabrania tego połączenia (reguły proxy)";
        if (low.contains("status: failure")) return "Proxy zgłosiło ogólny błąd SOCKS";
        if (low.contains("connecttimeout") || low.contains("timed out") || low.contains("timeout")
                || t instanceof SocketTimeoutException)
            return "Przekroczono czas - proxy nie odpowiada (" + (s.timeoutMs() / 1000) + " s)";
        if (low.contains("refused") || t instanceof ConnectException)
            return "Proxy odrzuciło połączenie - sprawdź IP i port";
        if (t instanceof NoRouteToHostException || low.contains("no route"))
            return "Brak trasy do proxy - sprawdź adres";
        if (low.contains("disconnected") || t instanceof EOFException || low.contains("closed"))
            return "Proxy zamknęło połączenie (czy to na pewno SOCKS5?)";
        String name = t.getClass().getSimpleName();
        return name + (raw.isEmpty() ? "" : ": " + sanitize(raw, s));
    }

    /** Usuwa hasło z tekstu (gdyby jakaś biblioteka je wypisała). */
    public static String sanitize(String text, ProxyConfig.Snapshot s) {
        if (text == null) return "";
        if (s != null && s.pass() != null && s.pass().length() >= 3) text = text.replace(s.pass(), "***");
        return text.length() > 160 ? text.substring(0, 160) + "..." : text;
    }
}
