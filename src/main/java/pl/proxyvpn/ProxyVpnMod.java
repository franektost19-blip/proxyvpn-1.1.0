package pl.proxyvpn;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pl.proxyvpn.gui.ProxyScreen;
import pl.proxyvpn.gui.Toasts;
import pl.proxyvpn.gui.Ui;

public class ProxyVpnMod implements ClientModInitializer {
    public static final Logger LOGGER = LoggerFactory.getLogger("proxyvpn");
    private static final String CHECK_HOST = "checkip.amazonaws.com";
    private static KeyBinding openKey;

    @Override
    public void onInitializeClient() {
        ProxyConfig.init(FabricLoader.getInstance().getConfigDir().resolve("proxyvpn.properties"));
        Runtime.getRuntime().addShutdownHook(new Thread(ProxyConfig::saveNow, "proxyvpn-flush"));
        Toasts.init();
        // Do logów trafia tylko adres proxy, cel i wynik. Hasło NIGDY.
        ConnectionLog.addListener(e -> {
            if (e.ok()) LOGGER.debug("[ProxyVPN] OK {} -> {} ({} ms)", e.proxy(), e.target(), e.ms());
            else LOGGER.warn("[ProxyVPN] BŁĄD {} -> {}: {}", e.proxy(), e.target(), e.message());
        });
        ProxyConfig.Snapshot s = ProxyConfig.current();
        LOGGER.info("[ProxyVPN] Start: {}", s);

        openKey = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.proxyvpn.open",
                InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_RIGHT_SHIFT, "category.proxyvpn"));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (openKey.wasPressed()) mc.setScreen(new ProxyScreen(mc.currentScreen));
        });

        // powiadomienia w prawym dolnym rogu: w grze (HUD) i na każdym ekranie
        HudRenderCallback.EVENT.register((ctx, tick) -> {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (mc.currentScreen == null)
                Toasts.render(ctx, mc.getWindow().getScaledWidth(), mc.getWindow().getScaledHeight());
        });
        ScreenEvents.AFTER_INIT.register((mc, screen, sw, sh) -> {
            if (screen instanceof MultiplayerScreen) {
                Screens.getButtons(screen).add(ButtonWidget.builder(Text.literal("VPN"),
                        b -> mc.setScreen(new ProxyScreen(screen))).dimensions(sw - 58, 6, 52, 20).build());
            }
            ScreenEvents.afterRender(screen).register((sc, ctx, mx, my, delta) -> {
                if (sc instanceof MultiplayerScreen) {
                    ProxyConfig.Snapshot cur = ProxyConfig.current();
                    boolean on = cur.active();
                    Ui.textR(ctx, on ? "VPN: ON  " + cur.label() : "VPN: OFF", sc.width - 64, 12, on ? Ui.GREEN : Ui.GRAY);
                }
                Toasts.render(ctx, sc.width, sc.height);
            });
        });

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommandManager.literal("vpn")
                        .then(ClientCommandManager.literal("set")
                                .then(ClientCommandManager.argument("dane", StringArgumentType.greedyString())
                                        .executes(ctx -> { cmdSet(ctx.getSource(), StringArgumentType.getString(ctx, "dane")); return 1; })))
                        .then(ClientCommandManager.literal("on").executes(ctx -> { cmdOn(ctx.getSource()); return 1; }))
                        .then(ClientCommandManager.literal("off").executes(ctx -> {
                            ProxyConfig.mutate(c -> c.withEnabled(false));
                            ctx.getSource().sendFeedback(Text.literal("§eVPN wyłączony - następne połączenia będą bezpośrednie"));
                            return 1;
                        }))
                        .then(ClientCommandManager.literal("status").executes(ctx -> { cmdStatus(ctx.getSource()); return 1; }))
                        .then(ClientCommandManager.literal("test").executes(ctx -> { cmdTest(ctx.getSource(), false); return 1; }))
                        .then(ClientCommandManager.literal("ip").executes(ctx -> { cmdTest(ctx.getSource(), true); return 1; }))
                        .then(ClientCommandManager.literal("gui").executes(ctx -> {
                            MinecraftClient mc = MinecraftClient.getInstance();
                            mc.send(() -> mc.setScreen(new ProxyScreen(mc.currentScreen))); // po zamknięciu czatu
                            return 1;
                        }))
                        .executes(ctx -> { cmdStatus(ctx.getSource()); return 1; })));
    }

    private static void cmdSet(FabricClientCommandSource src, String dane) {
        String[] p = dane.trim().split("\\s+");
        try {
            Object[] hp = ProxyConfig.parseHostPort(p[0]);
            ProxyConfig.Snapshot cur = ProxyConfig.current();
            ProxyConfig.Snapshot s = new ProxyConfig.Snapshot(true, (String) hp[0], (Integer) hp[1],
                    p.length > 1 ? p[1] : "", p.length > 2 ? p[2] : "", cur.dnsViaProxy(), cur.timeoutMs());
            String err = s.validate();
            if (err != null) { src.sendFeedback(Text.literal("§c" + err + ". Użycie: /vpn set ip:port [login hasło]")); return; }
            ProxyConfig.set(s); // od tej chwili KAŻDE nowe połączenie idzie przez to proxy
            src.sendFeedback(Text.literal("§aVPN włączony: " + s.label() + (s.hasAuth() ? " (z loginem)" : "")
                    + " §7- kliknij serwer, aby połączyć przez nowe proxy"));
        } catch (IllegalArgumentException e) {
            src.sendFeedback(Text.literal("§c" + e.getMessage() + ". Użycie: /vpn set ip:port [login hasło]"));
        }
    }

    private static void cmdOn(FabricClientCommandSource src) {
        ProxyConfig.Snapshot cur = ProxyConfig.current();
        String err = cur.withEnabled(true).validate();
        if (err != null) { src.sendFeedback(Text.literal("§cNie można włączyć: " + err + ". Ustaw: /vpn set ip:port")); return; }
        ProxyConfig.set(cur.withEnabled(true));
        src.sendFeedback(Text.literal("§aVPN włączony: " + cur.label()));
    }

    private static void cmdStatus(FabricClientCommandSource src) {
        ProxyConfig.Snapshot s = ProxyConfig.current();
        src.sendFeedback(Text.literal(s.active() ? "§aVPN ON: " + s.label() + (s.hasAuth() ? " (z loginem)" : "")
                : "§7VPN OFF" + (s.host().isEmpty() ? "" : " (ustawione: " + s.label() + ")")));
    }

    private static void cmdTest(FabricClientCommandSource src, boolean ip) {
        ProxyConfig.Snapshot s = ProxyConfig.current();
        String err = s.validate();
        if (err != null) { src.sendFeedback(Text.literal("§c" + err)); return; }
        src.sendFeedback(Text.literal("§7Testuję " + s.label() + "..."));
        Thread t = new Thread(() -> {
            ProxyTester.Result r = ProxyTester.run(s, CHECK_HOST, 80, ip);
            ConnectionLog.report(s, r.ok(), "(test) " + CHECK_HOST, r.message(), r.ms());
            MinecraftClient.getInstance().execute(() -> src.sendFeedback(Text.literal((r.ok() ? "§a" : "§c") + r.message()
                    + (r.ok() ? " §7(" + r.ms() + " ms)" : ""))));
        }, "proxyvpn-test");
        t.setDaemon(true);
        t.start();
    }
}
