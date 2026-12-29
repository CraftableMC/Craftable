package org.craftablemc.craftable.client;

import static org.craftablemc.craftable.client.GraphStationScenario.count;
import static org.craftablemc.craftable.client.PlanningClientFixture.*;
import static org.craftablemc.craftable.client.RecipeChoiceChecks.press;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundRecipeBookChangeSettingsPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.RecipeBookType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.api.CraftingStatus;
import org.craftablemc.craftable.client.mixin.RecipeBookComponentAccessor;
import org.craftablemc.craftable.client.mixin.RecipeBookPageAccessor;
import org.craftablemc.craftable.client.recipebook.ClientBrowsePlanner;
import org.craftablemc.craftable.client.recipebook.ClientRecipeStatusStore;
import org.craftablemc.craftable.client.recipebook.RecipeBookInputHandler;
import org.craftablemc.craftable.client.recipebook.RecipeBookProjection;
import org.craftablemc.craftable.client.recipebook.RecipeButtonTargetResolver;
import org.craftablemc.craftable.network.CraftingDetailPayloads.BrowseLease;
import org.craftablemc.craftable.network.CraftingDetailPayloads.PreviewResponse;
import org.craftablemc.craftable.network.CreateRecipeResultPayload;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.workstation.WorkstationCapability;
import org.lwjgl.glfw.GLFW;

/** 首次可操作时立即打开背包，直接观察两次真实入服，不能等待目录就绪后才开始取样。
 * Open inventory at first control on both real logins. Waiting for catalog readiness first would hide regressions. */
@EventBusSubscriber(modid = Craftable.MOD_ID, value = Dist.CLIENT)
public final class RemoteClientSmoke {
    private enum Step { TITLE, JOIN, TABLE_MENU, PREVIEW, HOVER, DELIVERY, WAIT_FURNACE, QUEUE_TIMED,
        SMELT_STOCK, SMELT_ROOT, PICK_COAL, SMELT_CONFIRM, SMELT_DELIVERY, DONE }
    private static Step step = Step.TITLE;
    private static final ResourceLocation PLANKS = ResourceLocation.withDefaultNamespace("stick");
    private static final ResourceLocation BAMBOO = ResourceLocation.withDefaultNamespace("stick_from_bamboo_item");
    private static long started, opened, authorized, pressed, previousScope;
    private static BrowseLease previousLease;
    private static int visits, batches;
    private static org.craftablemc.craftable.network.FurnaceProgressPayload.Entry pausedOrder;
    private static ResourceLocation recipe;
    private static boolean pauseOnLostFocus;
    private static boolean readyAtControl = true;
    private static Replies reply;

    // 先核对已返回的那一条。另一条还在计算时，首次超限也必须当场失败。
    // Check each route as soon as it resolves, before a refresh can replace the first result.
    private static boolean checked(ResourceLocation id, CraftingResultCode expected) {
        if (ClientRecipeStatusStore.lifecycle(id) != ClientRecipeStatusStore.Lifecycle.KNOWN) return false;
        var actual = ClientRecipeStatusStore.reason(id);
        if (actual != expected)
            throw new AssertionError("Preview " + id + " expected " + expected + ", got " + actual);
        return true;
    }

    // 每次只发一个请求，等上次真实回包及交付后再按 C。只观察，不拦截、不重放。
    // One C at a time. Observe the decoded reply without consuming or replaying it, then wait for actual delivery.
    private static final class Replies extends ChannelInboundHandlerAdapter {
        private volatile CraftingResultCode code;
        private volatile BrowseLease lease;
        private volatile PlanView reviewed;
        @Override public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
            if (message instanceof ClientboundCustomPayloadPacket packet) {
                if (packet.payload() instanceof CreateRecipeResultPayload result) code = result.resultCode();
                if (packet.payload() instanceof BrowseLease update) lease = update;
                if (packet.payload() instanceof PreviewResponse preview) reviewed = preview.draft().view();
            }
            super.channelRead(context, message);
        }
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (!ClientTestRun.enabledFor("remote") || step == Step.DONE) return;
        var mc = Minecraft.getInstance();
        try {
            if (started == 0) {
                started = System.nanoTime();
                pauseOnLostFocus = mc.options.pauseOnLostFocus;
                mc.options.pauseOnLostFocus = false;
                ClientTestRun.start();
            }
            if (System.nanoTime() - started > 100_000_000_000L || mc.screen instanceof DisconnectedScreen)
                throw new AssertionError("Timed out or disconnected, screen=" + mc.screen);
            switch (step) {
                case TITLE -> {
                    if (!(mc.screen instanceof TitleScreen)) return;
                    require(FurnaceProgressOverlay.current() == null, "Disconnected client retained an order");
                    if (ClientBrowsePlanner.ready() || ClientBrowsePlanner.catalogReady())
                        throw new AssertionError("Disconnected client retained a catalog or browse authority");
                    recipe = visits == 0 ? PLANKS : BAMBOO;
                    var address = "127.0.0.1:" + Integer.parseInt(System.getProperty("craftable.remotePort"));
                    step = Step.JOIN;
                    ConnectScreen.startConnecting(mc.screen, mc, ServerAddress.parseString(address),
                            new ServerData("Craftable", address, ServerData.Type.OTHER), false, null);
                }
                case JOIN -> {
                    if (mc.level == null || mc.player == null || mc.screen != null || mc.getOverlay() != null) return;
                    opened = System.nanoTime();
                    authorized = 0;
                    batches = 0;
                    Craftable.LOGGER.warn("REMOTE_CLIENT control visit={} ready={} builds={} authorized={}", visits + 1,
                            ClientBrowsePlanner.catalogReady(), ClientBrowsePlanner.catalogBuilds(), ClientBrowsePlanner.ready());
                    if (mc.getSingleplayerServer() != null || ClientBrowsePlanner.ready())
                        throw new AssertionError("Expected a remote connection with no early authorization");
                    // 即使首帧目录迟到也记录真实等待，不能用稍后就绪覆盖首帧的失败。
                    // Measure the actual wait even on a late catalog. Later readiness cannot erase the first-frame failure.
                    readyAtControl &= ClientBrowsePlanner.catalogReady() && ClientBrowsePlanner.catalogBuilds() == visits + 1;
                    var connection = mc.getConnection().getConnection();
                    var pipeline = connection.channel().pipeline();
                    reply = new Replies();
                    previousLease = null;
                    pipeline.addBefore(pipeline.context(connection).name(), "craftable_test_reply", reply);
                    var book = mc.player.getRecipeBook();
                    book.setOpen(RecipeBookType.CRAFTING, true);
                    book.setFiltering(RecipeBookType.CRAFTING, false);
                    mc.getConnection().send(new ServerboundRecipeBookChangeSettingsPacket(RecipeBookType.CRAFTING, true, false));
                    mc.setScreen(new InventoryScreen(mc.player));
                    if (visits == 1) {
                        step = Step.TABLE_MENU;
                        return;
                    }
                    ProcessingStationScenario.search(mc, Items.STICK.getDescription().getString());
                    step = Step.PREVIEW;
                }
                case TABLE_MENU -> {
                    // 服务端将背包替换为 3×3 页面，搜索框也随之替换。
                    // The server opens a 3×3 menu with a new search field.
                    if (!(mc.screen instanceof org.craftablemc.craftable.client.menu.AmbientInventoryScreen)) return;
                    ProcessingStationScenario.search(mc, Items.STICK.getDescription().getString());
                    step = Step.PREVIEW;
                }
                case PREVIEW -> {
                    // 同一背包第二次计算必须看见扣料后的新快照，旧按钮颜色不能作证。
                    // The repeat must see a new resource scope in the same menu, not just the old button color.
                    if (batches > 0 && previousScope == ClientBrowsePlanner.scopeVersion()) return;
                    if (!ClientBrowsePlanner.ready()) return;
                    var lease = reply.lease;
                    if (lease == null || batches > 0 && (!lease.session().equals(previousLease.session())
                            || lease.revision() != previousLease.revision() || lease.resources() <= previousLease.resources()))
                        throw new AssertionError("Repeated C did not reuse the menu and refresh the chest snapshot");
                    if (authorized == 0) authorized = System.nanoTime();
                    var other = visits == 0 ? BAMBOO : PLANKS;
                    boolean expectedKnown = checked(recipe, CraftingResultCode.CREATED);
                    boolean alternateKnown = checked(other, CraftingResultCode.MISSING_INGREDIENTS);
                    if (!expectedKnown || !alternateKnown) return;
                    long known = System.nanoTime();
                    Craftable.LOGGER.warn("REMOTE_CLIENT preview recipe={} batch={} reason={} alternate={} readyMs={} verdictMs={} elapsedMs={} searches={} slices={}",
                            recipe, batches + 1, ClientRecipeStatusStore.reason(recipe), ClientRecipeStatusStore.reason(other),
                            (authorized - opened) / 1e6, (known - authorized) / 1e6, (known - opened) / 1e6,
                            ClientBrowsePlanner.searches(), ClientBrowsePlanner.slices());
                    var button = ProcessingStationScenario.button(mc, recipe);
                    if (button == null || ClientRecipeStatusStore.get(recipe, false) != CraftingStatus.CRAFTABLE)
                        throw new AssertionError("Wrong or unavailable chest route");
                    ((RecipeBookComponentAccessor) RecipeBookProjection.component(mc.screen)).craftable$getSearchBox().setFocused(false);
                    RecipeChoiceChecks.point(button.getX() + 8, button.getY() + 8);
                    step = Step.HOVER;
                }
                case HOVER -> {
                    var book = (RecipeBookComponentAccessor) RecipeBookProjection.component(mc.screen);
                    var hovered = ((RecipeBookPageAccessor) book.craftable$getRecipeBookPage()).craftable$getHoveredButton();
                    if (hovered == null || hovered != ProcessingStationScenario.button(mc, recipe)) return;
                    // 保留首个求解结论的计时，等真实悬停帧再核对按 C 的目标和产量。
                    // Time the first verdict above, then verify the rendered route and yield before pressing C.
                    var frame = RecipeButtonTargetResolver.preferredRecipe(hovered);
                    var output = frame.value().getResultItem(hovered.getCollection().registryAccess());
                    if (!recipe.equals(frame.id()) || !output.is(Items.STICK) || output.getCount() != (visits == 0 ? 4 : 1))
                        throw new AssertionError("Rendered chest route or yield differs from the funded recipe");
                    int key = CraftableKeyMappings.CREATE_ONE.getKey().getValue();
                    var press = new ScreenEvent.KeyPressed.Pre(mc.screen, key, 0, 0);
                    reply.code = null;
                    previousScope = ClientBrowsePlanner.scopeVersion();
                    previousLease = reply.lease;
                    pressed = System.nanoTime();
                    RecipeBookInputHandler.onKeyPressed(press);
                    RecipeBookInputHandler.onKeyReleased(new ScreenEvent.KeyReleased.Pre(mc.screen, key, 0, 0));
                    if (!press.isCanceled()) throw new AssertionError("C was not routed to the hovered recipe");
                    step = Step.DELIVERY;
                }
                case DELIVERY -> {
                    int sticks = mc.player.getInventory().countItem(Items.STICK);
                    if (reply.code != null && reply.code != CraftingResultCode.CREATED)
                        throw new AssertionError("Dedicated server rejected C: " + reply.code);
                    if (System.nanoTime() - pressed > 20_000_000_000L)
                        throw new AssertionError("No exact delivery after C, reply=" + reply.code + ", sticks=" + sticks);
                    if (reply.code == null || sticks != (visits == 0 ? 4 * (batches + 1) : 9)) return;
                    if (ClientBrowsePlanner.catalogBuilds() != visits + 1)
                        throw new AssertionError("First query rebuilt the login catalog");
                    Craftable.LOGGER.warn("REMOTE_CLIENT delivered recipe={} sticks={} elapsedMs={} builds={}",
                            recipe, sticks, (System.nanoTime() - pressed) / 1e6, ClientBrowsePlanner.catalogBuilds());
                    batches++;
                    if (visits == 0 && batches == 1) {
                        opened = System.nanoTime();
                        authorized = 0;
                        step = Step.PREVIEW;
                        return;
                    }
                    if (++visits == 2) {
                        step = Step.SMELT_STOCK;
                        return;
                    }
                    step = Step.WAIT_FURNACE;
                }
                case WAIT_FURNACE -> {
                    var stock = ClientBrowsePlanner.fuelStock(WorkstationCapability.FURNACE);
                    if (stock == null || !stock.containsKey(Items.COAL)
                            || !Boolean.FALSE.equals(ClientBrowsePlanner.timeCompression())) return;
                    reply.code = null;
                    TimedOrderFixture.start(ResourceLocation.withDefaultNamespace("iron_ingot_from_smelting_raw_iron"));
                    step = Step.QUEUE_TIMED;
                }
                case QUEUE_TIMED -> {
                    if (reply.code == null) return;
                    require(reply.code == CraftingResultCode.FURNACE_QUEUED, "Remote timed order: " + reply.code);
                    pausedOrder = FurnaceProgressOverlay.current();
                    if (pausedOrder == null || pausedOrder.mode() != org.craftablemc.craftable.network.FurnaceProgressPayload.Mode.BUSY) return;
                    require(pausedOrder.target() == Items.IRON_INGOT, "Missing paused iron order");
                    step = Step.TITLE;
                    mc.level.disconnect();
                    mc.disconnect(new TitleScreen());
                }
                case SMELT_STOCK -> {
                    var stock = ClientBrowsePlanner.fuelStock(WorkstationCapability.FURNACE);
                    if (stock == null || stock.getOrDefault(Items.COAL, 0) != 1 || stock.getOrDefault(Items.OAK_PLANKS, 0) != 1
                            || (ClientBrowsePlanner.availableWorkstations() & WorkstationCapability.FURNACE.bit()) == 0) return;
                    recipe = mc.level.getRecipeManager().getAllRecipesFor(RecipeType.SMELTING).stream()
                            .filter(r -> r.value().getResultItem(mc.level.registryAccess()).is(Items.STONE)
                                    && r.value().getIngredients().getFirst().test(new ItemStack(Items.COBBLESTONE)))
                            .findFirst().orElseThrow().id();
                    CraftingPlanOverlay.open(mc.screen, recipe, false);
                    require(CraftingPlanOverlay.active(), "Remote stone preview did not open");
                    step = Step.SMELT_ROOT;
                }
                case SMELT_ROOT, PICK_COAL, SMELT_CONFIRM -> {
                    if (!ClientBrowsePlanner.ready() || draft() == null) return;
                    var view = draft().view();
                    require(view.code() == CraftingResultCode.CREATED, "Remote stone preview failed: " + view.code());
                    if (step == Step.SMELT_ROOT) {
                        clickNode(Items.STONE);
                        step = Step.PICK_COAL;
                    } else if (step == Step.PICK_COAL) {
                        var page = overlay().choicePage();
                        int index = RecipeChoiceChecks.ids(page).indexOf(recipe);
                        require(page.visible && index >= 0, "Missing remote stone recipe");
                        RecipeChoiceChecks.reveal(page, index);
                        press(page.fuelBounds(index));
                        require(page.fuelPicker() != null, "Fuel click selected the entire recipe");
                        press(page.fuelPicker().bounds(Items.COAL));
                        require(page.fuelPicker() == null && page.visible, "Coal was not selected");
                        key(GLFW.GLFW_KEY_ESCAPE, 0);
                        step = Step.SMELT_CONFIRM;
                    } else {
                        var request = (CraftRequest) field(overlay(), "intent");
                        require(ResourceLocation.withDefaultNamespace("coal").equals(request.fuel("0", recipe)),
                                "Preview forgot explicit coal selection");
                        checkSmeltingBill(view);
                        var create = (Button) field(overlay(), "create");
                        require(create.active, "Remote coal route cannot be submitted");
                        reply.code = null;
                        reply.reviewed = null;
                        pressed = System.nanoTime();
                        press(create.getRectangle());
                        step = Step.SMELT_DELIVERY;
                    }
                }
                case SMELT_DELIVERY -> {
                    // 分开核对客户端预览、专服实际回传的清单和最终库存，防止只在本地看似生效。
                    // Check the local draft, server review on the wire and settled inventory independently.
                    if (reply.reviewed != null) checkSmeltingBill(reply.reviewed);
                    if (reply.code != null && reply.code != CraftingResultCode.CREATED)
                        throw new AssertionError("Remote coal confirmation failed: " + reply.code);
                    if (System.nanoTime() - pressed > 20_000_000_000L)
                        throw new AssertionError("No remote coal delivery, reply=" + reply.code + ", review=" + reply.reviewed);
                    var inventory = mc.player.getInventory();
                    if (reply.code == null || inventory.countItem(Items.STONE) == 0) return;
                    require(reply.reviewed != null && inventory.countItem(Items.STONE) == 1 && inventory.countItem(Items.STICK) == 9
                                    && inventory.countItem(Items.OAK_PLANKS) == 1 && inventory.countItem(Items.COAL) == 0
                                    && inventory.countItem(Items.COBBLESTONE) == 0,
                            "Incorrect delivery or competing fuel spent on the remote route");
                    require(pausedOrder.equals(FurnaceProgressOverlay.current()), "Rejoin lost or replaced the paused order");
                    Craftable.LOGGER.warn("REMOTE_CLIENT order restored after reconnect, free peer delivered stone");
                    Craftable.LOGGER.warn("REMOTE_CLIENT smelt delivered reviewed=1cobblestone+1coal stone=1 planks=1 sticks=9");
                    if (!readyAtControl || ClientBrowsePlanner.catalogBuilds() != visits)
                        throw new AssertionError("Catalog missed first control or was rebuilt on login");
                    step = Step.DONE;
                    mc.level.disconnect();
                    mc.disconnect(new TitleScreen());
                    ClientTestRun.pass();
                    mc.options.pauseOnLostFocus = pauseOnLostFocus;
                    mc.stop();
                }
                default -> {}
            }
        } catch (Throwable failure) {
            ClientTestRun.fail();
            Craftable.LOGGER.error("REMOTE_CLIENT failed at {} recipe={} catalog={} builds={} authorized={} reason={}",
                    step, recipe, ClientBrowsePlanner.catalogReady(), ClientBrowsePlanner.catalogBuilds(), ClientBrowsePlanner.ready(),
                    recipe == null ? null : ClientRecipeStatusStore.reason(recipe), failure);
            step = Step.DONE;
            mc.options.pauseOnLostFocus = pauseOnLostFocus;
            mc.stop();
        }
    }

    private static void checkSmeltingBill(PlanView view) {
        var inputs = view.consumed();
        require(view.code() == CraftingResultCode.CREATED && inputs.size() == 2
                        && count(inputs, Items.COBBLESTONE) == 1 && count(inputs, Items.COAL) == 1,
                "Expected cobblestone and pinned coal: " + view.code() + " " + inputs);
    }
}
