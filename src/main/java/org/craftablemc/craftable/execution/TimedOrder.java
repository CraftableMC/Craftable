package org.craftablemc.craftable.execution;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.craftablemc.craftable.execution.FurnaceJobs.CompletedStep;
import org.craftablemc.craftable.execution.FurnaceJobs.Reward;
import org.craftablemc.craftable.execution.FurnaceJobs.Work;
import org.craftablemc.craftable.planner.SearchBudget;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 一份已付款的加工单。开工和读档使用相同校验，已经收下的材料与最终交付物分别保管。
 * A paid processing order. Admission and restoration validate the same values, with separate debit and delivery lists. */
final class TimedOrder {
    static final int MAX_STATIONS = 16, MAX_STACKS = SearchBudget.HARD_MAX_STEPS * 10;
    private static final int MAX_TOTAL_XP = 1_000_000;

    record Binding(BlockPos position, WorkstationCapability capability, UUID token) {
        Binding {
            position = position.immutable();
            Objects.requireNonNull(token);
        }
    }

    final UUID id, owner;
    final ResourceLocation dimension;
    final List<Work> work;
    final List<Binding> bindings;
    final List<ItemStack> paid, delivery;
    final List<Reward> rewards;
    final List<CompletedStep> completedSteps;
    final int total;
    private int elapsed;
    private int lastProgressTick = Integer.MIN_VALUE;
    private boolean refund;

    TimedOrder(UUID id, UUID owner, ResourceLocation dimension, List<Work> work, List<Binding> bindings,
            List<ItemStack> paid, List<ItemStack> delivery, List<Reward> rewards,
            List<CompletedStep> completedSteps, int elapsed, boolean refund) {
        if (!validWork(work) || dimension.toString().length() > 512 || rewards.size() > SearchBudget.HARD_MAX_STEPS
                || completedSteps.size() > SearchBudget.HARD_MAX_STEPS)
            throw new IllegalArgumentException("Invalid furnace order");
        this.id = id; this.owner = owner; this.dimension = dimension;
        this.work = List.copyOf(work); this.bindings = List.copyOf(bindings);
        this.paid = stacks(paid); this.delivery = stacks(delivery); this.rewards = List.copyOf(rewards);
        this.completedSteps = List.copyOf(completedSteps);
        double experience = 0;
        for (var reward : this.rewards) experience += (double) reward.batches() * reward.xpPerBatch();
        if (experience > MAX_TOTAL_XP) throw new IllegalArgumentException("Furnace experience exceeds bound");
        int sum = 0;
        for (var item : work) sum = Math.addExact(sum, item.ticks());
        total = sum;
        if (elapsed < 0 || elapsed > total || refund && elapsed == total) throw new IllegalArgumentException("Invalid furnace elapsed ticks");
        this.elapsed = elapsed; this.refund = refund;
        var identities = new LinkedHashMap<BlockPos, Binding>();
        for (var binding : bindings)
            if (identities.put(binding.position(), binding) != null) throw new IllegalArgumentException("Duplicate furnace binding");
        for (var item : work) {
            var binding = identities.get(item.position());
            if (binding == null || binding.capability() != item.capability()) throw new IllegalArgumentException("Missing furnace binding");
        }
        if (identities.size() > MAX_STATIONS || identities.size() != work.stream().map(Work::position).distinct().count())
            throw new IllegalArgumentException("Extraneous furnace binding");
    }

    int elapsed() { return elapsed; }
    boolean refund() { return refund; }

    // 完工与转退料都释放工位，交付成功前仍占一单。此后拆站绝不能把成品再变回原料。
    // Finished and refunding orders release their stations but count until settlement. Never refund completed goods.
    boolean processing() { return !refund && elapsed < total; }
    void requestRefund() { if (processing()) refund = true; }

    Work current() {
        if (elapsed == total) return work.getLast();
        int remaining = elapsed;
        for (var item : work) {
            if (remaining < item.ticks()) return item;
            remaining -= item.ticks();
        }
        throw new IllegalStateException("Invalid processing progress");
    }

    boolean advancedAt(int tick) { return lastProgressTick == tick; }

    // 先后两步的工作站可能在同一 tick 回调。只允许整单推进一次，不补算停转的时间。
    // Consecutive stations can both tick. Advance the whole order just once and never catch up missed ticks.
    void advance(int tick) {
        if (!processing() || advancedAt(tick)) return;
        elapsed++;
        lastProgressTick = tick;
    }

    static boolean validWork(List<Work> work) {
        if (work == null || work.isEmpty() || work.size() > SearchBudget.HARD_MAX_STEPS) return false;
        var positions = new LinkedHashMap<BlockPos, WorkstationCapability>();
        var capabilities = new java.util.EnumMap<WorkstationCapability, BlockPos>(WorkstationCapability.class);
        int total = 0;
        try {
            for (var item : work) {
                if (item == null) return false;
                total = Math.addExact(total, item.ticks());
                var previous = positions.putIfAbsent(item.position(), item.capability());
                if (previous != null && previous != item.capability()) return false;
                var bound = capabilities.putIfAbsent(item.capability(), item.position());
                if (bound != null && !bound.equals(item.position())) return false;
            }
        } catch (ArithmeticException exception) { return false; }
        return positions.size() <= MAX_STATIONS;
    }

    private static List<ItemStack> stacks(List<ItemStack> input) {
        if (input == null || input.size() > MAX_STACKS) throw new IllegalArgumentException("Too many furnace stacks");
        var result = new ArrayList<ItemStack>();
        for (var stack : input) {
            if (stack == null || stack.isEmpty()) throw new IllegalArgumentException("Empty furnace stack");
            int count = stack.getCount(), maximum = stack.getMaxStackSize();
            if (maximum < 1 || (long) result.size() + ((long) count + maximum - 1) / maximum > MAX_STACKS)
                throw new IllegalArgumentException("Too many furnace stacks");
            while (count > 0) {
                int portion = Math.min(count, maximum);
                result.add(stack.copyWithCount(portion));
                count -= portion;
            }
        }
        if (result.isEmpty()) throw new IllegalArgumentException("Empty furnace escrow");
        return List.copyOf(result);
    }
}
