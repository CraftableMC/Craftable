package org.craftablemc.craftable.network;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.network.PacketDistributor;
import org.craftablemc.craftable.Craftable;
import org.craftablemc.craftable.workstation.WorkstationCapability;

/** 一次替换玩家自己的有界订单列表。维度是接收者当前上下文，空列表清除显示。
 * Replace one player's bounded order list. The dimension is the recipient's context. An empty list clears the display. */
public record FurnaceProgressPayload(ResourceLocation dimension, List<Entry> entries) implements CustomPacketPayload {
    public static final int MAX_ENTRIES = 8;
    private static final int MAX_ID = 512;
    public enum Mode { RUNNING, UNLOADED, BUSY, READY, REFUND, EXTINGUISHED }

    // 只同步目标物品类型和加工能力。订单 ID 供选择使用，不发送工位位置、物品组件或执行凭证。
    // Only the target item type and capability describe the work. IDs support selection, never positions, components or authority.
    public record Entry(UUID id, Mode mode, int elapsed, int total, Item target, WorkstationCapability station) {
        public Entry {
            Objects.requireNonNull(id);
            Objects.requireNonNull(mode);
            Objects.requireNonNull(target);
            if (!station.timedProcessing() || elapsed < 0 || total <= 0 || elapsed > total
                    || (mode == Mode.READY) != (elapsed == total))
                throw new IllegalArgumentException("Invalid furnace progress");
        }
    }

    public FurnaceProgressPayload {
        if (dimension.toString().length() > MAX_ID || entries.size() > MAX_ENTRIES)
            throw new IllegalArgumentException("Oversized furnace progress");
        entries = List.copyOf(entries);
        var seen = new HashSet<UUID>();
        for (var entry : entries)
            if (!seen.add(entry.id())) throw new IllegalArgumentException("Duplicate progress entry");
    }

    public static final Type<FurnaceProgressPayload> TYPE = new Type<>(Craftable.id("furnace_progress"));
    public static final StreamCodec<RegistryFriendlyByteBuf, FurnaceProgressPayload> CODEC = CustomPacketPayload.codec(
            (payload, buffer) -> {
                buffer.writeUtf(payload.dimension().toString(), MAX_ID);
                buffer.writeVarInt(payload.entries().size());
                for (var entry : payload.entries()) {
                    buffer.writeUUID(entry.id());
                    buffer.writeEnum(entry.mode());
                    buffer.writeVarInt(entry.elapsed());
                    buffer.writeVarInt(entry.total());
                    // 超长物品名只省略目标提示，不能让一张订单阻断同包其他进度。
                    // An oversized item ID drops only the target label, never the other orders in this update.
                    String target = BuiltInRegistries.ITEM.getKey(entry.target()).toString();
                    buffer.writeUtf(target.length() <= MAX_ID ? target : "minecraft:air", MAX_ID);
                    buffer.writeEnum(entry.station());
                }
            },
            buffer -> {
                var dimension = ResourceLocation.parse(buffer.readUtf(MAX_ID));
                int size = buffer.readVarInt();
                if (size < 0 || size > MAX_ENTRIES) throw new IllegalArgumentException("Invalid furnace progress count");
                var entries = new ArrayList<Entry>(size);
                for (int i = 0; i < size; i++)
                    entries.add(new Entry(buffer.readUUID(), buffer.readEnum(Mode.class), buffer.readVarInt(),
                            buffer.readVarInt(), BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(buffer.readUtf(MAX_ID)))
                                    .orElseThrow(() -> new IllegalArgumentException("Unknown processing target")),
                            buffer.readEnum(WorkstationCapability.class)));
                return new FurnaceProgressPayload(dimension, entries);
            });

    public static void send(ServerPlayer player, List<Entry> entries) {
        PacketDistributor.sendToPlayer(player, new FurnaceProgressPayload(player.level().dimension().location(), entries));
    }

    @Override public Type<FurnaceProgressPayload> type() { return TYPE; }
}
