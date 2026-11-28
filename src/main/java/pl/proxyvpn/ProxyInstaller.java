package pl.proxyvpn;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.handler.proxy.Socks5ProxyHandler;

import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dokleja SOCKS5 do pipeline'u Netty KAŻDEGO nowego połączenia klienta Minecrafta.
 * Konfiguracja jest czytana w chwili tworzenia połączenia (ProxyConfig.current()), nic nie jest cache'owane.
 * Zasada "fail closed": jeśli proxy jest włączone, a coś jest nie tak, połączenie SIĘ NIE UDAJE
 * (zamiast po cichu łączyć bezpośrednio z prawdziwego IP).
 */
public final class ProxyInstaller {

    private ProxyInstaller() {}

    public static void install(ChannelPipeline pipeline) {
        ProxyConfig.Snapshot s = ProxyConfig.current();
        if (!s.enabled()) return; // użytkownik wyłączył proxy -> połączenie bezpośrednie

        try {
            String err = s.validate();
            if (err != null) { failClosed(pipeline, s, err); return; }

            InetSocketAddress proxy = new InetSocketAddress(s.host(), s.port()); // rozwiązuje adres proxy
            if (proxy.isUnresolved()) { failClosed(pipeline, s, "Nie znaleziono hosta proxy: " + s.host()); return; }

            Socks5ProxyHandler handler = s.hasAuth()
                    ? new Socks5ProxyHandler(proxy, s.user(), s.pass())
                    : new Socks5ProxyHandler(proxy);
            handler.setConnectTimeoutMillis(s.timeoutMs());

            pipeline.addFirst("proxyvpn", handler);
            // Ten handler leży BLIŻEJ końca pipeline'u, więc zdarzenie connect() trafia do niego jako pierwsze
            // (zdarzenia wychodzące idą od końca do początku), a dopiero potem do Socks5ProxyHandler.
            pipeline.addAfter("proxyvpn", "proxyvpn_route", new Route(s, handler));
        } catch (Throwable t) {
            failClosed(pipeline, s, "Błąd inicjalizacji proxy: " + ProxyErrors.describe(t, s));
        }
    }

    private static void failClosed(ChannelPipeline pipeline, ProxyConfig.Snapshot s, String msg) {
        ProxyVpnMod.LOGGER.warn("[ProxyVPN] Połączenie zablokowane (fail-closed): {}", msg);
        pipeline.addFirst("proxyvpn_block", new ChannelOutboundHandlerAdapter() {
            private final AtomicBoolean reported = new AtomicBoolean();
            @Override
            public void connect(ChannelHandlerContext ctx, SocketAddress remote, SocketAddress local, ChannelPromise promise) {
                if (reported.compareAndSet(false, true))
                    ConnectionLog.report(s, false, describe(remote), msg, 0);
                promise.setFailure(new ConnectException("ProxyVPN: " + msg));
            }
        });
    }

    private static String describe(SocketAddress a) {
        if (a instanceof InetSocketAddress i) return i.getHostString() + ":" + i.getPort();
        return String.valueOf(a);
    }

    private static final class Route extends ChannelOutboundHandlerAdapter {
        private final ProxyConfig.Snapshot s;
        private final Socks5ProxyHandler handler;
        private final AtomicBoolean reported = new AtomicBoolean();

        Route(ProxyConfig.Snapshot s, Socks5ProxyHandler handler) { this.s = s; this.handler = handler; }

        @Override
        public void connect(ChannelHandlerContext ctx, SocketAddress remote, SocketAddress local, ChannelPromise promise) throws Exception {
            final long t0 = System.nanoTime();
            // DNS przez proxy: zamiast IP przekazujemy proxy NAZWĘ hosta (ATYP=DOMAIN).
            if (s.dnsViaProxy() && remote instanceof InetSocketAddress isa && !isa.isUnresolved()) {
                String hs = isa.getHostString();
                if (hs != null && !ProxyConfig.isIpLiteral(hs))
                    remote = InetSocketAddress.createUnresolved(hs, isa.getPort());
            }
            final String target = describe(remote);

            // 1) TCP do proxy się nie udał (odrzucone / timeout / brak trasy)
            promise.addListener((ChannelFutureListener) f -> {
                if (!f.isSuccess() && reported.compareAndSet(false, true))
                    ConnectionLog.report(s, false, target, ProxyErrors.describe(f.cause(), s), ms(t0));
            });
            // 2) handshake SOCKS5 zakończony (sukces albo błąd uwierzytelniania / odmowa)
            handler.connectFuture().addListener(f -> {
                if (!reported.compareAndSet(false, true)) return;
                if (f.isSuccess()) ConnectionLog.report(s, true, target, "Połączono przez proxy", ms(t0));
                else ConnectionLog.report(s, false, target, ProxyErrors.describe(f.cause(), s), ms(t0));
            });
            ctx.connect(remote, local, promise);
        }

        private static long ms(long t0) { return (System.nanoTime() - t0) / 1_000_000; }
    }
}
