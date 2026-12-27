package org.craftablemc.craftable.execution;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.execution.FurnaceJobs.CompletedStep;
import org.craftablemc.craftable.execution.FurnaceJobs.Reward;
import org.craftablemc.craftable.execution.FurnaceJobs.Work;
import org.craftablemc.craftable.execution.TimedOrder.Binding;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 主世界持有各维度的已付款订单。加载遵守存档结构和体量限制，不拿今天的开单名额拒收旧单。
 * The overworld owns paid orders across dimensions. Validate save limits on load, not today's admission policy. */
final class TimedOrderStore extends SavedData {
    static final String DATA_ID = "craftable_furnace_jobs";
    private static final int MAX_RECORDS = 64, MAX_REJECTED = 128, MAX_BYTES = 1024 * 1024;
    private static final Factory<TimedOrderStore> FACTORY = new Factory<>(TimedOrderStore::new, TimedOrderStore::load);

    private final Map<UUID, TimedOrder> jobs = new LinkedHashMap<>();
    private final List<CompoundTag> rejected = new ArrayList<>();
    private CompoundTag blocked;

    static TimedOrderStore get(MinecraftServer server) {
        if (server == null || !server.isSameThread()) throw new IllegalStateException("Processing orders require the server thread");
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, DATA_ID);
    }

    boolean needsRecovery() { return blocked != null || !rejected.isEmpty(); }
    List<TimedOrder> orders() { return List.copyOf(jobs.values()); }
    int size() { return jobs.size(); }

    int count(UUID owner) {
        int count = 0;
        for (var order : jobs.values()) if (order.owner.equals(owner)) count++;
        return count;
    }

    // 有界列表直接查找，完工或转退料后无需另行清理占用表。
    // Look up bindings in the bounded list. Completion and refund release them without a second index to clean up.
    @Nullable TimedOrder occupying(ResourceLocation dimension, BlockPos position) {
        for (var order : jobs.values()) {
            if (!order.processing() || !order.dimension.equals(dimension)) continue;
            for (var binding : order.bindings) if (binding.position().equals(position)) return order;
        }
        return null;
    }

    static void checkPersistable(TimedOrder order, HolderLookup.Provider registries) {
        bounded(encode(order, registries));
    }

    void publish(TimedOrder order) {
        if (needsRecovery()) throw new IllegalStateException("Unverified processing records");
        insert(order);
        setDirty();
    }

    private void insert(TimedOrder order) {
        if (jobs.size() >= MAX_RECORDS || jobs.containsKey(order.id))
            throw new IllegalArgumentException("Duplicate or excess furnace order");
        if (order.processing()) {
            for (var binding : order.bindings) if (occupying(order.dimension, binding.position()) != null)
                throw new IllegalArgumentException("Conflicting furnace reservation");
        }
        jobs.put(order.id, order);
    }

    void remove(TimedOrder order) {
        if (jobs.remove(order.id, order)) setDirty();
    }

    static TimedOrderStore load(CompoundTag tag, HolderLookup.Provider registries) {
        var state = new TimedOrderStore();
        try {
            if (tag.contains("Rejected"))
                for (var child : list(tag, "Rejected", MAX_REJECTED)) state.rejected.add((CompoundTag) child);
            for (var child : list(tag, "Jobs", MAX_RECORDS)) {
                var record = (CompoundTag) child;
                try {
                    // 旧存档已有订单 ID。同一玩家可以有多单，已完工/退款单不再持有工位。
                    // Legacy saves already carry IDs. Owners may repeat. Delivery/refund queues hold no stations.
                    state.insert(decode(record, registries));
                } catch (RuntimeException exception) {
                    if (state.rejected.size() >= MAX_REJECTED) throw exception;
                    state.rejected.add(record);
                    Craftable.LOGGER.error("Quarantined invalid saved furnace order", exception);
                }
            }
        } catch (RuntimeException exception) {
            // 外层结构无法安全分拆时保留原始记录，避免加载器创建空账本覆盖收料凭据。
            // Preserve an unreadable envelope instead of letting a fresh empty ledger overwrite paid orders.
            state.jobs.clear();
            state.rejected.clear();
            state.blocked = tag;
            Craftable.LOGGER.error("Furnace order storage requires recovery", exception);
        }
        return state;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        if (blocked != null) return blocked.copy();
        var records = new ListTag();
        jobs.values().forEach(job -> records.add(encode(job, registries)));
        tag.put("Jobs", records);
        var quarantine = new ListTag();
        rejected.forEach(record -> quarantine.add(record.copy()));
        tag.put("Rejected", quarantine);
        return tag;
    }

    private static CompoundTag encode(TimedOrder order, HolderLookup.Provider registries) {
        var tag = new CompoundTag();
        tag.putUUID("Id", order.id); tag.putUUID("Owner", order.owner); tag.putString("Dimension", order.dimension.toString());
        tag.putInt("Elapsed", order.elapsed()); tag.putBoolean("Refund", order.refund());
        var actions = new ListTag();
        for (var item : order.work) {
            var child = new CompoundTag();
            child.putLong("Pos", item.position().asLong()); child.putString("Capability", item.capability().name()); child.putInt("Ticks", item.ticks());
            actions.add(child);
        }
        tag.put("Work", actions);
        var stations = new ListTag();
        for (var binding : order.bindings) {
            var child = new CompoundTag();
            child.putLong("Pos", binding.position().asLong()); child.putString("Capability", binding.capability().name()); child.putUUID("Token", binding.token());
            stations.add(child);
        }
        tag.put("Stations", stations);
        tag.put("Paid", encodeStacks(order.paid, registries)); tag.put("Delivery", encodeStacks(order.delivery, registries));
        var experience = new ListTag();
        for (var reward : order.rewards) {
            var child = new CompoundTag();
            child.putString("Recipe", reward.recipe().toString()); child.putInt("Batches", reward.batches()); child.putFloat("XP", reward.xpPerBatch());
            experience.add(child);
        }
        tag.put("Rewards", experience);
        var completed = new ListTag();
        for (var step : order.completedSteps) {
            var child = new CompoundTag();
            child.putString("Recipe", step.recipe().toString()); child.putInt("Grid", step.gridSize());
            var inputs = new ListTag();
            for (var input : step.inputs()) inputs.add(input.saveOptional(registries));
            child.put("Inputs", inputs); child.put("Output", step.output().save(registries));
            completed.add(child);
        }
        tag.put("Completed", completed);
        return tag;
    }

    private static TimedOrder decode(CompoundTag tag, HolderLookup.Provider registries) {
        bounded(tag);
        if (!tag.contains("Elapsed", Tag.TAG_INT) || !tag.contains("Refund", Tag.TAG_BYTE)
                || (tag.getByte("Refund") & ~1) != 0) throw new IllegalArgumentException("Invalid order progress");
        var work = new ArrayList<Work>();
        for (var child : list(tag, "Work", SearchBudget.HARD_MAX_STEPS)) {
            var value = (CompoundTag) child;
            if (!value.contains("Pos", Tag.TAG_LONG)) throw new IllegalArgumentException("Missing station position");
            work.add(new Work(BlockPos.of(value.getLong("Pos")), WorkstationCapability.valueOf(value.getString("Capability")), value.getInt("Ticks")));
        }
        var bindings = new ArrayList<Binding>();
        for (var child : list(tag, "Stations", TimedOrder.MAX_STATIONS)) {
            var value = (CompoundTag) child;
            if (!value.contains("Pos", Tag.TAG_LONG)) throw new IllegalArgumentException("Missing station position");
            bindings.add(new Binding(BlockPos.of(value.getLong("Pos")), WorkstationCapability.valueOf(value.getString("Capability")), value.getUUID("Token")));
        }
        var rewards = new ArrayList<Reward>();
        for (var child : list(tag, "Rewards", SearchBudget.HARD_MAX_STEPS)) {
            var value = (CompoundTag) child;
            rewards.add(new Reward(ResourceLocation.parse(value.getString("Recipe")), value.getInt("Batches"), value.getFloat("XP")));
        }
        var completed = new ArrayList<CompletedStep>();
        for (var child : list(tag, "Completed", SearchBudget.HARD_MAX_STEPS)) {
            var value = (CompoundTag) child;
            var inputs = new ArrayList<ItemStack>();
            for (var input : list(value, "Inputs", 9)) {
                var stack = (CompoundTag) input;
                inputs.add(stack.isEmpty() ? ItemStack.EMPTY : ItemStack.parse(registries, stack).orElseThrow());
            }
            completed.add(new CompletedStep(ResourceLocation.parse(value.getString("Recipe")), value.getInt("Grid"),
                    inputs, ItemStack.parse(registries, value.get("Output")).orElseThrow()));
        }
        return new TimedOrder(tag.getUUID("Id"), tag.getUUID("Owner"), ResourceLocation.parse(tag.getString("Dimension")),
                work, bindings, decodeStacks(tag, "Paid", registries), decodeStacks(tag, "Delivery", registries), rewards, completed,
                tag.getInt("Elapsed"), tag.getBoolean("Refund"));
    }

    private static ListTag encodeStacks(List<ItemStack> stacks, HolderLookup.Provider registries) {
        var list = new ListTag();
        for (var stack : stacks) list.add(stack.save(registries));
        return list;
    }

    private static List<ItemStack> decodeStacks(CompoundTag tag, String key, HolderLookup.Provider registries) {
        var result = new ArrayList<ItemStack>();
        for (var child : list(tag, key, TimedOrder.MAX_STACKS)) result.add(ItemStack.parse(registries, child).orElseThrow());
        return result;
    }

    private static ListTag list(CompoundTag tag, String key, int maximum) {
        if (!(tag.get(key) instanceof ListTag list) || !list.isEmpty() && list.getElementType() != Tag.TAG_COMPOUND)
            throw new IllegalArgumentException("Invalid furnace order list");
        if (list.size() > maximum) throw new IllegalArgumentException("Oversized furnace order list");
        return list;
    }

    private static void bounded(CompoundTag tag) {
        try {
            NbtIo.write(tag, new DataOutputStream(new OutputStream() {
                private int count;
                @Override public void write(int value) throws IOException { add(1); }
                @Override public void write(byte[] bytes, int offset, int length) throws IOException { add(length); }
                private void add(int length) throws IOException {
                    if (length < 0 || (long) count + length > MAX_BYTES) throw new IOException("Furnace order exceeds byte bound");
                    count += length;
                }
            }));
        } catch (IOException exception) { throw new IllegalArgumentException("Oversized furnace order", exception); }
    }
}
