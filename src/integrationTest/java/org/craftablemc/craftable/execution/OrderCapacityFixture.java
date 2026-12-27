package org.craftablemc.craftable.execution;

import com.mojang.authlib.GameProfile;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 仅在背包组的独立测试世界中恢复待领订单。最后一单由另一名玩家在远处的工位开工。
 * Restore waiting orders only in the isolated inventory world. A second player takes the last place at a distant station. */
public final class OrderCapacityFixture {
    private static final BlockPos LOCAL = new BlockPos(3, -60, 1);
    private static final BlockPos REMOTE = new BlockPos(24, -60, 1);
    private static final GameProfile PEER = new GameProfile(UUID.randomUUID(), "CapacityPeer");
    private CompoundTag before, seven, sixtyThree;

    public void prepare(ServerPlayer player) {
        var level = player.serverLevel();
        var original = FurnaceJobTestSupport.serialized(player);
        if (!original.getList("Jobs", Tag.TAG_COMPOUND).isEmpty() || !level.isEmptyBlock(LOCAL) || !level.isEmptyBlock(REMOTE))
            throw new AssertionError("Expected an empty order store and two clear fixture locations");
        before = original;
        level.setBlockAndUpdate(LOCAL, Blocks.FURNACE.defaultBlockState());
        level.setBlockAndUpdate(REMOTE, Blocks.FURNACE.defaultBlockState());
        // 让铁锭和退回的粗铁都放不下。即时制作的用例只有一块圆石，消耗后正好装下石头。
        // Neither ingots nor refunded raw iron fit. Only the instant case frees a slot by using its last cobblestone.
        var inventory = player.getInventory();
        inventory.clearContent();
        inventory.setItem(0, new ItemStack(Items.COBBLESTONE, 1));
        inventory.setItem(1, new ItemStack(Items.COAL, 2));
        for (int slot = 2; slot < 36; slot++) inventory.setItem(slot, new ItemStack(Items.DIRT, 64));
        player.containerMenu.broadcastChanges();
        submit(player, LOCAL);
        seven = FurnaceJobTestSupport.serialized(player);
        var jobs = seven.getList("Jobs", Tag.TAG_COMPOUND);
        var ready = jobs.getCompound(0);
        ready.putInt("Elapsed", 200);
        for (int i = 1; i < 7; i++) jobs.add(copy(ready, player.getUUID()));
        restore(player, seven, 7);
    }

    public void personal(ServerPlayer player, boolean full) {
        if (!full) {
            restore(player, seven, 7);
            return;
        }
        var eight = seven.copy();
        var jobs = eight.getList("Jobs", Tag.TAG_COMPOUND);
        var refund = copy(jobs.getCompound(0), player.getUUID());
        refund.putInt("Elapsed", 50);
        refund.putBoolean("Refund", true);
        jobs.add(refund);
        restore(player, eight, 8);
    }

    public void serverRoom(ServerPlayer player) {
        // 本人仍只有原来的七单。保留物品栏和工作站，单独检验全服名额的同步。
        // Leave the player's original seven orders, inventory and stations intact. Only global capacity changes.
        if (sixtyThree == null) {
            sixtyThree = seven.copy();
            var jobs = sixtyThree.getList("Jobs", Tag.TAG_COMPOUND);
            for (int i = 0; i < 7; i++) {
                var offline = UUID.randomUUID();
                for (int j = 0; j < 8; j++) jobs.add(copy(jobs.getCompound(0), offline));
            }
        }
        restore(player, sixtyThree, 63);
    }

    public void takeLastPlace(ServerPlayer player) {
        var other = FakePlayerFactory.get(player.serverLevel(), PEER);
        other.setPos(REMOTE.getX() + 0.5, REMOTE.getY(), REMOTE.getZ() + 1.5);
        submit(other, REMOTE);
        if (FurnaceJobs.orderLimit(player) != CraftingResultCode.FURNACE_SERVER_LIMIT
                || FurnaceJobTestSupport.orders(player).size() != 7 || FurnaceJobTestSupport.orders(other).size() != 1)
            throw new AssertionError("Remote order failed to consume the last server place");
    }

    public void requireFull(ServerPlayer player) {
        if (FurnaceJobs.orderLimit(player) != CraftingResultCode.FURNACE_SERVER_LIMIT
                || FurnaceJobTestSupport.orders(player).size() != 7)
            throw new AssertionError("Instant route changed an order or was not tested at the server limit");
    }

    private static void submit(ServerPlayer player, BlockPos pos) {
        var code = FurnaceJobs.submit(player, List.of(new FurnaceJobs.Work(pos, WorkstationCapability.FURNACE, 200)),
                List.of(new ItemStack(Items.RAW_IRON), new ItemStack(Items.COAL)), List.of(new ItemStack(Items.IRON_INGOT)),
                List.of(), List.of());
        if (code != CraftingResultCode.FURNACE_QUEUED) throw new AssertionError("Cannot seed order at " + pos + ": " + code);
    }

    private static CompoundTag copy(CompoundTag template, UUID owner) {
        var order = template.copy();
        order.putUUID("Id", UUID.randomUUID());
        order.putUUID("Owner", owner);
        return order;
    }

    private void restore(ServerPlayer player, CompoundTag image, int count) {
        FurnaceJobTestSupport.reload(player, image.copy());
        if (FurnaceJobTestSupport.serialized(player).getList("Jobs", Tag.TAG_COMPOUND).size() != count)
            throw new AssertionError("Fixture did not restore " + count + " waiting orders");
    }

    public void close(ServerPlayer player) {
        if (before == null) return;
        restore(player, before, 0);
        for (var pos : List.of(LOCAL, REMOTE)) player.serverLevel().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        before = null;
    }
}
