package org.craftablemc.craftable.client;

import java.util.List;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.menu.AmbientInventoryScreen;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.craftablemc.craftable.network.FurnaceProgressPayload;
import org.craftablemc.craftable.network.FurnaceProgressPayload.Mode;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 手动占住已开工的第一台炉。第二单应在另一台先完成，三个菜单按同一订单 ID 切换。
 * Manually block the first working furnace. A separate furnace must finish first, with stable selection across menus. */
final class ParallelOrderScenario {
    private enum Phase { SETUP, OPEN, PAUSE, PREVIEW_SECOND, START_SECOND, BOTH, INVENTORY, AMBIENT, TABLE, SECOND_DONE, BOTH_DONE }
    private static final BlockPos A = new BlockPos(3, -60, 1), B = A.east(), TABLE = new BlockPos(2, -60, 0);
    private Phase phase = Phase.SETUP;
    private int age, frames, paused;
    private boolean pointed;
    private UUID first, second;
    private ModConfigSpec.ConfigValue<Boolean> compression;
    private Boolean saved;

    void rendered() { frames++; }
    String waitingFor() { return phase + " age=" + age + " progress=" + FurnaceProgressOverlay.current()
            + " station=" + ClientBrowsePlanner.stationStatus(WorkstationCapability.FURNACE); }
    private void next(Phase value) { phase = value; age = frames = 0; }

    boolean tick(Minecraft mc) throws Exception {
        age++;
        var progress = FurnaceProgressOverlay.current();
        var server = mc.getSingleplayerServer();
        var owner = mc.player.getUUID();
        var inventory = mc.player.getInventory();
        switch (phase) {
            case SETUP -> {
                mc.player.closeContainer();
                compression = TimedOrderFixture.compressionSetting();
                server.submit(() -> {
                    saved = compression.getRaw();
                    compression.set(false);
                    var player = server.getPlayerList().getPlayer(owner);
                    player.serverLevel().setBlockAndUpdate(A, Blocks.FURNACE.defaultBlockState());
                    player.getInventory().clearContent();
                    player.getInventory().setItem(0, new ItemStack(Items.RAW_IRON));
                    player.getInventory().setItem(1, new ItemStack(Items.COAL));
                    player.containerMenu.broadcastChanges();
                }).join();
                next(Phase.OPEN);
            }
            case OPEN -> {
                if (age < 5 || mc.player.containerMenu != mc.player.inventoryMenu || inventory.countItem(Items.RAW_IRON) != 1) return false;
                mc.setScreen(new InventoryScreen(mc.player));
                hideBook(mc);
                OrderSnapshotChecks.verify(mc);
                TimedOrderFixture.start(ResourceLocation.withDefaultNamespace("iron_ingot_from_smelting_raw_iron"));
                next(Phase.PAUSE);
            }
            case PAUSE -> {
                if (progress == null || progress.elapsed() < 5) return false;
                require(progress.mode() == Mode.RUNNING && progress.target() == Items.IRON_INGOT, "Missing first furnace order");
                first = progress.id();
                server.submit(() -> {
                    var player = server.getPlayerList().getPlayer(owner);
                    var furnace = (AbstractFurnaceBlockEntity) player.serverLevel().getBlockEntity(A);
                    furnace.setItem(0, new ItemStack(Items.COBBLESTONE));
                    furnace.setChanged();
                    player.serverLevel().setBlockAndUpdate(B, Blocks.FURNACE.defaultBlockState());
                    player.getInventory().setItem(0, new ItemStack(Items.COBBLESTONE));
                    player.getInventory().setItem(1, new ItemStack(Items.COAL));
                    player.containerMenu.broadcastChanges();
                }).join();
                next(Phase.PREVIEW_SECOND);
            }
            case PREVIEW_SECOND -> {
                if (progress == null || progress.mode() != Mode.BUSY || inventory.countItem(Items.COBBLESTONE) != 1) return false;
                paused = progress.elapsed();
                ClientBrowsePlanner.requestRefresh();
                CraftingPlanOverlay.open(mc.screen, TimedOrderFixture.stoneRecipe(mc), false);
                next(Phase.START_SECOND);
            }
            case START_SECOND -> {
                // 验证空闲的同类工位也能进入实际预览和确认，不能只绕过界面直发第二个请求。
                // Exercise the free peer through real preview and confirmation, not just a second direct packet.
                var overlay = PlanningClientFixture.overlay();
                if (!ClientBrowsePlanner.ready() || overlay == null || PlanningClientFixture.draft() == null
                        || !PlanningClientFixture.field(overlay, "resourceScope").equals(ClientBrowsePlanner.scopeVersion())) return false;
                var status = ClientBrowsePlanner.stationStatus(WorkstationCapability.FURNACE);
                var result = PlanningClientFixture.draft().view().code();
                require(status == ClientBrowsePlanner.StationStatus.AVAILABLE && result == CraftingResultCode.CREATED,
                        "First busy furnace hid its idle peer: " + status + " / " + result);
                var create = (Button) PlanningClientFixture.field(overlay, "create");
                if (!create.active) return false;
                RecipeChoiceChecks.press(create.getRectangle());
                next(Phase.BOTH);
            }
            case BOTH -> {
                if (progress == null || progress.mode() != Mode.RUNNING || CraftingPlanOverlay.active()) return false;
                second = progress.id();
                require(!second.equals(first) && progress.target() == Items.STONE, "Running B did not take display priority");
                // 迟到的旧连接或旧维度清空包不能抹去当前订单。
                // Empty updates from an old connection or dimension must not clear current orders.
                FurnaceProgressOverlay.receive(new FurnaceProgressPayload(Level.NETHER.location(), List.of()),
                        mc.getConnection().getConnection());
                FurnaceProgressOverlay.receive(new FurnaceProgressPayload(mc.level.dimension().location(), List.of()),
                        new Connection(PacketFlow.CLIENTBOUND));
                require(progress.equals(FurnaceProgressOverlay.current()), "Stale connection or dimension cleared orders");
                pointAndScroll(mc, 140, 39);
                next(Phase.INVENTORY);
            }
            case INVENTORY -> {
                if (frames < 2 || age < 5) return false;
                capture(mc, "inventory");
                mc.player.closeContainer();
                server.submit(() -> server.overworld().setBlockAndUpdate(TABLE, Blocks.CRAFTING_TABLE.defaultBlockState())).join();
                next(Phase.AMBIENT);
            }
            case AMBIENT -> {
                if (age == 5) mc.setScreen(new InventoryScreen(mc.player));
                if (!(mc.screen instanceof AmbientInventoryScreen) || !checkMenu(mc, 161, 68, "expanded")) return false;
                mc.player.closeContainer();
                next(Phase.TABLE);
            }
            case TABLE -> {
                if (age == 5) server.execute(() -> {
                    var player = server.getPlayerList().getPlayer(owner);
                    player.openMenu(Blocks.CRAFTING_TABLE.defaultBlockState().getMenuProvider(player.serverLevel(), TABLE));
                });
                if (!(mc.screen instanceof CraftingScreen) || !checkMenu(mc, 101, 43, "table")) return false;
                pointAndScroll(mc, 101, 43);
                next(Phase.SECOND_DONE);
            }
            case SECOND_DONE -> {
                if (inventory.countItem(Items.STONE) != 1 || progress == null || !progress.id().equals(first)) return false;
                require(progress.mode() == Mode.BUSY && progress.elapsed() == paused && inventory.countItem(Items.IRON_INGOT) == 0,
                        "Finishing B lost or advanced the paused A");
                server.submit(() -> {
                    var furnace = (AbstractFurnaceBlockEntity) server.overworld().getBlockEntity(A);
                    require(furnace.removeItemNoUpdate(0).is(Items.COBBLESTONE), "A consumed manual input");
                    furnace.setChanged();
                }).join();
                next(Phase.BOTH_DONE);
            }
            case BOTH_DONE -> {
                if (progress != null || inventory.countItem(Items.IRON_INGOT) != 1) return false;
                require(inventory.countItem(Items.STONE) == 1 && inventory.countItem(Items.COAL) == 0
                                && inventory.countItem(Items.COBBLESTONE) == 0 && inventory.countItem(Items.RAW_IRON) == 0,
                        "Independent orders lost or duplicated inventory");
                mc.player.closeContainer();
                server.submit(() -> {
                    for (var pos : List.of(TABLE, A, B)) server.overworld().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                }).join();
                close(mc);
                Craftable.LOGGER.warn("MULTIPLE_ORDERS PASS realRequests=2 paused={} firstDelivery=stone secondDelivery=iron menus=3", paused);
                return true;
            }
        }
        return false;
    }

    private static void hideBook(Minecraft mc) {
        var book = RecipeBookProjection.component(mc.screen);
        if (book != null && book.isVisible()) book.toggleVisibility();
    }

    private boolean checkMenu(Minecraft mc, int x, int y, String menu) throws ReflectiveOperationException {
        if (!pointed) {
            hideBook(mc);
            pointAndScroll(mc, x, y);
            pointAndScroll(mc, x, y);
            pointed = true;
            frames = 0;
            return false;
        }
        if (frames < 2) return false;
        capture(mc, menu);
        pointed = false;
        return true;
    }

    private void pointAndScroll(Minecraft mc, int x, int y) throws ReflectiveOperationException {
        var screen = (AbstractContainerScreen<?>) mc.screen;
        int mx = screen.getGuiLeft() + x, my = screen.getGuiTop() + y;
        var previous = FurnaceProgressOverlay.current().id();
        RecipeChoiceChecks.point(mx, my);
        RecipeChoiceChecks.scroll(mx, my, -1);
        var current = FurnaceProgressOverlay.current();
        require(current.id().equals(previous.equals(first) ? second : first), "Scroll did not switch order at " + phase);
    }

    private void capture(Minecraft mc, String menu) {
        var selected = FurnaceProgressOverlay.current();
        require(selected.id().equals(first) && selected.mode() == Mode.BUSY && selected.elapsed() == paused,
                "Selection changed during progress updates or a menu transition");
        Screenshot.grab(mc.gameDirectory, "inventory-smoke-furnace-orders-" + menu + ".png", mc.getMainRenderTarget(), ignored -> {});
    }

    void close(Minecraft mc) {
        if (saved != null) {
            mc.getSingleplayerServer().submit(() -> compression.set(saved)).join();
            saved = null;
        }
    }

    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
