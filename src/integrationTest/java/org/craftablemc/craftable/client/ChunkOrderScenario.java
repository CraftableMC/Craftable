package org.craftablemc.craftable.client;

import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.network.FurnaceProgressPayload.Mode;
import org.craftablemc.craftable.workstation.FurnaceWorkstation;

/** 玩家离开远处的炉子后，在出生点另开一单。只移动玩家，不改区块票，也不模拟订单状态。
 * Leave a distant furnace, then start another order at spawn. Move the player without manipulating chunk tickets or order state. */
final class ChunkOrderScenario {
    private enum Phase { TRAVEL, START_A, LEAVE, START_B, RUN_B, FINISH_B, IN_NETHER, RESUME_A, FINISH_A }
    private static final BlockPos A = new BlockPos(1027, -60, 1), B = new BlockPos(3, -60, 1);
    private Phase phase = Phase.TRAVEL;
    private UUID first;
    private int beforeLeaving, paused;
    private Boolean saved;

    String waitingFor() { return phase + " progress=" + FurnaceProgressOverlay.current() + " paused=" + paused; }

    boolean tick(Minecraft mc) {
        var server = mc.getSingleplayerServer();
        var owner = mc.player.getUUID();
        var inventory = mc.player.getInventory();
        var progress = FurnaceProgressOverlay.current();
        switch (phase) {
            case TRAVEL -> {
                server.submit(() -> {
                    var compression = TimedOrderFixture.compressionSetting();
                    saved = compression.getRaw();
                    compression.set(false);
                    var player = server.getPlayerList().getPlayer(owner);
                    player.getInventory().clearContent();
                    player.getInventory().setItem(0, new ItemStack(Items.RAW_IRON));
                    player.getInventory().setItem(1, new ItemStack(Items.COAL, 2));
                    player.getInventory().setItem(2, new ItemStack(Items.COBBLESTONE));
                    player.containerMenu.broadcastChanges();
                    player.teleportTo(1024.5, -60, 0.5);
                }).join();
                phase = Phase.START_A;
            }
            case START_A -> {
                if (mc.player.getX() < 1024 || inventory.countItem(Items.COAL) != 2 || !place(mc, A)) return false;
                TimedOrderFixture.start(ResourceLocation.withDefaultNamespace("iron_ingot_from_smelting_raw_iron"));
                phase = Phase.LEAVE;
            }
            case LEAVE -> {
                if (progress == null || progress.mode() != Mode.RUNNING || progress.elapsed() < 5) return false;
                first = progress.id();
                beforeLeaving = progress.elapsed();
                server.submit(() -> server.getPlayerList().getPlayer(owner).teleportTo(0.5, -60, 0.5)).join();
                phase = Phase.START_B;
            }
            case START_B -> {
                if (mc.player.getX() > 1 || progress == null || progress.mode() != Mode.UNLOADED
                        || server.submit(() -> FurnaceWorkstation.ticking(server.overworld(), A)).join() || !place(mc, B)) return false;
                require(progress.id().equals(first) && progress.elapsed() >= beforeLeaving, "Distant order reset on departure");
                paused = progress.elapsed();
                TimedOrderFixture.start(TimedOrderFixture.stoneRecipe(mc));
                phase = Phase.RUN_B;
            }
            case RUN_B -> {
                if (progress == null || progress.mode() != Mode.RUNNING) return false;
                require(!first.equals(progress.id()) && progress.target() == Items.STONE, "Distant order migrated to B");
                phase = Phase.FINISH_B;
            }
            case FINISH_B -> {
                if (inventory.countItem(Items.STONE) != 1 || progress == null || !progress.id().equals(first)) return false;
                require(progress.mode() == Mode.UNLOADED && progress.elapsed() == paused && inventory.countItem(Items.IRON_INGOT) == 0,
                        "B advanced or delivered the unloaded order");
                server.submit(() -> {
                    server.overworld().setBlockAndUpdate(B, Blocks.AIR.defaultBlockState());
                    server.getPlayerList().getPlayer(owner).teleportTo(server.getLevel(Level.NETHER), 0.5, 128, 0.5, 0, 0);
                }).join();
                phase = Phase.IN_NETHER;
            }
            case IN_NETHER -> {
                // 暂停单的进度不会变，换维度后仍须收到新上下文中的列表。
                // Elapsed time is unchanged. The new dimension must still get its own snapshot.
                if (mc.level.dimension() != Level.NETHER || mc.screen != null || progress == null) return false;
                require(progress.id().equals(first) && progress.mode() == Mode.UNLOADED && progress.elapsed() == paused,
                        "Changing dimension lost or advanced the original order");
                server.submit(() -> server.getPlayerList().getPlayer(owner)
                        .teleportTo(server.overworld(), 1024.5, -60, 0.5, 0, 0)).join();
                phase = Phase.RESUME_A;
            }
            case RESUME_A -> {
                if (progress == null || progress.mode() != Mode.RUNNING) return false;
                require(first.equals(progress.id()) && progress.elapsed() >= paused && progress.elapsed() < progress.total(),
                        "A reset or caught up while unloaded");
                phase = Phase.FINISH_A;
            }
            case FINISH_A -> {
                if (progress != null || inventory.countItem(Items.IRON_INGOT) != 1) return false;
                require(inventory.countItem(Items.STONE) == 1 && inventory.countItem(Items.COAL) == 0
                                && inventory.countItem(Items.RAW_IRON) == 0 && inventory.countItem(Items.COBBLESTONE) == 0,
                        "Distant orders lost delivery or returned paid items");
                close(mc);
                Craftable.LOGGER.warn("CHUNK_ORDERS PASS leaving={} unloaded={} B=stone nether=paused A=iron", beforeLeaving, paused);
                return true;
            }
        }
        return false;
    }

    // 等玩家周围的区块自然进入运行状态后再放炉。轮询时只查是否可用。
    // Place the furnace only after the player's chunk starts ticking naturally. Polls never load it.
    private static boolean place(Minecraft mc, BlockPos pos) {
        var server = mc.getSingleplayerServer();
        return server.submit(() -> {
            var level = server.overworld();
            var chunk = new ChunkPos(pos);
            if (level.getChunkSource().getChunkNow(chunk.x, chunk.z) == null || !level.shouldTickBlocksAt(pos)
                    || !level.areEntitiesLoaded(chunk.toLong())) return false;
            level.setBlockAndUpdate(pos, Blocks.FURNACE.defaultBlockState());
            return FurnaceWorkstation.ticking(level, pos);
        }).join();
    }

    void close(Minecraft mc) {
        if (saved == null) return;
        var server = mc.getSingleplayerServer();
        server.submit(() -> TimedOrderFixture.compressionSetting().set(saved)).join();
        saved = null;
    }

    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
