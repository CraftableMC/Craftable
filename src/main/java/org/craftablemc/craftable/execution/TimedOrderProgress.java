package org.craftablemc.craftable.execution;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.network.FurnaceProgressPayload;
import org.craftablemc.craftable.network.FurnaceProgressPayload.Entry;
import org.craftablemc.craftable.network.FurnaceProgressPayload.Mode;
import org.craftablemc.craftable.workstation.FurnaceWorkstation;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 服务端线程在结算后只投影本人未结订单。提示的收发与暂停原因都不决定进度、名额或交付。
 * Project only the owner's unsettled orders after settlement on the server thread. Notices never drive processing or admission. */
final class TimedOrderProgress {
    private static final Map<UUID, Notice> sent = new HashMap<>();

    private TimedOrderProgress() {}

    static void forget(ServerPlayer player) { sent.remove(player.getUUID()); }
    static void clear() { sent.clear(); }

    static void publish(MinecraftServer server, List<TimedOrder> orders) {
        if (orders.isEmpty() && sent.isEmpty()) return;
        var progress = new HashMap<UUID, List<Entry>>();
        for (var order : orders) {
            if (server.getPlayerList().getPlayer(order.owner) == null) continue;
            var entries = progress.computeIfAbsent(order.owner, ignored -> new ArrayList<>());
            // 若旧档超出单次显示上限，只显示最早的几单。其余仍照常推进和结算。
            // Older saves may exceed the display bound. Send the oldest entries while all orders progress and settle.
            if (entries.size() >= FurnaceProgressPayload.MAX_ENTRIES) continue;
            var level = server.getLevel(ResourceKey.create(Registries.DIMENSION, order.dimension));
            entries.add(new Entry(order.id, mode(level, order), order.elapsed(), order.total,
                    order.delivery.getFirst().getItem(), order.current().capability()));
        }
        for (var player : server.getPlayerList().getPlayers())
            send(player, server.getTickCount(), progress.getOrDefault(player.getUUID(), List.of()));
    }

    private static void send(ServerPlayer player, int tick, List<Entry> entries) {
        var previous = sent.get(player.getUUID());
        if (previous == null && entries.isEmpty()) return;
        var dimension = player.serverLevel().dimension().location();
        // 增删、暂停、切换工位和换维度立即同步。只有纯进度变化才限频。
        // Send membership, mode, station and dimension changes immediately. Throttle elapsed time alone.
        if (previous != null && previous.player == player && previous.dimension.equals(dimension)
                && previous.sameOrders(entries) && (tick - previous.tick < 20 || previous.entries.equals(entries))) return;
        try {
            // 没有协商进度通道的连接（如测试玩家）仍可结算，不要每 tick 尝试发送被拒的包。
            // Settlement is independent of networking. Do not keep sending to connections without a progress channel.
            if (!player.connection.hasChannel(FurnaceProgressPayload.TYPE)) return;
            FurnaceProgressPayload.send(player, entries);
            if (entries.isEmpty()) forget(player);
            else sent.put(player.getUUID(), new Notice(player, List.copyOf(entries), tick, dimension));
        } catch (RuntimeException exception) {
            Craftable.LOGGER.debug("Furnace progress unavailable for {}", player.getUUID(), exception);
        }
    }

    private static Mode mode(ServerLevel level, TimedOrder order) {
        if (order.refund()) return Mode.REFUND;
        if (!order.processing()) return Mode.READY;
        if (level == null) return Mode.UNLOADED;
        var item = order.current();
        if (!FurnaceWorkstation.ticking(level, item.position())) return Mode.UNLOADED;
        if (item.capability() == WorkstationCapability.CAMPFIRE && !FurnaceWorkstation.litCampfire(level, item.position()))
            return Mode.EXTINGUISHED;
        if (!FurnaceWorkstation.idle(level, item.position())) return Mode.BUSY;
        return order.advancedAt(level.getServer().getTickCount()) ? Mode.RUNNING : Mode.UNLOADED;
    }

    private record Notice(ServerPlayer player, List<Entry> entries, int tick, ResourceLocation dimension) {
        boolean sameOrders(List<Entry> next) {
            if (entries.size() != next.size()) return false;
            for (int i = 0; i < entries.size(); i++) {
                Entry a = entries.get(i), b = next.get(i);
                if (!a.id().equals(b.id()) || a.mode() != b.mode() || a.station() != b.station()) return false;
            }
            return true;
        }
    }
}
