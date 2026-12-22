package awszqsedxzaw.cloudarchive.mixin;

import awszqsedxzaw.cloudarchive.client.InventoryObservations;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.network.packet.s2c.play.InventoryS2CPacket;
import net.minecraft.network.packet.s2c.play.ScreenHandlerSlotUpdateS2CPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetworkHandler.class)
public abstract class ClientPlayNetworkHandlerMixin {
    @Inject(method = "onInventory", at = @At("TAIL"))
    private void cloudarchive$inventory(InventoryS2CPacket packet, CallbackInfo callback) {
        InventoryObservations.INSTANCE.inventory(packet);
    }

    @Inject(method = "onScreenHandlerSlotUpdate", at = @At("TAIL"))
    private void cloudarchive$slot(ScreenHandlerSlotUpdateS2CPacket packet, CallbackInfo callback) {
        InventoryObservations.INSTANCE.slot(packet);
    }
}
