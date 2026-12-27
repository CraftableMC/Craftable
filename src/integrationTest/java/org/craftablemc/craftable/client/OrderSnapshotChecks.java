package org.craftablemc.craftable.client;

import io.netty.buffer.Unpooled;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.craftablemc.craftable.network.FurnaceProgressPayload;
import org.craftablemc.craftable.network.FurnaceProgressPayload.Entry;
import org.craftablemc.craftable.network.FurnaceProgressPayload.Mode;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 仅在真实开单前同步检查满额消息、乱序显示与提示，结束时清空，不冒充服务器交付结果。
 * Exercise full snapshots, selection across reordering and notices before starting any real work.
 * Clear the synthetic display immediately. It cannot stand in for server settlement checks. */
final class OrderSnapshotChecks {
    private OrderSnapshotChecks() {}

    static void verify(Minecraft mc) {
        var dimension = mc.level.dimension().location();
        var connection = mc.getConnection().getConnection();
        var entries = IntStream.range(0, FurnaceProgressPayload.MAX_ENTRIES).mapToObj(i -> {
            var mode = switch (i) { case 0 -> Mode.READY; case 1 -> Mode.REFUND; case 2 -> Mode.RUNNING; default -> Mode.UNLOADED; };
            return new Entry(new UUID(0, i), mode, mode == Mode.READY ? 200 : 20, 200,
                    Items.STONE, WorkstationCapability.FURNACE);
        }).toList();
        var full = new FurnaceProgressPayload(dimension, entries);
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), mc.level.registryAccess(), ConnectionType.OTHER);
        try {
            FurnaceProgressPayload.CODEC.encode(buffer, full);
            var decoded = FurnaceProgressPayload.CODEC.decode(buffer);
            require(full.equals(decoded) && !buffer.isReadable(), "Full progress packet lost or added data");
            try {
                new FurnaceProgressPayload(dimension, List.of(entries.getFirst(), entries.getFirst()));
                throw new AssertionError("Accepted duplicate order IDs");
            } catch (IllegalArgumentException expected) {
                // 同一订单不能占用两个序号。 One order cannot claim two display positions.
            }
            FurnaceProgressOverlay.receive(decoded, connection);
            var selected = FurnaceProgressOverlay.current();
            require(selected.equals(entries.get(2)), "Paused or finished work displaced the running order");
            var keys = FurnaceProgressOverlay.lines(selected).stream().map(line -> line.getContents())
                    .filter(TranslatableContents.class::isInstance).map(TranslatableContents.class::cast)
                    .map(TranslatableContents::getKey).toList();
            require(keys.containsAll(List.of("tooltip.craftable.furnace.other_ready",
                    "tooltip.craftable.furnace.other_refund", "tooltip.craftable.furnace.scroll")),
                    "An unselected delivery or refund was hidden");
            var screen = (InventoryScreen) mc.screen;
            RecipeChoiceChecks.scroll(screen.getGuiLeft() + 143, screen.getGuiTop() + 51, 1);
            var refund = entries.get(1);
            require(FurnaceProgressOverlay.current().equals(refund), "Upward scrolling did not select the refund");
            FurnaceProgressOverlay.receive(new FurnaceProgressPayload(dimension, entries.reversed()), connection);
            require(FurnaceProgressOverlay.current().equals(refund), "Reordered progress followed the index instead of the ID");
            FurnaceProgressOverlay.receive(new FurnaceProgressPayload(dimension, List.of(entries.getFirst(), selected)), connection);
            require(FurnaceProgressOverlay.current().equals(selected), "Settlement left the old selection active");
        } finally {
            buffer.release();
            FurnaceProgressOverlay.receive(new FurnaceProgressPayload(dimension, List.of()), connection);
        }
        require(FurnaceProgressOverlay.current() == null, "Empty order list left stale progress visible");
    }

    private static void require(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
}
