package org.craftablemc.craftable.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.netty.buffer.Unpooled;
import java.util.List;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.junit.jupiter.api.Test;

/** 清空消息必须可区分于损坏的列表。越界数量要在解码任何订单前拒绝。
 * Empty updates must remain distinct from malformed lists. Reject bad counts before reading any entries. */
class FurnaceProgressPayloadTest {
    @Test void emptyListClearsOnlyTheNamedDimension() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            var clear = new FurnaceProgressPayload(ResourceLocation.parse("test:away"), List.of());
            FurnaceProgressPayload.CODEC.encode(buffer, clear);
            assertEquals(clear, FurnaceProgressPayload.CODEC.decode(buffer));
            assertEquals(0, buffer.readableBytes());
        } finally {
            buffer.release();
        }
    }

    @Test void countMustBeBoundedBeforeReadingEntries() {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY, ConnectionType.OTHER);
        try {
            for (int bad : new int[] {-1, FurnaceProgressPayload.MAX_ENTRIES + 1, Integer.MAX_VALUE}) {
                buffer.clear();
                buffer.writeUtf("minecraft:overworld");
                buffer.writeVarInt(bad);
                assertThrows(IllegalArgumentException.class, () -> FurnaceProgressPayload.CODEC.decode(buffer));
            }
        } finally {
            buffer.release();
        }
    }
}
