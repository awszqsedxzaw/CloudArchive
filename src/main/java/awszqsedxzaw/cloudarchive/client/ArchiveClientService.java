package awszqsedxzaw.cloudarchive.client;

import awszqsedxzaw.cloudarchive.CloudArchiveMod;
import awszqsedxzaw.cloudarchive.storage.OnlineArchive;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

/** Command/API access to the backend until the file manager is implemented. */
public final class ArchiveClientService {
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "cloudarchive-transfer");
        thread.setDaemon(true);
        return thread;
    });
    private static final AtomicBoolean BUSY = new AtomicBoolean();
    private static final Path CONFIG = FabricLoader.getInstance().getConfigDir().resolve("cloudarchive");

    private ArchiveClientService() {
    }

    public static void register() {
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> InventoryObservations.INSTANCE.clear());
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> InventoryObservations.INSTANCE.clear());
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
                ClientCommandManager.literal("cloudarchive")
                        .executes(context -> {
                            message("Commands: bind, init, ls, mkdir, rename, move, delete, plan, upload, mirror, "
                                    + "download, verify, include, tasks, resume, cancel, reclaim");
                            return 1;
                        })
                        .then(ClientCommandManager.argument("arguments", StringArgumentType.greedyString())
                                .executes(context -> execute(StringArgumentType.getString(context, "arguments"))))));
    }

    private static int execute(String input) {
        List<String> arguments = new ArrayList<>();
        try {
            StringReader reader = new StringReader(input);
            while (reader.canRead()) {
                reader.skipWhitespace();
                if (reader.canRead()) {
                    int before = reader.getCursor();
                    arguments.add(reader.readString());
                    if (reader.getCursor() == before) {
                        throw new IOException("Quote paths containing spaces or drive letters, and use forward slashes");
                    }
                }
            }
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException | IOException exception) {
            message(exception.getMessage());
            return 0;
        }
        if (arguments.isEmpty()) {
            return 0;
        }
        if (!BUSY.compareAndSet(false, true)) {
            message("An archive task is already running");
            return 0;
        }
        // Capture binding on the client thread. A later server change cannot
        // redirect this queued worker operation to a different world.
        ArchiveBinding binding;
        try {
            Files.createDirectories(CONFIG);
            if (arguments.get(0).equals("bind")) {
                requireCount(arguments, 4);
                Path recovery = CONFIG.resolve("player-state").resolve("staging-state");
                if (Files.exists(recovery)) {
                    throw new IOException("Restore the pending staging slot with the current binding before rebinding");
                }
                BlockPos origin = new BlockPos(Integer.parseInt(arguments.get(1)),
                        Integer.parseInt(arguments.get(2)), Integer.parseInt(arguments.get(3)));
                binding = ArchiveBinding.atPlayer(MinecraftClient.getInstance(), origin);
                binding.position(0);
                OnlineArchive.atomicWrite(CONFIG.resolve("binding"), binding.encode());
                message("Archive origin bound at " + origin.toShortString() + " in " + binding.dimension());
                BUSY.set(false);
                return 1;
            }
            binding = ArchiveBinding.decode(Files.readAllBytes(CONFIG.resolve("binding")));
            binding.requireServer(MinecraftClient.getInstance());
        } catch (IOException | IllegalArgumentException exception) {
            BUSY.set(false);
            message("Archive command failed. " + exception.getMessage());
            return 0;
        }
        message("Archive task started");
        WORKER.execute(() -> {
            try (MinecraftBookStore store = new MinecraftBookStore(binding, CONFIG.resolve("player-state"))) {
                String bindingKey = awszqsedxzaw.cloudarchive.storage.ContentBlockCodec.sha256(binding.encode());
                OnlineArchive archive = new OnlineArchive(store, CONFIG.resolve("tasks").resolve(bindingKey));
                if (!arguments.get(0).equals("init")) {
                    archive.mount();
                }
                run(archive, arguments);
            } catch (Exception exception) {
                CloudArchiveMod.LOGGER.warn("Archive operation paused or failed", exception);
                message("Archive task stopped. " + exception.getMessage()
                        + ". Pending tasks and player recovery data are retained.");
            } finally {
                BUSY.set(false);
            }
        });
        return 1;
    }

    private static void run(OnlineArchive archive, List<String> args) throws IOException {
        switch (args.get(0)) {
            case "init" -> {
                requireCount(args, 2);
                archive.initialize(Integer.parseInt(args.get(1)));
            }
            case "ls" -> {
                if (args.size() > 2) {
                    throw new IOException("Usage /cloudarchive ls [remote-path]");
                }
                for (OnlineArchive.Node node : archive.list(args.size() == 1 ? "" : args.get(1))) {
                    message((node.directory() ? "[directory] " : "[file] ") + node.name()
                            + (node.directory() ? "" : " (" + node.size() + " bytes)"));
                }
            }
            case "mkdir" -> {
                requireCount(args, 2);
                archive.mkdir(args.get(1));
            }
            case "rename" -> {
                requireCount(args, 3);
                archive.rename(args.get(1), args.get(2));
            }
            case "move" -> {
                requireCount(args, 3);
                archive.move(args.get(1), args.get(2));
            }
            case "delete" -> {
                requireCount(args, 2);
                archive.delete(args.get(1));
            }
            case "include" -> {
                requireCount(args, 2);
                archive.includeBarrels(Integer.parseInt(args.get(1)));
            }
            case "plan" -> {
                requireCount(args, 3);
                OnlineArchive.UploadPlan plan = archive.planUpload(Path.of(args.get(1)), args.get(2), true);
                message("Mirror plan adds " + plan.added() + ", replaces " + plan.replaced()
                        + ", deletes " + plan.deleted() + " entries");
                message("Mirror confirmation " + plan.confirmation());
            }
            case "upload", "mirror" -> {
                boolean mirror = args.get(0).equals("mirror");
                requireCount(args, mirror ? 4 : 3);
                OnlineArchive.UploadPlan plan = archive.planUpload(Path.of(args.get(1)), args.get(2), mirror);
                UUID id = archive.upload(plan, mirror ? args.get(3) : null);
                message("Published task " + id);
            }
            case "download" -> {
                requireCount(args, 3);
                archive.download(args.get(1), Path.of(args.get(2)));
            }
            case "verify" -> {
                requireCount(args, 2);
                archive.verify(args.get(1));
            }
            case "tasks" -> {
                requireCount(args, 1);
                for (UUID id : archive.pendingTasks()) {
                    message("Pending task " + id);
                }
            }
            case "resume" -> {
                requireCount(args, 2);
                archive.resume(UUID.fromString(args.get(1)));
            }
            case "cancel" -> {
                requireCount(args, 2);
                archive.cancel(UUID.fromString(args.get(1)));
            }
            case "reclaim" -> {
                requireCount(args, 1);
                message("Reclaimed " + archive.reclaim() + " unreferenced books");
            }
            default -> throw new IOException("Unknown archive command");
        }
    }

    private static void requireCount(List<String> arguments, int count) throws IOException {
        if (arguments.size() != count) {
            throw new IOException("Wrong argument count for " + arguments.get(0));
        }
    }

    private static void message(String text) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            if (client.player != null) {
                client.player.sendMessage(Text.literal("[CloudArchive] " + text), false);
            }
        });
    }
}
