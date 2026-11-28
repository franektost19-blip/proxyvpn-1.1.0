package pl.proxyvpn.mixin;

import io.netty.channel.ChannelPipeline;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.NetworkSide;
import net.minecraft.network.handler.PacketSizeLogger;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import pl.proxyvpn.ProxyInstaller;

/**
 * ClientConnection.connect() (używane przy wejściu na serwer ORAZ przy pingowaniu listy serwerów)
 * woła addHandlers() dla każdego nowego kanału. Wstrzykujemy się na początku tej metody.
 */
@Mixin(ClientConnection.class)
public class ClientConnectionMixin {

    @Inject(method = "addHandlers", at = @At("HEAD"))
    private static void proxyvpn$addProxy(ChannelPipeline pipeline, NetworkSide side, boolean local,
                                          @Nullable PacketSizeLogger packetSizeLogger, CallbackInfo ci) {
        if (local || side != NetworkSide.CLIENTBOUND) return; // pomijamy singleplayer (LocalChannel) i stronę serwera
        ProxyInstaller.install(pipeline);
    }
}
