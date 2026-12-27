package org.craftablemc.craftable.recipe;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.craftablemc.craftable.Craftable;

/** 专服独立核对实际扣料和交付。重连后改用竹子，让跨连接复用旧库存必定暴露。
 * Check the actual debit and delivery server-side. Switching to bamboo on reconnect exposes stale inventory. */
@EventBusSubscriber(modid = Craftable.MOD_ID, value = Dist.DEDICATED_SERVER)
public final class RemoteServerSmoke {
    private static final String RUN = System.getProperty("craftable.remoteRun", "");
    private static final BlockPos CHEST = new BlockPos(1, -60, 1);
    private static long started;
    private static int visits;
    private static Object generation;
    private static boolean stopped;
    private static boolean suppliedFurnace;
    private static final BlockPos PAUSED = CHEST.west(2);
    private static net.neoforged.neoforge.common.ModConfigSpec.BooleanValue compression;
    private static boolean originalCompression;

    @SubscribeEvent public static void tick(ServerTickEvent.Post event) {
        if (RUN.isEmpty() || stopped) return;
        var server = event.getServer();
        if (started == 0) {
            if (!"127.0.0.1".equals(server.getLocalIp())) {
                fail(server, new AssertionError("Expected isolated loopback server"));
                return;
            }
            // 首位玩家进服前只读观察已发布的索引。构造目录会触发兜底建库，掩盖启动或首次查询的问题。
            // Observe the published index before anyone joins. A catalog constructor could mask a lazy rebuild.
            try {
                var indexes = CraftingRecipes.class.getDeclaredField("INDEXES");
                indexes.setAccessible(true);
                generation = ((java.util.Map<?, ?>) indexes.get(null)).get(server);
                if (!CraftingRecipes.isCurrentGeneration(server, generation))
                    throw new AssertionError("Server startup did not publish its recipe index");
            } catch (ReflectiveOperationException | RuntimeException | AssertionError failure) {
                fail(server, failure);
                return;
            }
            started = System.nanoTime();
            Craftable.LOGGER.warn("REMOTE_SERVER READY run={}", RUN);
        }
        // 首次两次 C 的实际扣料核对后再备铁矿。让订单暂停，检查重连时能否收到同一份进度。
        // Fund a timed order only after both stick debits. Pause it so reconnect must reproduce its progress exactly.
        if (visits == 0 && server.getPlayerCount() == 1) {
            var player = server.getPlayerList().getPlayers().getFirst();
            if (player.getInventory().countItem(Items.STICK) == 8) try {
                var level = player.serverLevel();
                var chest = (ChestBlockEntity) level.getBlockEntity(CHEST);
                if (compression == null) {
                    if (!chest.isEmpty()) throw new AssertionError("Stick crafting left chest inputs");
                    var spec = org.craftablemc.craftable.config.CraftableServerConfig.SPEC;
                    compression = org.craftablemc.craftable.config.ConfigSettings.values(spec).stream()
                            .filter(value -> value.getPath().getLast().equals("timeCompression"))
                            .map(net.neoforged.neoforge.common.ModConfigSpec.BooleanValue.class::cast).findFirst().orElseThrow();
                    originalCompression = compression.getRaw();
                    compression.set(false);
                    level.setBlockAndUpdate(PAUSED, Blocks.FURNACE.defaultBlockState());
                    chest.setItem(0, new ItemStack(Items.RAW_IRON));
                    chest.setItem(1, new ItemStack(Items.COAL));
                } else if (chest.isEmpty()) {
                    var station = (net.minecraft.world.level.block.entity.FurnaceBlockEntity) level.getBlockEntity(PAUSED);
                    if (station.isEmpty()) station.setItem(0, new ItemStack(Items.DIRT));
                }
            } catch (Throwable failure) { fail(server, failure); return; }
        }
        if (visits == 1 && !suppliedFurnace && server.getPlayerCount() == 1) {
            var player = server.getPlayerList().getPlayers().getFirst();
            // 原木棍检验必须先完成，否则新木板会改变竹子路线的对照条件。
            // Supply the competing plank only after the bamboo debit, keeping the original stick comparison intact.
            if (player.getInventory().countItem(Items.STICK) == 9) {
                try {
                    var level = player.serverLevel();
                    var chest = (ChestBlockEntity) level.getBlockEntity(CHEST);
                    if (!chest.isEmpty() || player.getInventory().countItem(Items.OAK_PLANKS) != 0)
                        throw new AssertionError("Bamboo request did not settle before adding smelting inputs");
                    level.setBlockAndUpdate(CHEST.east(2), Blocks.FURNACE.defaultBlockState());
                    chest.setItem(0, new ItemStack(Items.COBBLESTONE));
                    chest.setItem(1, new ItemStack(Items.COAL));
                    if (!player.getInventory().add(new ItemStack(Items.OAK_PLANKS)))
                        throw new AssertionError("Could not add the competing fuel");
                    player.containerMenu.broadcastChanges();
                    suppliedFurnace = true;
                    Craftable.LOGGER.warn("REMOTE_SERVER smelt supplied chest=cobblestone+coal player=9sticks+plank");
                } catch (Throwable failure) {
                    fail(server, failure);
                    return;
                }
            }
        }
        if (visits == 2) {
            stopped = true;
            Craftable.LOGGER.warn("REMOTE_SERVER PASS run={}", RUN);
            server.halt(false);
        } else if (System.nanoTime() - started > 150_000_000_000L) {
            fail(server, new AssertionError("Timeout after " + visits + " visits"));
        }
    }

    @SubscribeEvent public static void joined(PlayerEvent.PlayerLoggedInEvent event) {
        if (RUN.isEmpty() || stopped || !(event.getEntity() instanceof ServerPlayer player)) return;
        var server = player.getServer();
        try {
            if (started == 0 || server.getPlayerCount() != 1 || visits > 1)
                throw new AssertionError("Unexpected test connection");
            if (!CraftingRecipes.isCurrentGeneration(server, generation))
                throw new AssertionError("Login replaced the startup catalog on visit " + (visits + 1));
            var level = player.serverLevel();
            player.teleportTo(0.5, -60, 0.5);
            level.setBlockAndUpdate(CHEST, Blocks.CHEST.defaultBlockState());
            // 竹块需要 3×3。让木板路线确定缺竹子，避免缺工作台先挡住这条对照路线。
            // Bamboo blocks need 3×3. Isolate the material shortage on the plank route from a missing table.
            if (visits == 1) level.setBlockAndUpdate(CHEST.east(), Blocks.CRAFTING_TABLE.defaultBlockState());
            var chest = (ChestBlockEntity) level.getBlockEntity(CHEST);
            if (!chest.isEmpty() || player.getInventory().countItem(Items.STICK) != (visits == 0 ? 0 : 8))
                throw new AssertionError("Unexpected initial inventory or persisted debit");
            chest.setItem(0, visits == 0 ? new ItemStack(Items.OAK_PLANKS, 4) : new ItemStack(Items.BAMBOO, 2));
            Craftable.LOGGER.warn("REMOTE_SERVER joined visit={} chest={}", visits + 1, chest.getItem(0));
        } catch (Throwable failure) {
            fail(server, failure);
        }
    }

    @SubscribeEvent public static void left(PlayerEvent.PlayerLoggedOutEvent event) {
        if (RUN.isEmpty() || stopped || !(event.getEntity() instanceof ServerPlayer player)) return;
        try {
            var chest = (ChestBlockEntity) player.serverLevel().getBlockEntity(CHEST);
            int sticks = player.getInventory().countItem(Items.STICK);
            if (!chest.isEmpty() || sticks != (visits == 0 ? 8 : 9))
                throw new AssertionError("Wrong settlement: chest=" + chest.getItem(0) + ", sticks=" + sticks);
            if (visits == 0) {
                if (compression == null || player.getInventory().countItem(Items.IRON_INGOT) != 0)
                    throw new AssertionError("Timed order was not paused before disconnect");
                compression.set(originalCompression);
            }
            if (visits == 1) {
                var inventory = player.getInventory();
                if (!suppliedFurnace || inventory.countItem(Items.STONE) != 1 || inventory.countItem(Items.OAK_PLANKS) != 1
                        || inventory.countItem(Items.COAL) != 0 || inventory.countItem(Items.COBBLESTONE) != 0)
                    throw new AssertionError("Remote smelt did not spend the exact chest inputs or keep the alternative fuel");
                Craftable.LOGGER.warn("REMOTE_SERVER smelt settled chest=empty coal=0 cobblestone=0 stone=1 planks=1 sticks=9");
            }
            if (!CraftingRecipes.isCurrentGeneration(player.getServer(), generation))
                throw new AssertionError("A query replaced the startup catalog on visit " + (visits + 1));
            var catalog = new CraftingRecipes(player, false);
            visits++;
            Craftable.LOGGER.warn("REMOTE_SERVER settled visit={} chest=empty sticks={} startupIndexReused=true {}", visits, sticks, catalog.knowledgeStats());
        } catch (Throwable failure) {
            fail(player.getServer(), failure);
        }
    }

    private static void fail(MinecraftServer server, Throwable failure) {
        stopped = true;
        Craftable.LOGGER.error("REMOTE_SERVER FAIL run=" + RUN + " visits=" + visits, failure);
        server.halt(false);
    }
}
