package pl.proxyvpn;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/** Dziennik wyników połączeń przez proxy (pamięć + historia w configu). Bez haseł. */
public final class ConnectionLog {

    public record Event(long time, boolean ok, String proxy, String target, String message, long ms) {}

    private static final int MAX = 60;
    private static final Deque<Event> EVENTS = new ArrayDeque<>();
    private static final List<Consumer<Event>> LISTENERS = new CopyOnWriteArrayList<>();

    private ConnectionLog() {}

    public static void addListener(Consumer<Event> l) { LISTENERS.add(l); }

    public static void report(ProxyConfig.Snapshot s, boolean ok, String target, String message, long ms) {
        Event e = new Event(System.currentTimeMillis(), ok, s.label(), target, message, ms);
        synchronized (EVENTS) {
            EVENTS.addFirst(e);
            while (EVENTS.size() > MAX) EVENTS.removeLast();
        }
        ProxyConfig.recordResult(s.host(), s.port(), s.user(), ok);
        for (Consumer<Event> l : LISTENERS) {
            try { l.accept(e); } catch (RuntimeException ignored) { }
        }
    }

    /** Najnowsze zdarzenia (najnowsze pierwsze). */
    public static List<Event> latest(int n) {
        synchronized (EVENTS) {
            List<Event> out = new ArrayList<>();
            for (Event e : EVENTS) { if (out.size() >= n) break; out.add(e); }
            return out;
        }
    }

    public static Event last() {
        synchronized (EVENTS) { return EVENTS.peekFirst(); }
    }

    public static void clearForTests() { synchronized (EVENTS) { EVENTS.clear(); } LISTENERS.clear(); }
}
