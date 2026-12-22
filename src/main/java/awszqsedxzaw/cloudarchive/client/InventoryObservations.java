package awszqsedxzaw.cloudarchive.client;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.s2c.play.InventoryS2CPacket;
import net.minecraft.network.packet.s2c.play.ScreenHandlerSlotUpdateS2CPacket;

/** Updated only by inbound packets on the Minecraft client thread. */
public final class InventoryObservations {
    public static final InventoryObservations INSTANCE = new InventoryObservations();
    private final Map<Integer, Snapshot> inventories = new HashMap<>();
    private long sequence;

    private InventoryObservations() {
    }

    public void inventory(InventoryS2CPacket packet) {
        if (packet.getSyncId() != 0) {
            inventories.keySet().removeIf(id -> id != 0 && id != packet.getSyncId());
        }
        inventories.put(packet.getSyncId(), new Snapshot(++sequence, packet.getRevision(),
                packet.getContents().stream().map(ItemStack::copy).toList(), packet.getCursorStack().copy()));
    }

    public void slot(ScreenHandlerSlotUpdateS2CPacket packet) {
        sequence++;
        if (packet.getSyncId() == -2 && packet.getSlot() >= 0 && packet.getSlot() <= 8) {
            update(0, packet.getSlot() + 36, packet.getRevision(), packet.getItemStack());
        }
        update(packet.getSyncId(), packet.getSlot(), packet.getRevision(), packet.getItemStack());
    }

    private void update(int syncId, int slot, int revision, ItemStack stack) {
        Snapshot previous = inventories.get(syncId);
        if (previous != null && slot >= 0 && slot < previous.stacks.size()) {
            List<ItemStack> updated = new ArrayList<>(previous.stacks);
            updated.set(slot, stack.copy());
            inventories.put(syncId, new Snapshot(sequence, revision, updated, previous.cursor));
        }
    }

    public long sequence() {
        return sequence;
    }

    public Snapshot snapshot(int syncId) {
        return inventories.get(syncId);
    }

    public void clear() {
        inventories.clear();
        sequence++;
    }

    public record Snapshot(long sequence, int revision, List<ItemStack> stacks, ItemStack cursor) {
    }
}
