package org.craftablemc.craftable.client;

import com.mojang.blaze3d.platform.InputConstants;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.client.gui.screens.recipebook.RecipeBookPage;
import net.minecraft.client.gui.screens.recipebook.RecipeButton;
import net.minecraft.world.inventory.RecipeBookType;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.network.CreateRecipeRequestPayload;
import org.craftablemc.craftable.api.CraftingStatus;
import org.craftablemc.craftable.client.mixin.RecipeBookComponentAccessor;
import org.craftablemc.craftable.client.recipebook.*;
import org.craftablemc.craftable.environment.BrowsingSnapshot;
import org.lwjgl.glfw.GLFW;

/** 中文：在背包入口内跨真实服务端回复连续按四次 C；禁止重新获取替代按钮来掩盖正在使用目标消失。
 * English: Runs inside the inventory entry point: four actual C gestures across live
 * server replies. Never reacquire a replacement button to hide a disappearing target. */
final class RepeatCraftScenario {
    // 只数实际写出的制作包，原包照常到达集成服。
    // Count actual outgoing creates, forwarding every packet to the integrated server.
    private static final ResourceLocation STICK = ResourceLocation.withDefaultNamespace("stick");
    private static final ResourceLocation BAMBOO = ResourceLocation.withDefaultNamespace("stick_from_bamboo_item");
    private volatile ResourceLocation wrongRoute;
    private final ChannelOutboundHandlerAdapter counter = new ChannelOutboundHandlerAdapter() {
        @Override public void write(ChannelHandlerContext ctx, Object packet, ChannelPromise promise) throws Exception {
            if (packet instanceof ServerboundCustomPayloadPacket p && p.payload() instanceof CreateRecipeRequestPayload create) {
                if (!create.recipeId().equals(STICK)) wrongRoute = create.recipeId();
                requests++;
            }
            super.write(ctx, packet, promise);
        }
    };
    private Channel channel;
    private volatile int requests;
    private int tick;
    private RecipeButton anchor;
    private Object collections, session;
    private long revision, resources;
    private int initialCount, pageNumber;

    boolean tick(Minecraft mc) throws ReflectiveOperationException {
        var book = RecipeBookProjection.component(mc.screen);
        var page = ((RecipeBookComponentAccessor) book).craftable$getRecipeBookPage();
        if (anchor == null) {
            if (!ClientBrowsePlanner.ready()) return false;
            anchor = InventoryClientSmoke.button(STICK);
            initialCount = mc.player.getInventory().countItem(Items.STICK);
            channel = mc.getConnection().getConnection().channel();
            channel.pipeline().addBefore("packet_handler", "craftable_repeat_test", counter);
            revision = (long) read(ClientBrowsePlanner.class, null, "revision");
            var snapshot = (BrowsingSnapshot) read(ClientBrowsePlanner.class, null, "snapshot");
            session = snapshot.session(); resources = snapshot.resources();
            collections = read(RecipeBookPage.class, page, "recipeCollections");
            pageNumber = (int) read(RecipeBookPage.class, page, "currentPage");
        }
        require(anchor.visible && RecipeButtonTargetResolver.status(anchor) == CraftingStatus.CRAFTABLE,
                "Repeated C lost or recolored the still-craftable target at tick " + tick);
        require(collections == read(RecipeBookPage.class, page, "recipeCollections"), "Unchanged list rebuilt after C");
        require(pageNumber == (int) read(RecipeBookPage.class, page, "currentPage"), "Page number reset after C");
        require(revision == (long) read(ClientBrowsePlanner.class, null, "revision"), "C reopened the browse session");
        if (tick == 0) {
            // 筛选已绘制后再截图，不能截到刚切换前的整页。
            // Capture the rendered filter, not the frame preceding a toggle.
            require(anchor.isOnlyOption() && anchor.getRecipe().id().equals(STICK), "Filtered stick route did not settle");
            Screenshot.grab(mc.gameDirectory, "inventory-smoke-filtered.png", mc.getMainRenderTarget(), ignored -> {});
            hover(page);
            press(mc, GLFW.GLFW_MOD_SHIFT);
            require(CraftingPlanOverlay.active(), "Shift+C did not open details");
            release(mc, GLFW.GLFW_KEY_LEFT_SHIFT);
            press(mc, 0); // 详情内的重复 / Repeat inside the overlay.
            escape(mc);
        }
        if (tick == 1 || tick == 2) {
            hover(page);
            press(mc, 0);
        }
        if (tick == 10) {
            int delivered = mc.player.getInventory().countItem(Items.STICK) - initialCount;
            Craftable.LOGGER.warn("BOOK_HELD after Esc requests={} delivered={}", requests, delivered);
            require(requests == 0 && delivered == 0, "Held C crafted on returning from Shift+C");
            hover(page);
            press(mc, GLFW.GLFW_MOD_SHIFT);
            require(!CraftingPlanOverlay.active(), "Held C reopened details after Esc");
            release(mc, CraftableKeyMappings.CREATE_ONE.getKey().getValue());
        }
        if (tick == 26) {
            // 中文：同一手势也须在关闭筛选后可用；这是显式范围改变，只有后续资源更新才应保持集合不变。
            // The same gestures also work with filtering disabled. This is an
            // explicit scope change; only later resource updates must be no-ops.
            mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, false);
            book.recipesUpdated();
            require(read(RecipeBookPage.class, page, "hoveredButton") == null, "An old hover survived button rebinding");
            anchor = InventoryClientSmoke.button(STICK);
            collections = read(RecipeBookPage.class, page, "recipeCollections");
            ((RecipeBookBrowser.Rotation) anchor).craftable$show(BAMBOO);
        }
        if (tick == 30) {
            // 改键后在详情内松开，事件虽被详情消费，下一次按下仍然有效。
            // Release the rebound key inside details. The canceled release still ends that press.
            var shown = ((RecipeBookBrowser.Rotation) anchor).craftable$frame();
            require(shown != null && shown.displayed().id().equals(BAMBOO) && anchor.getRecipe() == shown.displayed()
                    && shown.recipe().id().equals(STICK) && shown.output().getCount() == 4
                    && BookTooltipChecks.spoken(anchor).contains("×4"),
                    "Bamboo frame changed the funded shortcut or advertised its one-stick yield");
            BookTooltipChecks.verifyItem(anchor);
            // 纯合成组保留原版左键。只点击页面取回配方，不让外层组件实际装填。
            // For a crafting-only group, test the page click without sending the enclosing component's placement.
            require(page.mouseClicked(anchor.getX() + 5, anchor.getY() + 5, 0, 0, 0, 147, 166)
                            && page.getLastClickedRecipe() == shown.displayed(),
                    "Ordinary crafting click incorrectly substituted the shortcut recipe");
            var original = CraftableKeyMappings.CREATE_ONE.getKey();
            try {
                CraftableKeyMappings.CREATE_ONE.setKey(InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_K));
                hover(page);
                press(mc, GLFW.GLFW_MOD_SHIFT);
                require(CraftingPlanOverlay.active(), "Rebound shortcut did not open details");
                release(mc, GLFW.GLFW_KEY_K);
                escape(mc);
                hover(page);
                press(mc, 0);
                release(mc, GLFW.GLFW_KEY_K);
            } finally { CraftableKeyMappings.CREATE_ONE.setKey(original); }
        }
        if (tick == 10 || tick == 14 || tick == 34) {
            hover(page);
            press(mc, 0);
            if (tick == 10) {
                RecipeBookInputHandler.onMouseClick(new ScreenEvent.MouseButtonPressed.Pre(mc.screen, 0, 0, 1));
                press(mc, 0);
            }
            release(mc, CraftableKeyMappings.CREATE_ONE.getKey().getValue());
        }
        if (++tick < 75) return false;
        close();
        require(wrongRoute == null, "C requested an unfunded rotating route: " + wrongRoute);
        var server = mc.getSingleplayerServer();
        int planks = server.submit(() -> ((ChestBlockEntity) server.overworld()
                .getBlockEntity(new BlockPos(1, -60, 1))).countItem(Items.OAK_PLANKS)).join();
        require(planks == 6, "Expected ten planks consumed for five batches, left " + planks);
        require(requests == 4, "Expected exactly four create packets, saw " + requests);
        require(mc.player.getInventory().countItem(Items.STICK) == initialCount + 16, "Four C presses did not commit exactly four batches");
        var current = (BrowsingSnapshot) read(ClientBrowsePlanner.class, null, "snapshot");
        require(ClientBrowsePlanner.ready() && current.session().equals(session) && current.resources() > resources,
                "Server did not push replacement resources in the original session");
        mc.player.getRecipeBook().setFiltering(RecipeBookType.CRAFTING, true);
        book.recipesUpdated();
        Craftable.LOGGER.warn("REPEAT_C PASS: four plank packets including the bamboo frame, 16 sticks, 6 planks left after five batches, held/released inside and outside, rebound key, both filters, stable list/page/color/nonce, same-session resource push");
        return true;
    }

    void close() {
        if (channel != null && channel.pipeline().context(counter) != null) channel.pipeline().remove(counter);
        channel = null;
    }

    private void hover(RecipeBookPage page) throws ReflectiveOperationException {
        var hover = RecipeBookPage.class.getDeclaredField("hoveredButton");
        hover.setAccessible(true);
        hover.set(page, anchor);
    }

    private static void press(Minecraft mc, int modifiers) {
        var event = new ScreenEvent.KeyPressed.Pre(mc.screen, CraftableKeyMappings.CREATE_ONE.getKey().getValue(), 0, modifiers);
        NeoForge.EVENT_BUS.post(event);
        require(event.isCanceled(), "Craft key not consumed");
    }

    private static void release(Minecraft mc, int key) {
        NeoForge.EVENT_BUS.post(new ScreenEvent.KeyReleased.Pre(mc.screen, key, 0, 0));
    }

    private static void escape(Minecraft mc) {
        NeoForge.EVENT_BUS.post(new ScreenEvent.KeyPressed.Pre(mc.screen, GLFW.GLFW_KEY_ESCAPE, 0, 0));
        release(mc, GLFW.GLFW_KEY_ESCAPE);
        require(!CraftingPlanOverlay.active(), "Esc left the details open");
    }

    private static Object read(Class<?> type, Object owner, String name) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name); field.setAccessible(true); return field.get(owner);
    }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
