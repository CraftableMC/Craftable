package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.PlanningClientFixture.draft;
import static org.craftablemc.craftable.client.PlanningClientFixture.field;
import static org.craftablemc.craftable.client.PlanningClientFixture.overlay;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;

import java.util.function.Consumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.execution.OrderCapacityFixture;
import org.craftablemc.craftable.network.CraftingDetailPayloads.BrowseLease;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 同一个石头详情页，只变动订单名额。不能靠重开页面、手动刷新或玩家换料刷新提示。
 * Keep the same stone draft open. Capacity changes must arrive without reopening, requesting a refresh or changing stock. */
final class OrderCapacityScenario {
    private enum Phase { SETUP, OPEN, SEVEN, PERSONAL_FULL, PERSONAL_RELEASED, SERVER_ROOM, SERVER_FULL,
        SERVER_RELEASED, FULL_AGAIN, INSTANT, DELIVERED, CLEARED }

    private final OrderCapacityFixture fixture = new OrderCapacityFixture();
    private Phase phase = Phase.SETUP;
    private CraftingPlanOverlay page;
    private Boolean saved;
    private int frames, stable;
    private long initialScope;
    private BrowseLease seventh;

    void rendered() { frames++; }
    private void next(Phase value) { phase = value; frames = stable = 0; }
    String waitingFor() {
        return phase + " limit=" + ClientBrowsePlanner.orderLimit() + " ready=" + ClientBrowsePlanner.ready()
                + " compression=" + ClientBrowsePlanner.timeCompression() + " frames=" + frames;
    }

    boolean tick(Minecraft mc) throws Exception {
        var inventory = mc.player.getInventory();
        if (phase == Phase.SETUP) {
            mc.player.closeContainer();
            server(mc, owner -> {
                var setting = TimedOrderFixture.compressionSetting();
                saved = setting.getRaw();
                setting.set(false);
                fixture.prepare(owner);
            });
            next(Phase.OPEN);
            return false;
        }
        if (phase == Phase.OPEN) {
            if (mc.player.containerMenu != mc.player.inventoryMenu || inventory.countItem(Items.COAL) != 2
                    || FurnaceProgressOverlay.current() == null) return false;
            mc.setScreen(new InventoryScreen(mc.player));
            RecipeChoiceChecks.point(1, 1);
            CraftingPlanOverlay.open(mc.screen, TimedOrderFixture.stoneRecipe(mc), false);
            page = overlay();
            next(Phase.SEVEN);
            return false;
        }
        if (phase == Phase.DELIVERED) {
            if (inventory.countItem(Items.STONE) == 0) return false;
            require(inventory.countItem(Items.STONE) == 1 && inventory.countItem(Items.COAL) == 1
                    && inventory.countItem(Items.COBBLESTONE) == 0 && inventory.countItem(Items.IRON_INGOT) == 0,
                    "Instant stone did not settle exactly once under the server limit");
            server(mc, fixture::requireFull);
            mc.player.closeContainer();
            close(mc);
            next(Phase.CLEARED);
            return false;
        }
        if (phase == Phase.CLEARED) {
            if (FurnaceProgressOverlay.current() != null) return false;
            Craftable.LOGGER.warn("ORDER_CAPACITY PASS personal=7/8/7 server=63/64/63 samePage=true instantAt64=stone");
            return true;
        }

        require(page != null && overlay() == page && CraftingPlanOverlay.active(), "Capacity change closed the draft at " + phase);
        require(inventory.countItem(Items.COBBLESTONE) == 1 && inventory.countItem(Items.COAL) == 2
                && inventory.countItem(Items.DIRT) == 34 * 64, "Capacity preview or a disabled click changed inventory");
        var limit = switch (phase) {
            case PERSONAL_FULL -> CraftingResultCode.FURNACE_ORDER_LIMIT;
            case SERVER_FULL, FULL_AGAIN, INSTANT -> CraftingResultCode.FURNACE_SERVER_LIMIT;
            default -> null;
        };
        boolean instant = phase == Phase.INSTANT;
        if (!ClientBrowsePlanner.ready() || !Boolean.valueOf(instant).equals(ClientBrowsePlanner.timeCompression())
                || ClientBrowsePlanner.orderLimit() != limit || draft() == null
                || !field(page, "resourceScope").equals(ClientBrowsePlanner.scopeVersion())) {
            stable = frames = 0;
            return false;
        }
        if (++stable < 3 || frames < 2) return false;
        if (phase == Phase.SEVEN) initialScope = ClientBrowsePlanner.scopeVersion();
        else if (!instant) require(initialScope == ClientBrowsePlanner.scopeVersion(),
                "The quota warning required a different resource snapshot at " + phase);
        require(draft().timedOrder() != instant && draft().view().code() == CraftingResultCode.CREATED
                        && ClientBrowsePlanner.stationStatus(WorkstationCapability.FURNACE) == ClientBrowsePlanner.StationStatus.AVAILABLE,
                "Unexpected result at " + phase + ": " + draft().view().code() + " timed=" + draft().timedOrder()
                        + " furnace=" + ClientBrowsePlanner.stationStatus(WorkstationCapability.FURNACE));
        var graph = (PlanGraphWidget) field(page, "graph");
        for (var item : java.util.List.of(Items.COBBLESTONE, Items.COAL, Items.STONE))
            require(graph.items().stream().anyMatch(cell -> cell.icon().is(item)), "Lost " + item + " from graph at " + phase);
        var create = (Button) field(page, "create");
        require(create.active == (instant || limit == null), "Create availability does not match " + phase);
        checkNotice(instant ? null : limit);
        switch (phase) {
            case SEVEN -> {
                seventh = lease();
                server(mc, player -> fixture.personal(player, true));
                next(Phase.PERSONAL_FULL);
            }
            case PERSONAL_FULL -> {
                capture(mc, "personal");
                // 原样重放同一资源版本的真实旧租约。仅检查菜单或资源版本挡不住它。
                // Replay the real earlier lease for the same resources. Menu and resource checks alone cannot reject it.
                var latest = lease();
                require(seventh.menuId() == latest.menuId() && seventh.revision() == latest.revision()
                                && seventh.session().equals(latest.session()) && seventh.resources() == latest.resources()
                                && seventh.expires() < latest.expires(), "Expected a later renewal of the same resources");
                ClientBrowsePlanner.receive(seventh);
                require(ClientBrowsePlanner.orderLimit() == CraftingResultCode.FURNACE_ORDER_LIMIT && !create.active,
                        "Older lease displaced the full-order warning");
                checkNotice(limit);
                RecipeChoiceChecks.press(create.getRectangle());
                server(mc, player -> fixture.personal(player, false));
                next(Phase.PERSONAL_RELEASED);
            }
            case PERSONAL_RELEASED -> {
                server(mc, fixture::serverRoom);
                next(Phase.SERVER_ROOM);
            }
            case SERVER_ROOM, SERVER_RELEASED -> {
                server(mc, fixture::takeLastPlace);
                next(phase == Phase.SERVER_ROOM ? Phase.SERVER_FULL : Phase.FULL_AGAIN);
            }
            case SERVER_FULL -> {
                capture(mc, "server");
                RecipeChoiceChecks.press(create.getRectangle());
                server(mc, fixture::serverRoom);
                next(Phase.SERVER_RELEASED);
            }
            case FULL_AGAIN -> {
                // 只切换压缩规则。炉子仍在图中，这次却不应再申请订单。
                // Change only compression. The furnace stays in the graph but the plan no longer needs a job.
                server(mc, player -> TimedOrderFixture.compressionSetting().set(true));
                next(Phase.INSTANT);
            }
            case INSTANT -> {
                server(mc, fixture::requireFull);
                RecipeChoiceChecks.press(create.getRectangle());
                next(Phase.DELIVERED);
            }
            default -> throw new AssertionError(phase);
        }
        return false;
    }

    private static BrowseLease lease() throws ReflectiveOperationException {
        var grant = ClientBrowsePlanner.class.getDeclaredField("grant");
        grant.setAccessible(true);
        return (BrowseLease) grant.get(null);
    }

    private void checkNotice(CraftingResultCode expected) {
        var mine = Component.translatable("reason.craftable.furnace_order_limit", 8, 8).getString();
        var server = Component.translatable("reason.craftable.furnace_server_limit").getString();
        var text = page.orderLimitNotice();
        String narration = page.getNarrationMessage().getString();
        if (expected == null) {
            require(text == null && !narration.contains(mine) && !narration.contains(server), "Stale order warning at " + phase);
        } else {
            String message = expected == CraftingResultCode.FURNACE_ORDER_LIMIT ? mine : server;
            require(text != null && message.equals(text.getString()) && narration.contains(message),
                    "Wrong order warning or narration at " + phase + ": " + narration);
        }
    }

    private static void capture(Minecraft mc, String name) {
        Screenshot.grab(mc.gameDirectory, "inventory-smoke-order-limit-" + name + ".png", mc.getMainRenderTarget(), ignored -> {});
    }

    static void server(Minecraft mc, Consumer<ServerPlayer> action) {
        var server = mc.getSingleplayerServer();
        var id = mc.player.getUUID();
        server.submit(() -> action.accept(server.getPlayerList().getPlayer(id))).join();
    }

    void close(Minecraft mc) {
        if (saved == null) return;
        server(mc, player -> {
            TimedOrderFixture.compressionSetting().set(saved);
            fixture.close(player);
        });
        saved = null;
    }
}
