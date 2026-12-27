package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.OrderCapacityScenario.server;
import static org.craftablemc.craftable.client.PlanningClientFixture.draft;
import static org.craftablemc.craftable.client.PlanningClientFixture.field;
import static org.craftablemc.craftable.client.PlanningClientFixture.overlay;
import static org.craftablemc.craftable.client.PlanningClientFixture.require;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.ReferenceCountUtil;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.world.item.Items;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.execution.OrderCapacityFixture;
import org.craftablemc.craftable.network.CraftablePayloadHandlers;
import org.craftablemc.craftable.network.CraftingDetailPayloads;
import org.craftablemc.craftable.network.CreateRecipeResultPayload;

/** 只拦截浏览同步，单目标审阅和确认仍走真实连接。
 * Block only browse sync. The explicit review and confirmation still use the real connection. */
final class FallbackOrderScenario {
    private enum Phase { SETUP, OPEN, BIND, PERSONAL, SERVER, RECOVER, REVIEW, EXPIRE, ROOM, RACE, REFRESH, QUEUED, CLEAR }
    private final OrderCapacityFixture fixture = new OrderCapacityFixture();
    private final Gate gate = new Gate();
    private long reviewedAt, initialScope;
    private Phase phase = Phase.SETUP;
    private Channel channel;
    private CraftingPlanOverlay page;
    private CraftingDetailPayloads.PreviewResponse spent;
    private Boolean saved;
    private long requests;
    private int stable;

    String waitingFor() {
        return phase + " blocked=" + gate.blocked + " ready=" + ClientBrowsePlanner.ready()
                + " reviews=" + (CraftablePayloadHandlers.detailRequests() - requests)
                + " reply=" + (gate.review == null ? "-" : gate.review.draft().view().code()) + " result=" + gate.result;
    }

    boolean tick(Minecraft mc) throws Exception {
        if (phase == Phase.SETUP) {
            mc.player.closeContainer();
            channel = mc.getConnection().getConnection().channel();
            channel.eventLoop().submit(() -> channel.pipeline().addBefore("packet_handler", "craftable_fallback_test", gate))
                    .syncUninterruptibly();
            server(mc, owner -> {
                var setting = TimedOrderFixture.compressionSetting();
                saved = setting.getRaw();
                setting.set(false);
                fixture.prepareFallback(owner);
                fixture.personal(owner, true);
            });
            phase = Phase.OPEN;
            return false;
        }
        if (phase == Phase.OPEN) {
            if (mc.player.containerMenu != mc.player.inventoryMenu || mc.player.getInventory().countItem(Items.COAL) != 2
                    || FurnaceProgressOverlay.current() == null) return false;
            mc.setScreen(new InventoryScreen(mc.player));
            RecipeChoiceChecks.point(1, 1);
            phase = Phase.BIND;
            return false;
        }
        if (phase == Phase.BIND) {
            // 首包携带快照，续租只带权限。保留原资源以复现没有换代的恢复。
            // The first packet carries a snapshot. Block renewals only so recovery keeps the same resource scope.
            if (!ClientBrowsePlanner.ready() || ClientBrowsePlanner.orderLimit() != CraftingResultCode.FURNACE_ORDER_LIMIT)
                return false;
            initialScope = ClientBrowsePlanner.scopeVersion();
            gate.allowBrowse = false;
            ClientBrowsePlanner.requestRefresh();
            open(mc, Phase.PERSONAL);
            return false;
        }
        if (phase == Phase.CLEAR) {
            if (FurnaceProgressOverlay.current() != null) return false;
            Craftable.LOGGER.warn("FALLBACK_ORDERS PASS personal, server, local recovery, expiry, last place taken, explicit refresh, single debit");
            return true;
        }
        if (phase == Phase.QUEUED) {
            if (gate.result == null || CraftingPlanOverlay.active()) return false;
            require(gate.result.resultCode() == CraftingResultCode.FURNACE_QUEUED && gate.results == 2, waitingFor());
            server(mc, fixture::assertQueuedOnce);
            mc.player.closeContainer();
            close(mc);
            phase = Phase.CLEAR;
            return false;
        }
        require(page != null && page == overlay(), "Lost fallback: " + waitingFor());
        var create = (Button) field(page, "create");
        var refresh = (Button) field(page, "refresh");
        if (phase == Phase.RECOVER) {
            if (!ClientBrowsePlanner.ready() || draft() == null || !(boolean) field(page, "localDraft")) return false;
            var local = draft();
            CraftingPlanOverlay.receive(gate.review);
            require(draft() == local && initialScope == ClientBrowsePlanner.scopeVersion() && local.token().equals(CraftingDetailPayloads.NO_TOKEN)
                    && local.timedOrder() && create.active && page.orderLimitNotice() == null
                    && page.statusMessage().getString().isEmpty() && gate.results == 0,
                    "Old denial crossed local recovery: " + waitingFor());
            server(mc, fixture::assertNoDebit);
            gate.allowBrowse = false;
            ClientBrowsePlanner.requestRefresh();
            open(mc, Phase.REVIEW);
            return false;
        }
        require(!ClientBrowsePlanner.ready(), "Unexpected browse lease: " + waitingFor());
        if (phase == Phase.EXPIRE) {
            // 让真实令牌到期，不替换时钟或伪造回包。过期不触发轮询或提交。
            // Let the real offer expire without manipulating clocks or replies. No poll or commit may follow.
            if (mc.level.getGameTime() - reviewedAt < 205) return false;
            var hint = Component.translatable("screen.craftable.plan.refresh_review").getString();
            require(!create.active && refresh.active && page.orderLimitNotice() == null
                    && page.statusMessage().getString().equals(hint) && page.getNarrationMessage().getString().contains(hint)
                    && CraftablePayloadHandlers.detailRequests() == requests + 1, "Expired offer remained active: " + waitingFor());
            RecipeChoiceChecks.press(create.getRectangle());
            require(field(page, "pending") == null && gate.results == 0, "Expired click sent a request");
            server(mc, fixture::assertNoDebit);
            refresh(refresh, Phase.ROOM);
            return false;
        }
        if (phase == Phase.RACE && (gate.result == null || field(page, "pending") != null)) return false;
        if (gate.review == null || draft() == null || ++stable < 6) return false;
        require(gate.blocked > 0 && CraftablePayloadHandlers.detailRequests() == requests + 1
                && field(page, "maximum") == null && !(boolean) field(page, "localDraft"), waitingFor());
        var expected = switch (phase) {
            case PERSONAL -> CraftingResultCode.FURNACE_ORDER_LIMIT;
            case SERVER, RACE -> CraftingResultCode.FURNACE_SERVER_LIMIT;
            default -> CraftingResultCode.CREATED;
        };
        var reply = phase == Phase.RACE ? gate.result.resultCode() : gate.review.draft().view().code();
        boolean allowed = expected == CraftingResultCode.CREATED;
        require(reply == expected && draft().timedOrder() && draft().view().code() == expected
                && !draft().token().equals(CraftingDetailPayloads.NO_TOKEN) == allowed, waitingFor());
        var message = switch (expected) {
            case FURNACE_ORDER_LIMIT -> Component.translatable("reason.craftable.furnace_order_limit", 8, 8).getString();
            case FURNACE_SERVER_LIMIT -> Component.translatable("reason.craftable.furnace_server_limit").getString();
            default -> "";
        };
        var warning = page.statusMessage().getString();
        var narration = page.getNarrationMessage().getString();
        var summary = field(page, "costSummary").toString();
        String observed = phase + " reply=" + reply + " token=" + allowed + " create=" + create.active
                + " refresh=" + refresh.active + " warning=" + warning + " narration=" + narration + " cost=" + summary;
        Craftable.LOGGER.warn("FALLBACK_ORDER {}", observed);
        Screenshot.grab(mc.gameDirectory, "inventory-smoke-fallback-" + phase + ".png", mc.getMainRenderTarget(), ignored -> {});
        require(create.active == allowed && refresh.active && warning.equals(message) && narration.contains(message),
                "Fallback controls diverged: " + observed);
        var consumed = draft().view().consumed();
        var graph = (PlanGraphWidget) field(page, "graph");
        require(consumed.size() == 2 && field(page, "displayedView") == draft().view(), "Lost the reviewed bill");
        for (var item : List.of(Items.COBBLESTONE, Items.COAL, Items.STONE)) {
            require(graph.items().stream().anyMatch(cell -> cell.icon().is(item)), "Missing " + item + " at " + phase);
            if (item != Items.STONE)
                require(consumed.stream().anyMatch(stack -> stack.is(item) && stack.getCount() == 1)
                        && summary.contains(item.getDescription().getString()), "Lost " + item + " at " + phase);
        }
        server(mc, fixture::assertNoDebit);
        if (phase == Phase.PERSONAL || phase == Phase.SERVER) {
            RecipeChoiceChecks.press(create.getRectangle());
            require(field(page, "pending") == null && gate.result == null, "Disabled click sent a request");
            server(mc, p -> {
                fixture.assertNoDebit(p);
                fixture.serverRoom(p);
                if (phase == Phase.PERSONAL) fixture.takeLastPlace(p);
            });
            if (phase == Phase.PERSONAL) refresh(refresh, Phase.SERVER);
            else {
                gate.allowBrowse = true;
                ClientBrowsePlanner.requestRefresh();
                phase = Phase.RECOVER;
            }
            return false;
        }
        stable = 0;
        if (phase == Phase.REVIEW) {
            reviewedAt = mc.level.getGameTime();
            phase = Phase.EXPIRE;
        } else if (phase == Phase.ROOM) {
            // 审阅没有占住最后一个名额。 / Review must not reserve the last place.
            spent = gate.review;
            server(mc, fixture::takeLastPlace);
            RecipeChoiceChecks.press(create.getRectangle());
            phase = Phase.RACE;
        } else if (phase == Phase.RACE) {
            require(gate.results == 1, waitingFor());
            server(mc, fixture::serverRoom);
            refresh(refresh, Phase.REFRESH);
            CraftingPlanOverlay.receive(spent);
            require(draft() == null, "Spent reply re-enabled the old plan during refresh");
        } else {
            var token = draft().token();
            CraftingPlanOverlay.receive(spent);
            require(!spent.draft().token().equals(token) && draft().token().equals(token), "Late review replaced fresh token");
            gate.result = null;
            RecipeChoiceChecks.press(create.getRectangle());
            RecipeChoiceChecks.press(create.getRectangle());
            phase = Phase.QUEUED;
        }
        return false;
    }

    private void refresh(Button button, Phase next) {
        gate.review = null;
        requests = CraftablePayloadHandlers.detailRequests();
        stable = 0;
        RecipeChoiceChecks.press(button.getRectangle());
        phase = next;
    }

    private void open(Minecraft mc, Phase next) throws Exception {
        if (page != null) page.onClose();
        gate.review = null;
        stable = 0;
        requests = CraftablePayloadHandlers.detailRequests();
        CraftingPlanOverlay.open(mc.screen, TimedOrderFixture.stoneRecipe(mc), false);
        page = overlay();
        phase = next;
    }

    void close(Minecraft mc) {
        if (channel != null) {
            channel.eventLoop().submit(() -> {
                if (channel.pipeline().context(gate) != null) channel.pipeline().remove(gate);
            }).syncUninterruptibly();
            channel = null;
        }
        if (saved == null) return;
        server(mc, owner -> {
            TimedOrderFixture.compressionSetting().set(saved);
            fixture.close(owner);
        });
        saved = null;
    }

    private static final class Gate extends ChannelInboundHandlerAdapter {
        volatile boolean allowBrowse = true;
        volatile int blocked, results;
        volatile CraftingDetailPayloads.PreviewResponse review;
        volatile CreateRecipeResultPayload result;

        @Override public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (msg instanceof ClientboundCustomPayloadPacket packet) {
                if (!allowBrowse && (packet.payload() instanceof CraftingDetailPayloads.BrowseLease
                        || packet.payload() instanceof CraftingDetailPayloads.BrowseChunk)) {
                    blocked++;
                    ReferenceCountUtil.release(msg);
                    return;
                }
                if (packet.payload() instanceof CraftingDetailPayloads.PreviewResponse response) review = response;
                if (packet.payload() instanceof CreateRecipeResultPayload response) {
                    results++;
                    result = response;
                }
            }
            ctx.fireChannelRead(msg);
        }
    }
}
