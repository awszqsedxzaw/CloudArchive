package awszqsedxzaw.cloudarchive.client;

import awszqsedxzaw.cloudarchive.storage.BarrelAddressing;
import awszqsedxzaw.cloudarchive.storage.BinaryFormat;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;

public record ArchiveBinding(String server, UUID player, String dimension, int x, int y, int z) {
    public static ArchiveBinding atPlayer(MinecraftClient client, BlockPos origin) throws IOException {
        if (client.player == null || client.world == null) {
            throw new IOException("Join a world before binding an archive");
        }
        return new ArchiveBinding(serverIdentity(client), client.player.getUuid(),
                client.world.getRegistryKey().getValue().toString(), origin.getX(), origin.getY(), origin.getZ());
    }

    public void requireServer(MinecraftClient client) throws IOException {
        if (client.player == null || client.world == null || !server.equals(serverIdentity(client))
                || !player.equals(client.player.getUuid())) {
            throw new IOException("The bound server or player is not connected");
        }
    }

    public BlockPos position(long barrelId) throws IOException {
        try {
            BarrelAddressing.Position local = BarrelAddressing.position(barrelId);
            int worldX = Math.addExact(x, local.x());
            int worldY = Math.addExact(y, local.y());
            int worldZ = Math.addExact(z, local.z());
            if (Math.abs((long) worldX) >= 29_999_984 || Math.abs((long) worldZ) >= 29_999_984) {
                throw new IOException("Archive position exceeds the Minecraft world boundary");
            }
            return new BlockPos(worldX, worldY, worldZ);
        } catch (ArithmeticException | IllegalArgumentException exception) {
            throw new IOException("Archive position overflow", exception);
        }
    }

    public byte[] encode() throws IOException {
        return BinaryFormat.encode(60, output -> {
            BinaryFormat.string(output, server);
            BinaryFormat.uuid(output, player);
            BinaryFormat.string(output, dimension);
            output.writeInt(x);
            output.writeInt(y);
            output.writeInt(z);
        });
    }

    public static ArchiveBinding decode(byte[] bytes) throws IOException {
        return BinaryFormat.decode(bytes, 60, input -> new ArchiveBinding(BinaryFormat.string(input),
                BinaryFormat.uuid(input), BinaryFormat.string(input), input.readInt(), input.readInt(), input.readInt()));
    }

    private static String serverIdentity(MinecraftClient client) throws IOException {
        if (client.getServer() != null) {
            Path root = client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
            return "local/" + root;
        }
        if (client.getCurrentServerEntry() != null) {
            return "remote/" + client.getCurrentServerEntry().address.toLowerCase(java.util.Locale.ROOT);
        }
        throw new IOException("Could not identify the connected server");
    }
}
