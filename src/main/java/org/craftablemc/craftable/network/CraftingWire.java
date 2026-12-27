package org.craftablemc.craftable.network;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.connection.ConnectionType;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.planner.CraftRequest;
import org.craftablemc.craftable.planner.PlanView;
import org.craftablemc.craftable.planner.SearchBudget;

/**
 * 详情、意图与浏览快照共用的显式有界编码；不提供任意对象图或资源端点解码。
 * Explicit bounded codecs shared by details, intent and browsing snapshots; no arbitrary object graphs or resource endpoint decoding.
 * 解码得到的结构只是数据；服务器仍须独立验证权限、版本、预算与最终事务。
 * Decoded structures are only data; the server must independently validate authority, versions, budgets and final transactions.
 * 内层独立编码缓冲区使用 OTHER 上下文；它不代表协商出的网络连接类型。
 * Independent inner codec buffers use the OTHER context; this is not the negotiated network connection type.
 */
public final class CraftingWire {
    static final int MAX_STACKS = 1280;
    static final int MAX_MISSING = 576;
    static final int MAX_DETAIL_BYTES = 65536;
    private CraftingWire() {}

    /** 临时缓冲区由此处释放；长度上限包含帧前缀空间。 / Release the temporary buffer here; the size cap reserves room for the frame prefix. */
    static void writeFrame(RegistryFriendlyByteBuf outer, java.util.function.Consumer<RegistryFriendlyByteBuf> encoder) {
        var body = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(1024, MAX_DETAIL_BYTES - 3), outer.registryAccess(), ConnectionType.OTHER);
        try { encoder.accept(body); outer.writeVarInt(body.readableBytes()); outer.writeBytes(body); }
        finally { body.release(); }
    }

    /** slice借用外层缓冲区，不单独释放；拒绝尾随字节防止部分解释。 / The slice borrows the outer buffer without separate release; trailing bytes fail closed. */
    static <T> T readFrame(RegistryFriendlyByteBuf outer, java.util.function.Function<RegistryFriendlyByteBuf, T> decoder) {
        var body = new RegistryFriendlyByteBuf(outer.readSlice(count(outer, MAX_DETAIL_BYTES - 3)), outer.registryAccess(), ConnectionType.OTHER);
        T result = decoder.apply(body);
        if (body.isReadable()) throw new IllegalArgumentException("Trailing action frame data");
        return result;
    }

    /**
     * 在解析或分配路线结构前限定长度。只支持默认组件、数量为一的普通材料；见证路径不解码不可信NBT/组件。
     * Length-delimit before parsing or allocating route structures. Only default-component, count-one ingredients are supported;
     * this execution-witness path never decodes untrusted NBT/components.
     */
    static void witness(RegistryFriendlyByteBuf outer, CraftPlan.Witness witness) {
        outer.writeBoolean(witness != null);
        if (witness == null) return;
        var body = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(1024, MAX_DETAIL_BYTES), outer.registryAccess(), ConnectionType.OTHER);
        try {
            body.writeUUID(witness.session()); body.writeVarLong(witness.recipes()); body.writeVarLong(witness.resources());
            body.writeVarInt(witness.steps().size());
            for (var step : witness.steps()) {
                body.writeUtf(step.recipe().toString(), 512); body.writeUtf(step.path(), 32);
                var inputs = step.inputs(); body.writeVarInt(inputs.size());
                for (int i = 0; i < inputs.size(); i++) {
                    var stack = inputs.get(i);
                    if (org.craftablemc.craftable.recipe.CraftingRecipes.protectedStack(stack))
                        throw new IllegalArgumentException("Unsupported witness components");
                    body.writeUtf(net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(), 512);
                    body.writeVarInt(step.origins().get(i)); body.writeUUID(step.references().get(i));
                }
            }
            outer.writeVarInt(body.readableBytes()); outer.writeBytes(body);
        } finally { body.release(); }
    }

    /** 见证仅绑定候选材料来源，不能把客户端物品转为真实服务端资源。 / A witness binds candidate input origins, never turns client items into server resources. */
    static CraftPlan.Witness witness(RegistryFriendlyByteBuf outer) {
        if (!outer.readBoolean()) return null;
        int length = count(outer, MAX_DETAIL_BYTES);
        var body = new RegistryFriendlyByteBuf(outer.readSlice(length), outer.registryAccess(), ConnectionType.OTHER);
        var session = body.readUUID(); long recipes = body.readVarLong(), resources = body.readVarLong();
        int size = count(body, SearchBudget.HARD_MAX_STEPS);
        var steps = new ArrayList<CraftPlan.WitnessStep>(size);
        for (int i = 0; i < size; i++) {
            var recipe = net.minecraft.resources.ResourceLocation.parse(body.readUtf(512));
            String path = body.readUtf(32);
            int slots = count(body, 9);
            if (slots != 4 && slots != 9) throw new IllegalArgumentException("Invalid witness grid");
            var inputs = new ArrayList<ItemStack>(slots);
            var origins = new ArrayList<Integer>(slots);
            var references = new ArrayList<java.util.UUID>(slots);
            for (int slot = 0; slot < slots; slot++) {
                var id = net.minecraft.resources.ResourceLocation.parse(body.readUtf(512));
                if (!net.minecraft.core.registries.BuiltInRegistries.ITEM.containsKey(id))
                    throw new IllegalArgumentException("Unknown witness item");
                inputs.add(new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(id)));
                origins.add(body.readVarInt()); references.add(body.readUUID());
            }
            steps.add(new CraftPlan.WitnessStep(recipe, path, inputs, origins, references));
        }
        if (body.isReadable()) throw new IllegalArgumentException("Trailing witness data");
        return new CraftPlan.Witness(session, recipes, resources, steps);
    }

    public static final int SNAPSHOT_BYTES = 4 * 1024 * 1024;
    public static final int SNAPSHOT_CHUNK_BYTES = 31 * 1024;
    public static final int SNAPSHOT_CHUNKS = (SNAPSHOT_BYTES + SNAPSHOT_CHUNK_BYTES - 1) / SNAPSHOT_CHUNK_BYTES;

    /**
     * 这是传输身份而非背包版本或执行租约；分配接收缓冲区前先校验头部，并防御性复制摘要。
     * Transport identity, not an inventory version or execution lease; validate before receive-buffer allocation and defensively copy the digest.
     */
    public record SnapshotHeader(java.util.UUID session, java.util.UUID transfer,
            long recipes, long resources, int bytes, int chunks, byte[] digest) {
        public SnapshotHeader {
            java.util.Objects.requireNonNull(session);
            java.util.Objects.requireNonNull(transfer);
            if (recipes < 0 || resources < 0 || bytes < 0 || bytes > SNAPSHOT_BYTES
                    || chunks != Math.max(1, (bytes + SNAPSHOT_CHUNK_BYTES - 1) / SNAPSHOT_CHUNK_BYTES)
                    || digest.length != 32) throw new IllegalArgumentException("Invalid snapshot header");
            digest = digest.clone();
        }
        @Override public byte[] digest() { return digest.clone(); }
    }

    /**
     * 客户端线程拥有的一次有界接收，仅以单调纳秒计时；重复或乱序分块不分配内存、不更改摘要、不延长停滞期限。
     * One client-thread-owned bounded receive measured only in monotonic nanoseconds; duplicate/out-of-order chunks neither allocate,
     * change the digest nor renew the no-progress deadline. TCP/NeoForge preserves message order.
     * TCP/NeoForge保持消息顺序；连接/视图失效时由调用方关闭，绝不把收到字节视为执行授权。
     * The caller closes on connection/view invalidation; received bytes are never execution authority.
     */
    public static final class SnapshotReceiver {
        private static final long TICK_NANOS = 50_000_000L;
        private static final long STALL_NANOS = 100 * TICK_NANOS;
        private final SnapshotHeader header;
        private final long started, duration;
        private final int retries;
        private final java.security.MessageDigest digest;
        private byte[] buffer;
        private int next;
        private long progressed;
        private boolean complete, closed, retryable, retryIssued;

        public SnapshotReceiver(SnapshotHeader header, long now) {
            this(header, now, now, 0);
        }

        private SnapshotReceiver(SnapshotHeader header, long started, long now, int retries) {
            this.header = java.util.Objects.requireNonNull(header);
            this.started = started;
            this.duration = (100L + 4L * header.chunks()) * TICK_NANOS;
            this.progressed = now;
            this.retries = retries;
            this.digest = sha256();
            this.buffer = new byte[header.bytes()];
        }

        public boolean accept(java.util.UUID session, java.util.UUID transfer, int index, byte[] data, long now) {
            // 所有身份/顺序/长度检查都要早于写入和progressed更新；无效分块不能给未完成缓存续命。
            // Identity/order/length checks precede writes and progressed updates; invalid chunks cannot prolong unfinished buffers.
            if (expired(now) || complete || !header.session().equals(session) || !header.transfer().equals(transfer)
                    || index != next || data.length != Math.min(SNAPSHOT_CHUNK_BYTES,
                            header.bytes() - next * SNAPSHOT_CHUNK_BYTES)) return false;
            // 分块计算摘要，避免最后一帧一次性散列4MiB。
            // Chunk-sized hashing avoids a whole 4 MiB hash on the last frame.
            System.arraycopy(data, 0, buffer, next * SNAPSHOT_CHUNK_BYTES, data.length);
            digest.update(data);
            next++;
            progressed = now;
            if (next == header.chunks()) {
                if (!java.security.MessageDigest.isEqual(digest.digest(), header.digest())) {
                    close();
                    return false;
                }
                complete = true;
            }
            return true;
        }

        public boolean expired(long now) {
            if (closed) return true;
            // 相减可跨nanoTime有符号回绕；倒退或非单调的测试时钟也按失败关闭。
            // Subtraction survives nanoTime's signed wraparound; a backwards/non-monotonic test clock also fails closed.
            long age = now - started, idle = now - progressed;
            if (age < 0 || idle < 0 || age >= duration || idle >= STALL_NANOS) {
                close();
                retryable = age >= 0 && age < duration && idle >= STALL_NANOS;
            }
            return closed;
        }

        /** 停滞可申请一次重同步，但总期限、取消和完整性失败都不能续命。
         * A stall may request one re-sync; the total deadline, cancellation and integrity failure never renew retention. */
        public boolean canRetry(long now) {
            expired(now);
            return retries == 0 && !retryIssued && !complete && (!closed || retryable)
                    && now - started >= 0 && now - started < duration;
        }

        /**
         * 最多一次重同步沿用原期限，不能延长；必须是相同内容，资源版本替换属于独立失效操作而非字节重试。
         * At most one re-sync reuses the original deadline without extending it; content must match.
         * A replacement resource version is a separately invalidated operation, not a retry of these bytes.
         */
        public SnapshotReceiver retry(SnapshotHeader replacement, long now) {
            if (retries != 0 || retryIssued || complete || closed && !retryable
                    || now - started < 0 || now - started >= duration
                    || !header.session().equals(replacement.session())
                    || header.recipes() != replacement.recipes() || header.resources() != replacement.resources()
                    || header.bytes() != replacement.bytes()
                    || !java.security.MessageDigest.isEqual(header.digest(), replacement.digest()))
                throw new IllegalStateException("Snapshot retry is not allowed");
            retryIssued = true;
            close();
            return new SnapshotReceiver(replacement, started, now, 1);
        }

        public boolean complete() { return complete && !closed; }
        public int receivedChunks() { return next; }
        public int bufferedBytes() { return buffer == null ? 0 : buffer.length; }

        /**
         * 完整性检查后才转移字节数组唯一所有权；调用方仍须解码、握手并检查独立租约。
         * Transfer sole byte-array ownership only after integrity checks; the caller must still decode, handshake and check the independent lease.
         */
        public byte[] take(long now) {
            if (expired(now) || !complete) throw new IllegalStateException("Snapshot is incomplete");
            var bytes = buffer;
            buffer = null;
            closed = true;
            return bytes;
        }

        /** 可重复调用，立即释放接收数组引用。 / Idempotently release the receive-array reference. */
        public void close() { buffer = null; closed = true; retryable = false; }
    }

    static java.security.MessageDigest sha256() {
        try { return java.security.MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    /**
     * 有界值编码不读取端点或权限回调；只有拥有会话的服务端代码可以选择已获准的输入值。
     * Bounded value encoding reads no endpoints or permission callbacks; only the owning server session may choose authorized input values.
     */
    public static byte[] snapshot(org.craftablemc.craftable.environment.BrowsingSnapshot value,
            net.minecraft.core.RegistryAccess registries) {
        var buffer = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(1024, SNAPSHOT_BYTES), registries, ConnectionType.OTHER);
        try {
            buffer.writeUUID(value.session());
            buffer.writeVarLong(value.recipes());
            buffer.writeVarLong(value.resources());
            buffer.writeBoolean(value.workbench());
            buffer.writeVarInt(value.furnaceMask());
            buffer.writeBoolean(value.limitedCrafting());
            buffer.writeVarInt(value.unlocked().size());
            for (var recipe : value.unlocked().stream().sorted(java.util.Comparator.comparing(Object::toString)).toList())
                buffer.writeUtf(recipe.toString(), 512);
            buffer.writeBoolean(value.allowDrops());
            buffer.writeVarInt(value.maxBatches());
            buffer.writeVarInt(value.maxPlanSteps());
            SettingsPayloads.writeDirectPreparation(buffer, value.directPreparation());
            buffer.writeBoolean(value.timeCompression());
            buffer.writeVarInt(value.maxFurnaceBatches());
            buffer.writeVarInt(value.inventoryMaximum());
            for (var stack : value.inventory()) ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, stack);
            buffer.writeVarInt(value.inputs().size());
            for (var source : value.inputs()) {
                buffer.writeUUID(source.reference());
                buffer.writeByte(source.inventorySlot());
                ItemStack.STREAM_CODEC.encode(buffer, source.stack());
            }
            var result = new byte[buffer.readableBytes()];
            buffer.readBytes(result);
            return result;
        } finally { buffer.release(); }
    }

    /** 同步与逐tick解码使用同一游标，调用方负责确认传输完整性。 / Synchronous/tick decoding share one cursor; the caller verifies transport integrity. */
    public static org.craftablemc.craftable.environment.BrowsingSnapshot snapshot(byte[] data,
            net.minecraft.core.RegistryAccess registries) {
        try (var decoder = new SnapshotDecoder(data, registries)) {
            while (!decoder.advance(Long.MAX_VALUE / 2)) { }
            return decoder.result();
        }
    }

    /**
     * 同步编解码与客户端tick共用游标；每次物品解码不可拆分，但不会在末块回调内一次解码全部4096个来源。
     * Synchronous decoding and client ticks share this cursor; each item-codec call is atomic,
     * but the last-chunk callback never decodes all 4096 sources at once.
     * buffer由此类独占并在完成、失败或取消时释放；result是脱离缓冲区的不可变快照。
     * This class solely owns/releases buffer on completion, failure or cancellation; result is an immutable snapshot detached from it.
     */
    public static final class SnapshotDecoder implements AutoCloseable {
        private enum Phase { HEADER, UNLOCKED_RECIPES, RULES, INVENTORY, SOURCES }
        private final RegistryFriendlyByteBuf buffer;
        private final java.util.Set<net.minecraft.resources.ResourceLocation> unlocked = new java.util.HashSet<>();
        private final List<ItemStack> inventory = new ArrayList<>(36);
        private final List<org.craftablemc.craftable.environment.BrowsingSnapshot.Input> inputs = new ArrayList<>();
        private java.util.UUID session;
        private long recipes, resources;
        private boolean workbench, limited, drops, timeCompression, closed;
        private org.craftablemc.craftable.config.DirectPreparationPolicy directPreparation;
        private Phase phase = Phase.HEADER;
        private int unlockCount, sourceCount, batches, steps, maximum, furnaceMask, furnaceBatches;
        private org.craftablemc.craftable.environment.BrowsingSnapshot result;

        public SnapshotDecoder(byte[] data, net.minecraft.core.RegistryAccess registries) {
            if (data.length > SNAPSHOT_BYTES) throw new IllegalArgumentException("Oversized browsing snapshot");
            buffer = new RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.wrappedBuffer(data), registries, ConnectionType.OTHER);
        }

        /** true表示完成；false保留游标等待下一片时间，不重新解码或续期。 / True means complete; false retains the cursor for another slice without restart or deadline renewal. */
        public boolean advance(long nanos) {
            if (result != null) return true;
            if (closed || nanos <= 0) throw new IllegalStateException("Invalid decoder slice");
            long start = System.nanoTime();
            try {
                do {
                    switch (phase) {
                        case HEADER -> {
                            session = buffer.readUUID(); recipes = buffer.readVarLong(); resources = buffer.readVarLong();
                            if (recipes < 0 || resources < 0) throw new IllegalArgumentException("Negative snapshot version");
                            workbench = buffer.readBoolean(); furnaceMask = buffer.readVarInt(); limited = buffer.readBoolean();
                            if ((furnaceMask & ~org.craftablemc.craftable.workstation.WorkstationCapability.PROCESSING_MASK) != 0)
                                throw new IllegalArgumentException("Invalid snapshot furnace capabilities");
                            unlockCount = count(buffer, org.craftablemc.craftable.environment.BrowsingSnapshot.MAX_UNLOCKED);
                            phase = Phase.UNLOCKED_RECIPES;
                        }
                        case UNLOCKED_RECIPES -> {
                            if (unlocked.size() < unlockCount) {
                                if (!unlocked.add(net.minecraft.resources.ResourceLocation.parse(buffer.readUtf(512))))
                                    throw new IllegalArgumentException("Duplicate recipe permission");
                            } else phase = Phase.RULES;
                        }
                        case RULES -> {
                            drops = buffer.readBoolean();
                            batches = count(buffer, CraftRequest.MAX_BATCHES);
                            steps = org.craftablemc.craftable.planner.SearchBudget.requireStepLimit(buffer.readVarInt());
                            directPreparation = SettingsPayloads.readDirectPreparation(buffer);
                            timeCompression = buffer.readBoolean();
                            furnaceBatches = count(buffer, org.craftablemc.craftable.config.CraftableServerConfig.MAX_MAX_FURNACE_BATCHES);
                            maximum = count(buffer, 99); phase = Phase.INVENTORY;
                        }
                        case INVENTORY -> {
                            if (inventory.size() < 36) inventory.add(ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer));
                            else { sourceCount = count(buffer, org.craftablemc.craftable.environment.BrowsingSnapshot.MAX_INPUTS); phase = Phase.SOURCES; }
                        }
                        case SOURCES -> {
                            if (inputs.size() < sourceCount) inputs.add(new org.craftablemc.craftable.environment.BrowsingSnapshot.Input(
                                    buffer.readUUID(), buffer.readByte(), ItemStack.STREAM_CODEC.decode(buffer)));
                            else {
                                // 只有完整解析且无尾随字节后才发布结果；中间集合永远不成为可用的浏览快照。
                                // Publish only after complete parsing with no trailing bytes; intermediate collections never become usable browsing snapshots.
                                if (buffer.isReadable()) throw new IllegalArgumentException("Trailing snapshot bytes");
                                result = new org.craftablemc.craftable.environment.BrowsingSnapshot(session, recipes, resources,
                                        workbench, limited, unlocked, drops, batches, steps, directPreparation, maximum, inventory, inputs,
                                        furnaceMask, timeCompression, furnaceBatches);
                                close(); return true;
                            }
                        }
                    }
                } while (System.nanoTime() - start < nanos);
                return false;
            } catch (RuntimeException failure) { close(); throw failure; }
        }
        public org.craftablemc.craftable.environment.BrowsingSnapshot result() {
            if (result == null) throw new IllegalStateException("Incomplete snapshot"); return result;
        }
        @Override public void close() { if (!closed) { closed = true; buffer.release(); } }
    }

    /** 分配集合前验证数量，负数或越界值绝不被截断为有效值。 / Validate counts before collection allocation; never clamp malformed values into validity. */
    static int count(RegistryFriendlyByteBuf buffer, int maximum) {
        int count = buffer.readVarInt();
        if (count < 0 || count > maximum) throw new IllegalArgumentException("Oversized crafting payload");
        return count;
    }

    static void stacks(RegistryFriendlyByteBuf buffer, List<ItemStack> stacks) {
        if (stacks.size() > MAX_STACKS) throw new IllegalArgumentException("Too many stacks");
        buffer.writeVarInt(stacks.size());
        for (var stack : stacks) ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, stack);
    }

    static List<ItemStack> stacks(RegistryFriendlyByteBuf buffer) {
        int count = count(buffer, MAX_STACKS);
        var stacks = new ArrayList<ItemStack>(count);
        for (int i = 0; i < count; i++) stacks.add(ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer));
        return stacks;
    }

    static void missing(RegistryFriendlyByteBuf buffer, List<CraftPlan.Missing> missing) {
        if (missing.size() > MAX_MISSING) throw new IllegalArgumentException("Too many deficits");
        buffer.writeVarInt(missing.size());
        for (var item : missing) {
            buffer.writeUtf(item.path(), 32);
            buffer.writeVarInt(item.count());
            stacks(buffer, item.alternatives());
        }
    }

    static List<CraftPlan.Missing> missing(RegistryFriendlyByteBuf buffer) {
        int count = count(buffer, MAX_MISSING);
        var result = new ArrayList<CraftPlan.Missing>(count);
        for (int i = 0; i < count; i++) {
            String path = buffer.readUtf(32);
            int amount = count(buffer, 65536);
            var options = stacks(buffer);
            if (options.size() > 16 || amount < 1) throw new IllegalArgumentException("Invalid deficit");
            result.add(new CraftPlan.Missing(path, options, amount));
        }
        return result;
    }

    static void request(RegistryFriendlyByteBuf buffer, CraftRequest request) {
        buffer.writeUtf(request.recipe().toString(), 512);
        buffer.writeVarInt(request.batches());
        buffer.writeBoolean(request.partial());
        buffer.writeBoolean(request.allowDrops());
        buffer.writeEnum(request.policy());
        buffer.writeVarInt(request.selections().size());
        request.selections().forEach((path, recipe) -> { buffer.writeUtf(path, 32); buffer.writeUtf(recipe.toString(), 512); });
        buffer.writeVarInt(request.inputs().size());
        request.inputs().forEach((key, item) -> {
            buffer.writeUtf(key.path(), 32);
            buffer.writeUtf(key.owner().toString(), 512);
            buffer.writeEnum(key.role());
            buffer.writeVarInt(key.slot());
            buffer.writeUtf(item.toString(), 512);
        });
    }

    static CraftRequest request(RegistryFriendlyByteBuf buffer) {
        var recipe = net.minecraft.resources.ResourceLocation.parse(buffer.readUtf(512));
        int batches = count(buffer, CraftRequest.MAX_BATCHES);
        boolean partial = buffer.readBoolean(), drops = buffer.readBoolean();
        var policy = buffer.readEnum(CraftRequest.PartialPolicy.class);
        int count = count(buffer, CraftRequest.MAX_SELECTIONS);
        var selections = new java.util.TreeMap<String, net.minecraft.resources.ResourceLocation>();
        for (int i = 0; i < count; i++) {
            if (selections.put(buffer.readUtf(32), net.minecraft.resources.ResourceLocation.parse(buffer.readUtf(512))) != null)
                throw new IllegalArgumentException("Duplicate selection");
        }
        int size = count(buffer, CraftRequest.MAX_INPUTS);
        var inputs = new java.util.HashMap<CraftRequest.InputKey, net.minecraft.resources.ResourceLocation>();
        for (int i = 0; i < size; i++) {
            var path = buffer.readUtf(32);
            var owner = net.minecraft.resources.ResourceLocation.parse(buffer.readUtf(512));
            var key = new CraftRequest.InputKey(path, owner, buffer.readEnum(CraftRequest.Role.class), buffer.readVarInt());
            if (inputs.put(key, net.minecraft.resources.ResourceLocation.parse(buffer.readUtf(512))) != null)
                throw new IllegalArgumentException("Duplicate input selector");
        }
        return new CraftRequest(recipe, batches, partial, drops, policy, selections, inputs);
    }

    static void view(RegistryFriendlyByteBuf buffer, PlanView view) {
        buffer.writeEnum(view.code());
        buffer.writeBoolean(view.workbench());
        buffer.writeBoolean(view.complete());
        buffer.writeVarInt(view.completedBatches());
        buffer.writeVarInt(view.nodes().size());
        for (var node : view.nodes()) {
            buffer.writeUtf(node.path(), 32);
            stacks(buffer, node.needs());
            stacks(buffer, node.made());
            buffer.writeVarInt(node.recipes().size());
            node.recipes().forEach(buffer::writeResourceLocation);
            buffer.writeBoolean(node.explanation());
            buffer.writeBoolean(node.alternatives());
            buffer.writeUtf(node.reference(), 32);
            buffer.writeVarInt(node.toProduce());
            if (node.toProduce() > 0 && node.reference().isEmpty()) {
                // 引用已校验需求的物品和组件，整批只额外发送索引和预计数量。
                // Reuse the validated demand's item and components. Only the index and batch count travel again.
                var estimated = node.estimated();
                buffer.writeVarInt(node.demandIndex(estimated));
                buffer.writeVarInt(estimated.getCount());
            }
            buffer.writeBoolean(node.fuel() != null);
            if (node.fuel() != null) {
                stacks(buffer, node.fuel().stock());
                ItemStack.OPTIONAL_STREAM_CODEC.encode(buffer, node.fuel().shortage());
            }
        }
        buffer.writeVarInt(view.operations().size());
        for (var step : view.operations()) {
            buffer.writeResourceLocation(step.recipe());
            buffer.writeUtf(step.path(), 32);
            stacks(buffer, step.inputs());
            ItemStack.STREAM_CODEC.encode(buffer, step.output());
            stacks(buffer, step.remainders());
            step.inputOrigins().forEach(buffer::writeVarInt);
        }
        stacks(buffer, view.consumed());
        stacks(buffer, view.primary());
        stacks(buffer, view.surplus());
        stacks(buffer, view.drops());
        missing(buffer, view.missing());
    }

    static PlanView view(RegistryFriendlyByteBuf buffer) {
        var code = buffer.readEnum(org.craftablemc.craftable.api.CraftingResultCode.class);
        boolean workbench = buffer.readBoolean(), complete = buffer.readBoolean();
        int completed = count(buffer, CraftRequest.MAX_BATCHES);
        int size = count(buffer, PlanView.MAX_NODES);
        var nodes = new ArrayList<PlanView.Node>(size);
        for (int i = 0; i < size; i++) {
            String path = buffer.readUtf(32);
            var needs = stacks(buffer);
            var made = stacks(buffer);
            int recipes = count(buffer, 16);
            var ids = new ArrayList<net.minecraft.resources.ResourceLocation>(recipes);
            for (int j = 0; j < recipes; j++) ids.add(buffer.readResourceLocation());
            boolean explanation = buffer.readBoolean(), alternatives = buffer.readBoolean();
            String reference = buffer.readUtf(32);
            int toProduce = count(buffer, SearchBudget.HARD_MAX_STEPS);
            var estimated = ItemStack.EMPTY;
            if (toProduce > 0 && reference.isEmpty()) {
                int index = count(buffer, needs.size() - 1);
                estimated = needs.get(index).copyWithCount(count(buffer, PlanView.MAX_ESTIMATED_OUTPUT));
            }
            var fuel = buffer.readBoolean() ? new PlanView.FuelPreview(stacks(buffer),
                    ItemStack.OPTIONAL_STREAM_CODEC.decode(buffer)) : null;
            nodes.add(new PlanView.Node(path, needs, made, ids, explanation, alternatives, reference, estimated, toProduce, fuel));
        }
        size = count(buffer, SearchBudget.HARD_MAX_STEPS);
        var operations = new ArrayList<PlanView.Operation>(size);
        for (int i = 0; i < size; i++) {
            var recipe = buffer.readResourceLocation();
            String path = buffer.readUtf(32);
            var inputs = stacks(buffer);
            if (inputs.size() > 9) throw new IllegalArgumentException("Oversized display grid");
            var output = ItemStack.STREAM_CODEC.decode(buffer);
            var remainders = stacks(buffer);
            var origins = new ArrayList<Integer>(inputs.size());
            for (int j = 0; j < inputs.size(); j++) origins.add(buffer.readVarInt());
            operations.add(new PlanView.Operation(recipe, path, inputs, output, remainders, origins));
        }
        return new PlanView(code, workbench, complete, completed, nodes, operations,
                stacks(buffer), stacks(buffer), stacks(buffer), stacks(buffer), missing(buffer));
    }

    static void choices(RegistryFriendlyByteBuf buffer, PlanView.Choices choices) {
        buffer.writeBoolean(choices.truncated());
        buffer.writeVarInt(choices.candidates().size());
        for (var candidate : choices.candidates()) {
            buffer.writeResourceLocation(candidate.recipe());
            ItemStack.STREAM_CODEC.encode(buffer, candidate.output());
            buffer.writeVarInt(candidate.gridSize());
            buffer.writeBoolean(candidate.rejection() != null);
            if (candidate.rejection() != null) buffer.writeEnum(candidate.rejection());
        }
    }

    static PlanView.Choices choices(RegistryFriendlyByteBuf buffer) {
        boolean truncated = buffer.readBoolean();
        int count = count(buffer, 16);
        var choices = new ArrayList<PlanView.Candidate>(count);
        for (int i = 0; i < count; i++) choices.add(new PlanView.Candidate(buffer.readResourceLocation(),
                ItemStack.STREAM_CODEC.decode(buffer), buffer.readVarInt(), buffer.readBoolean()
                        ? buffer.readEnum(org.craftablemc.craftable.api.CraftingResultCode.class) : null));
        return new PlanView.Choices(choices, truncated);
    }
}
