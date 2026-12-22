package awszqsedxzaw.cloudarchive.client;

import awszqsedxzaw.cloudarchive.storage.BarrelAllocation.Slot;
import awszqsedxzaw.cloudarchive.storage.BinaryFormat;
import awszqsedxzaw.cloudarchive.storage.BookStore;
import awszqsedxzaw.cloudarchive.storage.ContentBlockCodec;
import awszqsedxzaw.cloudarchive.storage.OnlineArchive;
import awszqsedxzaw.cloudarchive.storage.WritableBookCodec;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import net.minecraft.block.Blocks;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtIo;
import net.minecraft.network.packet.c2s.play.ClickSlotC2SPacket;
import net.minecraft.network.packet.c2s.play.CreativeInventoryActionC2SPacket;
import net.minecraft.network.packet.c2s.play.UpdateSelectedSlotC2SPacket;
import net.minecraft.screen.GenericContainerScreenHandler;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;

/** Blocking worker API backed exclusively by inbound server inventory observations. */
public final class MinecraftBookStore implements BookStore {
    private static final int STAGING_HOTBAR_SLOT = 8;
    private static final int STAGING_PLAYER_SLOT = 44;
    private static final int STAGING_CONTAINER_SLOT = 62;
    private static final long TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(20);
    private final MinecraftClient client = MinecraftClient.getInstance();
    private final ArchiveBinding binding;
    private final Path stateDirectory;
    private PlayerState saved;
    private ItemStack original = ItemStack.EMPTY;
    private ItemStack staging = ItemStack.EMPTY;
    private boolean initialized;
    private boolean closed;

    public MinecraftBookStore(ArchiveBinding binding, Path stateDirectory) throws IOException {
        this.binding = binding;
        this.stateDirectory = stateDirectory.toAbsolutePath().normalize();
        if (client.isOnThread()) {
            throw new IOException("Archive I/O must run on the archive worker thread");
        }
        Files.createDirectories(this.stateDirectory);
        onClient(() -> {
            requireConnected();
            if (!client.player.getAbilities().creativeMode || !client.player.hasPermissionLevel(2)) {
                throw new IOException("Archive transfers require creative mode and OP level 2");
            }
            return null;
        });
    }

    private void initialize() throws IOException {
        if (initialized) {
            return;
        }
        InventoryObservations.Snapshot player = synchronizePlayerInventory();
        original = player.stacks().get(STAGING_PLAYER_SLOT).copy();
        saved = onClient(() -> new PlayerState(client.world.getRegistryKey().getValue().toString(),
                client.player.getX(), client.player.getY(), client.player.getZ(),
                client.player.getYaw(), client.player.getPitch(), client.player.getInventory().selectedSlot,
                client.player.getAbilities().flying));
        Path state = stateDirectory.resolve("staging-state");
        if (Files.exists(state, LinkOption.NOFOLLOW_LINKS)) {
            recoverStaging(player);
            player = synchronizePlayerInventory();
            original = player.stacks().get(STAGING_PLAYER_SLOT).copy();
        }
        staging = original.copy();
        persistAllowed(List.of(original, ItemStack.EMPTY));
        setStaging(ItemStack.EMPTY);
        onClient(() -> {
            client.player.getInventory().selectedSlot = STAGING_HOTBAR_SLOT;
            client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(STAGING_HOTBAR_SLOT));
            client.player.getAbilities().flying = true;
            client.player.sendAbilitiesUpdate();
            return null;
        });
        initialized = true;
    }

    private InventoryObservations.Snapshot synchronizePlayerInventory() throws IOException {
        long before = onClient(() -> {
            requireConnected();
            if (!client.player.currentScreenHandler.getCursorStack().isEmpty()) {
                throw new IOException("Empty the inventory cursor before starting archive I/O");
            }
            client.player.closeHandledScreen();
            long sequence = InventoryObservations.INSTANCE.sequence();
            // Swapping a hotbar slot with itself is a no-op. A stale revision asks
            // the server to send the authoritative complete player inventory.
            int revision = client.player.playerScreenHandler.getRevision() - 1;
            client.getNetworkHandler().sendPacket(new ClickSlotC2SPacket(0, revision, STAGING_PLAYER_SLOT,
                    STAGING_HOTBAR_SLOT, SlotActionType.SWAP, ItemStack.EMPTY, new Int2ObjectOpenHashMap<>()));
            return sequence;
        });
        return await(() -> {
            InventoryObservations.Snapshot snapshot = InventoryObservations.INSTANCE.snapshot(0);
            return snapshot != null && snapshot.sequence() > before && snapshot.stacks().size() > 44
                    ? snapshot : null;
        }, "player inventory synchronization");
    }

    @Override
    public byte[] read(Slot slot) throws IOException {
        return inspect(slot.barrelId()).get(slot.slot());
    }

    @Override
    public List<byte[]> inspect(int barrelId) throws IOException {
        initialize();
        InventoryObservations.Snapshot snapshot = open(barrelId);
        List<byte[]> result = new ArrayList<>(27);
        for (int slot = 0; slot < 27; slot++) {
            result.add(decode(snapshot.stacks().get(slot)));
        }
        return java.util.Collections.unmodifiableList(result);
    }

    @Override
    public void compareAndSet(Slot slot, byte[] expected, byte[] replacement) throws IOException {
        initialize();
        if (replacement != null && replacement.length > OnlineArchive.BOOK_BYTES) {
            throw new IOException("Archive book exceeds the selected capacity");
        }
        InventoryObservations.Snapshot snapshot = open(slot.barrelId());
        ItemStack old = snapshot.stacks().get(slot.slot()).copy();
        if (!Arrays.equals(expected, decode(old))) {
            throw new IOException("Target server slot changed before writing");
        }
        if (Arrays.equals(expected, replacement)) {
            return;
        }
        ItemStack desired = replacement == null ? ItemStack.EMPTY : WritableBookCodec.encode(replacement);
        persistAllowed(List.of(original, staging, old, desired));
        setStaging(desired);
        // Refresh the container after submitting the creative item. No client
        // click prediction is used for the subsequent server-side swap.
        snapshot = open(slot.barrelId());
        if (!ItemStack.areEqual(snapshot.stacks().get(slot.slot()), old)
                || !ItemStack.areEqual(snapshot.stacks().get(STAGING_CONTAINER_SLOT), desired)) {
            throw new IOException("Target or staging slot changed before the server swap");
        }
        long before = snapshot.sequence();
        int syncId = onClient(() -> {
            requireConnected();
            GenericContainerScreenHandler handler = requireContainer();
            InventoryObservations.Snapshot current = InventoryObservations.INSTANCE.snapshot(handler.syncId);
            if (current == null || !ItemStack.areEqual(current.stacks().get(slot.slot()), old)
                    || !ItemStack.areEqual(current.stacks().get(STAGING_CONTAINER_SLOT), desired)) {
                throw new IOException("Server inventory changed immediately before writing");
            }
            client.getNetworkHandler().sendPacket(new ClickSlotC2SPacket(handler.syncId,
                    current.revision(), slot.slot(), STAGING_HOTBAR_SLOT, SlotActionType.SWAP,
                    ItemStack.EMPTY, new Int2ObjectOpenHashMap<>()));
            return handler.syncId;
        });
        await(() -> {
            if (client.player.currentScreenHandler.syncId != syncId) {
                throw new IOException("Container closed while awaiting server confirmation");
            }
            InventoryObservations.Snapshot observed = InventoryObservations.INSTANCE.snapshot(syncId);
            return observed != null && observed.sequence() > before
                    && ItemStack.areEqual(observed.stacks().get(slot.slot()), desired)
                    && ItemStack.areEqual(observed.stacks().get(STAGING_CONTAINER_SLOT), old)
                    ? observed : null;
        }, "container slot confirmation");
        staging = old;
        persistAllowed(List.of(original, staging, ItemStack.EMPTY));
        InventoryObservations.Snapshot verified = open(slot.barrelId());
        if (!ItemStack.areEqual(verified.stacks().get(slot.slot()), desired)) {
            throw new IOException("Target slot failed fresh container read-back");
        }
    }

    private InventoryObservations.Snapshot open(int barrelId) throws IOException {
        BlockPos position = binding.position(barrelId);
        reach(position);
        long before = onClient(() -> {
            requireWorld(position);
            if (!client.world.getBlockState(position).isOf(Blocks.BARREL)) {
                throw new IOException("An explicitly addressed barrel is missing");
            }
            if (client.player.isSneaking()) {
                throw new IOException("Stop sneaking before archive container access");
            }
            if (!client.player.currentScreenHandler.getCursorStack().isEmpty()) {
                throw new IOException("Unexpected cursor item, stopping archive I/O");
            }
            client.player.closeHandledScreen();
            long sequence = InventoryObservations.INSTANCE.sequence();
            if (!staging.isEmpty() && !staging.isOf(Items.WRITABLE_BOOK)) {
                throw new IOException("Staging slot is not safe for container interaction");
            }
            if (!ItemStack.areEqual(client.player.getInventory().getStack(STAGING_HOTBAR_SLOT), staging)) {
                throw new IOException("Player changed the dedicated staging slot");
            }
            if (client.player.getInventory().selectedSlot != STAGING_HOTBAR_SLOT) {
                throw new IOException("Selected hotbar slot changed during the transfer");
            }
            client.interactionManager.interactBlock(client.player, Hand.MAIN_HAND,
                    new BlockHitResult(Vec3d.ofCenter(position), Direction.UP, position, false));
            return sequence;
        });
        return await(() -> {
            requireWorld(position);
            if (!(client.player.currentScreenHandler instanceof GenericContainerScreenHandler handler)
                    || handler.getRows() != 3) {
                return null;
            }
            InventoryObservations.Snapshot snapshot = InventoryObservations.INSTANCE.snapshot(handler.syncId);
            if (snapshot == null || snapshot.sequence() <= before || snapshot.stacks().size() != 63) {
                return null;
            }
            if (!snapshot.cursor().isEmpty()) {
                throw new IOException("Server cursor is unexpectedly occupied");
            }
            return snapshot;
        }, "barrel container synchronization");
    }

    private void reach(BlockPos target) throws IOException {
        boolean nearby = onClient(() -> {
            requireConnected();
            return client.world.getRegistryKey().getValue().toString().equals(binding.dimension())
                    && client.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(target)) < 25
                    && client.world.isChunkLoaded(target);
        });
        if (nearby) {
            return;
        }
        int localZ = target.getZ() - binding.z();
        double z = localZ < 4 ? binding.z() - 1.5 : binding.z() + 9.5;
        teleport(binding.dimension(), target.getX() + 0.5, target.getY() + 0.5, z, null, null);
        await(() -> {
            requireConnected();
            if (!client.world.getRegistryKey().getValue().toString().equals(binding.dimension())
                    || !client.world.isChunkLoaded(target)) {
                return null;
            }
            if (target.getY() < client.world.getBottomY() || target.getY() >= client.world.getTopY()
                    || !client.world.getWorldBorder().contains(target)) {
                throw new IOException("Archive exceeds the current world height or border");
            }
            return client.player.getEyePos().squaredDistanceTo(Vec3d.ofCenter(target)) < 49 ? Boolean.TRUE : null;
        }, "archive dimension, chunk and reach synchronization");
    }

    private void teleport(String dimension, double x, double y, double z, Float yaw, Float pitch) throws IOException {
        onClient(() -> {
            requireConnected();
            if (net.minecraft.util.Identifier.tryParse(dimension) == null
                    || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IOException("Invalid teleport destination");
            }
            client.player.closeHandledScreen();
            String command = String.format(java.util.Locale.ROOT, "execute in %s run tp @s %.5f %.5f %.5f",
                    dimension, x, y, z);
            if (yaw != null && pitch != null) {
                command += String.format(java.util.Locale.ROOT, " %.5f %.5f", yaw, pitch);
            }
            client.getNetworkHandler().sendChatCommand(command);
            return null;
        });
        await(() -> client.world.getRegistryKey().getValue().toString().equals(dimension)
                && client.player.squaredDistanceTo(x, y, z) < 2 ? Boolean.TRUE : null, "OP teleport");
    }

    private void setStaging(ItemStack desired) throws IOException {
        if (ItemStack.areEqual(staging, desired)) {
            return;
        }
        long before = onClient(() -> {
            requireConnected();
            if (!ItemStack.areEqual(client.player.getInventory().getStack(STAGING_HOTBAR_SLOT), staging)) {
                throw new IOException("Dedicated staging slot changed unexpectedly");
            }
            long sequence = InventoryObservations.INSTANCE.sequence();
            client.getNetworkHandler().sendPacket(new CreativeInventoryActionC2SPacket(STAGING_PLAYER_SLOT, desired));
            return sequence;
        });
        await(() -> {
            InventoryObservations.Snapshot snapshot = InventoryObservations.INSTANCE.snapshot(0);
            return snapshot != null && snapshot.sequence() > before
                    && ItemStack.areEqual(snapshot.stacks().get(STAGING_PLAYER_SLOT), desired)
                    ? Boolean.TRUE : null;
        }, "creative staging slot server confirmation");
        staging = desired.copy();
    }

    private void persistAllowed(List<ItemStack> allowed) throws IOException {
        List<String> hashes = new ArrayList<>();
        for (ItemStack stack : allowed) {
            byte[] nbt = stackBytes(stack);
            String hash = ContentBlockCodec.sha256(nbt);
            if (!hashes.contains(hash)) {
                hashes.add(hash);
            }
        }
        byte[] originalBytes = stackBytes(original);
        OnlineArchive.atomicWrite(stateDirectory.resolve("staging-original"), originalBytes);
        OnlineArchive.atomicWrite(stateDirectory.resolve("staging-state"), BinaryFormat.encode(61, output -> {
            byte[] encoded = binding.encode();
            output.writeInt(encoded.length);
            output.write(encoded);
            BinaryFormat.string(output, ContentBlockCodec.sha256(originalBytes));
            BinaryFormat.string(output, saved.dimension);
            output.writeDouble(saved.x);
            output.writeDouble(saved.y);
            output.writeDouble(saved.z);
            output.writeFloat(saved.yaw);
            output.writeFloat(saved.pitch);
            output.writeInt(saved.selectedSlot);
            output.writeBoolean(saved.flying);
            output.writeInt(hashes.size());
            for (String hash : hashes) {
                BinaryFormat.string(output, hash);
            }
        }));
    }

    private void recoverStaging(InventoryObservations.Snapshot snapshot) throws IOException {
        Recovery recovery = BinaryFormat.decode(Files.readAllBytes(stateDirectory.resolve("staging-state")), 61,
                input -> {
                    byte[] encoded = input.readNBytes(BinaryFormat.count(input, 16 * 1024));
                    ArchiveBinding storedBinding = ArchiveBinding.decode(encoded);
                    if (!binding.equals(storedBinding)) {
                        throw new IOException("Staging recovery belongs to another server binding");
                    }
                    String originalHash = BinaryFormat.string(input);
                    PlayerState state = new PlayerState(BinaryFormat.string(input), input.readDouble(),
                            input.readDouble(), input.readDouble(), input.readFloat(), input.readFloat(),
                            input.readInt(), input.readBoolean());
                    int count = input.readInt();
                    if (count < 1 || count > 8) {
                        throw new IOException("Invalid staging recovery candidates");
                    }
                    List<String> allowed = new ArrayList<>();
                    for (int i = 0; i < count; i++) {
                        allowed.add(BinaryFormat.string(input));
                    }
                    return new Recovery(originalHash, state, List.copyOf(allowed));
                });
        byte[] bytes = Files.readAllBytes(stateDirectory.resolve("staging-original"));
        if (!recovery.originalHash.equals(ContentBlockCodec.sha256(bytes))) {
            throw new IOException("Original player staging item backup failed integrity verification");
        }
        ItemStack actual = snapshot.stacks().get(STAGING_PLAYER_SLOT).copy();
        if (!recovery.allowed.contains(ContentBlockCodec.sha256(stackBytes(actual)))) {
            throw new IOException("Staging slot contains an unknown item, preserving it and the recovery record");
        }
        original = ItemStack.fromNbt(NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes))));
        staging = actual;
        saved = recovery.saved;
        setStaging(original);
        Files.delete(stateDirectory.resolve("staging-state"));
        Files.delete(stateDirectory.resolve("staging-original"));
    }

    private static byte[] stackBytes(ItemStack stack) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        NbtIo.write(stack.writeNbt(new NbtCompound()), new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    private static byte[] decode(ItemStack stack) throws IOException {
        if (stack.isEmpty()) {
            return null;
        }
        if (stack.getCount() != 1 || !stack.isOf(Items.WRITABLE_BOOK) || stack.getNbt() == null
                || !stack.getNbt().getKeys().equals(Set.of("pages"))) {
            throw new IOException("A barrel contains an unknown or modified item, preserving the barrel");
        }
        return WritableBookCodec.decode(stack, OnlineArchive.BOOK_BYTES);
    }

    private GenericContainerScreenHandler requireContainer() throws IOException {
        if (!(client.player.currentScreenHandler instanceof GenericContainerScreenHandler handler)
                || handler.getRows() != 3) {
            throw new IOException("The expected barrel container is no longer open");
        }
        return handler;
    }

    private void requireConnected() throws IOException {
        binding.requireServer(client);
        if (client.getNetworkHandler() == null || client.interactionManager == null
                || !client.player.getAbilities().creativeMode) {
            throw new IOException("Archive connection or creative mode was lost");
        }
    }

    private void requireWorld(BlockPos position) throws IOException {
        requireConnected();
        if (!client.world.getRegistryKey().getValue().toString().equals(binding.dimension())
                || !client.world.isChunkLoaded(position) || !client.world.getWorldBorder().contains(position)
                || position.getY() < client.world.getBottomY() || position.getY() >= client.world.getTopY()) {
            throw new IOException("Bound archive dimension, chunk or block position is unavailable");
        }
    }

    private <T> T onClient(Callable<T> action) throws IOException {
        CompletableFuture<T> future = new CompletableFuture<>();
        client.execute(() -> {
            if (future.isCancelled()) {
                return;
            }
            try {
                future.complete(action.call());
            } catch (Exception exception) {
                future.completeExceptionally(exception);
            }
        });
        try {
            return future.get(25, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            future.cancel(false);
            Thread.currentThread().interrupt();
            throw new IOException("Archive worker was interrupted", exception);
        } catch (TimeoutException exception) {
            future.cancel(false);
            throw new IOException("Minecraft client thread did not respond", exception);
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IOException("Minecraft archive interaction failed", exception.getCause());
        }
    }

    private <T> T await(Callable<T> condition, String label) throws IOException {
        long deadline = System.nanoTime() + TIMEOUT_NANOS;
        while (System.nanoTime() < deadline) {
            T result = onClient(() -> {
                requireConnected();
                return condition.call();
            });
            if (result != null) {
                return result;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IOException("Archive transfer paused while awaiting " + label, exception);
            }
        }
        throw new IOException("Timed out waiting for " + label + ", task remains recoverable");
    }

    @Override
    public void close() throws IOException {
        if (closed || saved == null) {
            return;
        }
        closed = true;
        InventoryObservations.Snapshot snapshot = synchronizePlayerInventory();
        if (Files.exists(stateDirectory.resolve("staging-state"))) {
            recoverStaging(snapshot);
        }
        teleport(saved.dimension, saved.x, saved.y, saved.z, saved.yaw, saved.pitch);
        onClient(() -> {
            client.player.getInventory().selectedSlot = saved.selectedSlot;
            client.getNetworkHandler().sendPacket(new UpdateSelectedSlotC2SPacket(saved.selectedSlot));
            client.player.getAbilities().flying = saved.flying;
            client.player.sendAbilitiesUpdate();
            return null;
        });
    }

    private record PlayerState(String dimension, double x, double y, double z, float yaw, float pitch,
                               int selectedSlot, boolean flying) {
    }

    private record Recovery(String originalHash, PlayerState saved, List<String> allowed) {
    }

}
