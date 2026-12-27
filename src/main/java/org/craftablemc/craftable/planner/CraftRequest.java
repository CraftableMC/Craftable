package org.craftablemc.craftable.planner;

import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Pattern;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceLocation;

/** 有界玩家意图；规范化后的选择不可变，绝不是客户端提供的背包操作列表。
 * Bounded player intent; normalized selections are immutable, never client-supplied inventory operations. */
public record CraftRequest(ResourceLocation recipe, int batches, boolean partial, boolean allowDrops,
        PartialPolicy policy, Map<String, ResourceLocation> selections, Map<InputKey, ResourceLocation> inputs) {
    public static final int MAX_BATCHES = 64;
    public static final int MAX_SELECTIONS = 32;
    public static final int MAX_INPUTS = 32;
    private static final Pattern DEMAND = Pattern.compile("0(?:\\.[0-8]){0,12}");

    /** 每个用途独立编号。同一路径的各批共用燃料选择，追加的实物燃料不占新的意图槽。
     * Slots are local to their role. All batches at a path share a fuel choice, regardless of the number of fuel items added. */
    public enum Role { FUEL }

    public record InputKey(String path, ResourceLocation owner, Role role, int slot) {
        public InputKey {
            Objects.requireNonNull(owner);
            if (role != Role.FUEL || slot != 0 || !DEMAND.matcher(path).matches())
                throw new IllegalArgumentException("Invalid input selector");
        }

        public static InputKey fuel(String path, ResourceLocation owner) {
            return new InputKey(path, owner, Role.FUEL, 0);
        }
    }

    public CraftRequest(ResourceLocation recipe, int batches, boolean partial, boolean allowDrops,
            PartialPolicy policy, Map<String, ResourceLocation> selections) {
        this(recipe, batches, partial, allowDrops, policy, selections, Map.of());
    }

    public CraftRequest {
        Objects.requireNonNull(recipe);
        Objects.requireNonNull(policy);
        if (batches < 1 || batches > MAX_BATCHES || selections.size() > MAX_SELECTIONS || inputs.size() > MAX_INPUTS) {
            throw new IllegalArgumentException("Craft request exceeds limits");
        }
        for (var entry : selections.entrySet()) {
            if (entry.getKey().equals("0") || !DEMAND.matcher(entry.getKey()).matches()) {
                throw new IllegalArgumentException("Invalid demand path");
            }
            Objects.requireNonNull(entry.getValue());
        }
        selections = selections.isEmpty() ? Map.of() : java.util.Collections.unmodifiableMap(new TreeMap<>(selections));
        inputs = Map.copyOf(inputs);
        // 祖先做法变了，同一串槽号可能指向另一件事。目录还会逐级核对真实投入与产物。
        // Slot paths can be reused by a different ancestor. The catalog also checks each actual input/output link.
        for (var key : inputs.keySet()) {
            var path = key.path();
            if (!key.owner().equals(path.equals("0") ? recipe : selections.get(path)))
                throw new IllegalArgumentException("Input selector does not match its recipe");
            for (int dot = path.indexOf('.', 2); dot >= 0; dot = path.indexOf('.', dot + 1)) {
                if (!selections.containsKey(path.substring(0, dot)))
                    throw new IllegalArgumentException("Unbound input ancestor");
            }
        }
    }

    @Nullable public ResourceLocation fuel(String path, ResourceLocation owner) {
        return inputs.isEmpty() ? null : inputs.get(InputKey.fuel(path, owner));
    }

    public static CraftRequest one(ResourceLocation recipe) {
        return new CraftRequest(recipe, 1, false, false, PartialPolicy.EXPLICIT_SAFE, Map.of());
    }

    public CraftRequest withBatches(int count) {
        if (count == batches) return this;
        return new CraftRequest(recipe, count, partial, allowDrops, policy, selections, inputs);
    }

    public CraftRequest withPartial(boolean value) {
        if (value == partial) return this;
        return new CraftRequest(recipe, batches, value, allowDrops, policy, selections, inputs);
    }

    public enum PartialPolicy {
        // 收紧顺序须显式表达，不能按枚举序号推导：WHITELIST 比 EXPLICIT_SAFE 更严格。
        // Restriction order is explicit, never inferred from enum ordinals:
        // WHITELIST is stricter than EXPLICIT_SAFE.
        NEVER, CONFIRM, EXPLICIT_SAFE, WHITELIST;

        /** 求两种偏好的较严交集；任何调用方向均不能放宽世界限制。
         * Return the stricter intersection; neither call direction may relax a world restriction. */
        public PartialPolicy restrict(PartialPolicy other) {
            Objects.requireNonNull(other, "other");
            if (this == NEVER || other == NEVER) return NEVER;
            if (this == CONFIRM || other == CONFIRM) return CONFIRM;
            if (this == WHITELIST || other == WHITELIST) return WHITELIST;
            return EXPLICIT_SAFE;
        }
    }
}
