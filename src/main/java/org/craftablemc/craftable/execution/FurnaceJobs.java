package org.craftablemc.craftable.execution;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.execution.TimedOrder.Binding;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.recipe.VanillaBrewingRecipe;
import org.craftablemc.craftable.workstation.FurnaceWorkstation;
import org.craftablemc.craftable.workstation.WorkstationCapability;
import org.craftablemc.craftable.workstation.WorkstationEndpoint;

/** 计时加工的服务端入口。每单独立收料、绑定、推进和结算，不借用原版槽位、燃料或经验。
 * Server entry point for timed processing. Each order owns its paid inputs, bindings, progress and settlement. */
@EventBusSubscriber(modid = Craftable.MOD_ID)
public final class FurnaceJobs {
    public static final int MAX_PER_PLAYER = 8, MAX_SERVER = 64;
    private static final String TOKEN = "craftable_furnace_token";

    private FurnaceJobs() {}

    public record Work(BlockPos position, WorkstationCapability capability, int ticks) {
        public Work {
            position = Objects.requireNonNull(position, "position").immutable();
            if (!Objects.requireNonNull(capability, "capability").timedProcessing() || ticks <= 0)
                throw new IllegalArgumentException("Invalid timed work");
        }
    }

    public record Reward(ResourceLocation recipe, int batches, float xpPerBatch) {
        public Reward {
            if (Objects.requireNonNull(recipe, "recipe").toString().length() > 512
                    || batches < 1 || batches > SearchBudget.HARD_MAX_STEPS
                    || !Float.isFinite(xpPerBatch) || xpPerBatch < 0
                    || (double) batches * xpPerBatch > Integer.MAX_VALUE)
                throw new IllegalArgumentException("Invalid furnace reward");
        }
    }

    /** 已验证步骤的提交后观察值，不是可执行路线或新的扣料授权。
     * Validated post-commit observer values, never an executable route or authority to debit. */
    public record CompletedStep(ResourceLocation recipe, int gridSize, List<ItemStack> inputs, ItemStack output) {
        public CompletedStep {
            boolean validInputs = gridSize == 1 ? !inputs.isEmpty() && inputs.size() <= 9
                    : (gridSize == 2 || gridSize == 3) && inputs.size() == gridSize * gridSize;
            if (Objects.requireNonNull(recipe, "recipe").toString().length() > 512 || !validInputs
                    || Objects.requireNonNull(output, "output").isEmpty())
                throw new IllegalArgumentException("Invalid completed furnace-chain step");
            for (var input : inputs) {
                if (input == null || (gridSize == 1 && input.isEmpty())
                        || !input.isEmpty() && (input.getCount() != 1
                        || org.craftablemc.craftable.recipe.CraftingRecipes.protectedStack(input)
                        && !(gridSize == 1 && VanillaBrewingRecipe.isPlainVanillaPotion(input))))
                    throw new IllegalArgumentException("Invalid completed step input");
            }
            if (inputs.stream().allMatch(ItemStack::isEmpty)) throw new IllegalArgumentException("Empty completed step");
            inputs = inputs.stream().map(ItemStack::copy).toList();
            output = output.copy();
        }

        @Override public List<ItemStack> inputs() { return inputs.stream().map(ItemStack::copy).toList(); }
        @Override public ItemStack output() { return output.copy(); }
    }

    static boolean canStart(ServerPlayer player, List<Work> work) {
        return startFailure(player, work) == null;
    }

    /** 只检查新单名额，不预订。暂停与待结算都仍在账上，工位占用则只持续到完工或转退料。
     * Read admission capacity without reserving it. Paused and unsettled orders count, even after stations are released. */
    @Nullable
    static CraftingResultCode orderLimit(ServerPlayer player) {
        var store = TimedOrderStore.get(player.getServer());
        if (store.count(player.getUUID()) >= MAX_PER_PLAYER) return CraftingResultCode.FURNACE_ORDER_LIMIT;
        return store.size() >= MAX_SERVER ? CraftingResultCode.FURNACE_SERVER_LIMIT : null;
    }

    @Nullable
    static CraftingResultCode startFailure(ServerPlayer player, List<Work> work) {
        var store = TimedOrderStore.get(player.getServer());
        if (!canReceive(player) || !TimedOrder.validWork(work) || store.needsRecovery())
            return CraftingResultCode.FURNACE_START_FAILED;
        var checked = java.util.EnumSet.noneOf(WorkstationCapability.class);
        for (var item : work) {
            if (!checked.add(item.capability())) continue;
            var endpoint = new WorkstationEndpoint("admission", item.capability(), item.position());
            var availability = ProcessingStations.availability(player, endpoint);
            if (availability == WorkstationEndpoint.Availability.HIDDEN) return CraftingResultCode.ENVIRONMENT_CHANGED;
            if (availability == WorkstationEndpoint.Availability.INACTIVE) return CraftingResultCode.FURNACE_BUSY;
        }
        return orderLimit(player);
    }

    static boolean reserved(ServerPlayer player, WorkstationEndpoint station) {
        return station.capability().timedProcessing() && TimedOrderStore.get(player.getServer())
                .occupying(player.serverLevel().dimension().location(), station.position()) != null;
    }

    static boolean start(ServerPlayer player, List<Work> work, List<ItemStack> paid,
            List<ItemStack> delivery, List<Reward> rewards, List<CompletedStep> completedSteps) {
        return submit(player, work, paid, delivery, rewards, completedSteps) == CraftingResultCode.FURNACE_QUEUED;
    }

    /** 所有工位一起发布。身份标记本身不占用工位，发布失败由收料事务回滚。
     * Publish all bindings together. Identity tokens alone reserve nothing. The debit transaction compensates failure. */
    static CraftingResultCode submit(ServerPlayer player, List<Work> work, List<ItemStack> paid,
            List<ItemStack> delivery, List<Reward> rewards, List<CompletedStep> completedSteps) {
        var failure = startFailure(player, work);
        if (failure != null) return failure;
        try {
            var bindings = new LinkedHashMap<BlockPos, Binding>();
            var observed = new LinkedHashMap<BlockPos, BlockEntity>();
            for (var item : work) if (!bindings.containsKey(item.position())) {
                var entity = entity(player.serverLevel(), item.position());
                if (entity == null) return CraftingResultCode.ENVIRONMENT_CHANGED;
                observed.put(item.position(), entity);
                var data = entity.getPersistentData();
                UUID token = data.hasUUID(TOKEN) ? data.getUUID(TOKEN) : UUID.randomUUID();
                bindings.put(item.position(), new Binding(item.position(), item.capability(), token));
            }
            var job = new TimedOrder(UUID.randomUUID(), player.getUUID(), player.serverLevel().dimension().location(),
                    work, List.copyOf(bindings.values()), paid, delivery, rewards, completedSteps, 0, false);
            TimedOrderStore.checkPersistable(job, player.registryAccess());
            for (var binding : job.bindings) {
                var entity = observed.get(binding.position());
                entity.getPersistentData().putUUID(TOKEN, binding.token());
                entity.setChanged();
            }
            failure = startFailure(player, work);
            if (failure != null) return failure;
            if (!job.dimension.equals(player.serverLevel().dimension().location())
                    || observed.entrySet().stream().anyMatch(e -> entity(player.serverLevel(), e.getKey()) != e.getValue())
                    || destroyed(player.serverLevel(), job)) return CraftingResultCode.ENVIRONMENT_CHANGED;
            TimedOrderStore.get(player.getServer()).publish(job);
        } catch (RuntimeException exception) {
            Craftable.LOGGER.warn("Rejected furnace order before publication ({})", exception.getClass().getSimpleName());
            return CraftingResultCode.FURNACE_START_FAILED;
        }
        return CraftingResultCode.FURNACE_QUEUED;
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        var server = event.getServer();
        var store = TimedOrderStore.get(server);
        for (var order : store.orders()) {
            if (order.processing()) {
                var level = server.getLevel(ResourceKey.create(Registries.DIMENSION, order.dimension));
                if (level == null || !destroyed(level, order)) continue;
                order.requestRefund();
                store.setDirty();
            }
            var owner = server.getPlayerList().getPlayer(order.owner);
            if (owner != null && canReceive(owner)) settle(store, order, owner);
        }
        TimedOrderProgress.publish(server, store.orders());
    }

    private static void settle(TimedOrderStore store, TimedOrder order, ServerPlayer owner) {
        var items = order.refund() ? order.paid : order.delivery;
        try {
            if (!CraftingTransaction.deliverDeferred(owner, items.stream().map(ItemStack::copy).toList())) return;
        } catch (RuntimeException exception) {
            Craftable.LOGGER.error("Deferred furnace insertion failed", exception);
            return;
        }
        // 先终结所有权，再发不可逆经验和通知。观察者异常不得重发物品或退款。
        // Retire ownership before irreversible rewards and observers. A failure must never replay a delivery or refund.
        store.remove(order);
        if (order.refund()) return;
        try { CraftingTransaction.notifyDeferred(owner, order.completedSteps); }
        catch (RuntimeException exception) { Craftable.LOGGER.error("Post-delivery furnace observer failed", exception); }
        try { CraftingTransaction.awardCookingExperience(owner, order.rewards); }
        catch (RuntimeException exception) { Craftable.LOGGER.error("Post-delivery furnace reward failed", exception); }
    }

    /** 只由实际工位的方块实体 tick 推进。查到的占用也可能是整单中尚未轮到的下一步。
     * Only the bound block entity's tick advances processing. A binding can also belong to a later step. */
    public static void processingTick(ServerLevel level, BlockPos position, BlockEntity blockEntity) {
        if (!blockEntity.getPersistentData().hasUUID(TOKEN)) return;
        var server = level.getServer();
        var store = TimedOrderStore.get(server);
        var order = store.occupying(level.dimension().location(), position);
        if (order == null || order.advancedAt(server.getTickCount())) return;
        var current = order.current();
        if (!current.position().equals(position) || current.capability() != FurnaceWorkstation.capability(level, position)
                || entity(level, position) != blockEntity || !FurnaceWorkstation.ticking(level, position)
                || !FurnaceWorkstation.idle(level, position)) return;
        if (destroyed(level, order)) order.requestRefund();
        else order.advance(server.getTickCount());
        store.setDirty();
    }

    private static boolean canReceive(ServerPlayer player) {
        return !player.isRemoved() && !player.isDeadOrDying()
                && org.craftablemc.craftable.api.CraftableModePolicy.allows(player.gameMode.getGameModeForPlayer());
    }

    @SubscribeEvent
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) TimedOrderProgress.forget(player);
    }

    @SubscribeEvent
    public static void stopped(ServerStoppedEvent event) {
        TimedOrderProgress.clear();
    }

    private static boolean destroyed(ServerLevel level, TimedOrder job) {
        for (var binding : job.bindings) {
            var chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(binding.position().getX()),
                    SectionPos.blockToSectionCoord(binding.position().getZ()));
            if (chunk == null) continue;
            var entity = chunk.getBlockEntities().get(binding.position());
            if (entity == null) {
                // 尚未提升的同类 BE NBT 不是“确定已毁”；不为确认身份加载它。
                // Pending same-kind BE NBT is not definite destruction; never promote it just to prove identity.
                if (!FurnaceWorkstation.matchesBlock(chunk.getBlockState(binding.position()), binding.capability())) return true;
                continue;
            }
            if (FurnaceWorkstation.capability(level, binding.position()) != binding.capability()
                    || !entity.getPersistentData().hasUUID(TOKEN)
                    || !binding.token().equals(entity.getPersistentData().getUUID(TOKEN))) return true;
        }
        return false;
    }

    private static BlockEntity entity(ServerLevel level, BlockPos pos) {
        var chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
        return chunk == null ? null : chunk.getBlockEntities().get(pos);
    }
}
