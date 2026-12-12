package org.craftablemc.craftable.planner;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 精确的小型资源模型用来区分有限增产、可重复增长见证和无种子；副产物属于模型夹具。
 * A small exact resource fixture distinguishes finite growth, a repeatable growth witness, and missing seeds.
 * The byproduct is part of this model fixture. */
class CyclicProductionModelTest {
    private static final Materials SPREAD_INPUT = new Materials(2, 2, 0, 0);
    private static final Operation SPREAD = new Operation(SPREAD_INPUT, new Materials(0, 0, 4, 0));
    private static final Operation SPREAD_WITH_BYPRODUCT = new Operation(SPREAD_INPUT, new Materials(0, 0, 4, 1));
    private static final Operation RESTORE_DIRT =
            new Operation(new Materials(0, 0, 1, 0), new Materials(1, 0, 0, 0));
    private static final Operation RESTORE_GRAVEL =
            new Operation(new Materials(0, 0, 1, 0), new Materials(0, 1, 0, 0));

    @Test
    void spendingGravelGrowsDirtOnlyToTheFiniteBound() {
        var initial = new Materials(2, 4, 0, 0);
        var operations = List.of(SPREAD, RESTORE_DIRT);
        var pending = new ArrayDeque<Materials>();
        var reached = new HashSet<Materials>();
        pending.add(initial);
        reached.add(initial);
        while (!pending.isEmpty()) {
            var state = pending.remove();
            for (var operation : operations) {
                if (operation.enabled(state)) {
                    var next = operation.apply(state);
                    assertEquals(initial.baseCount(), next.baseCount(), "The finite fixture should conserve base stock");
                    assertEquals(0, next.byproducts(), "No byproduct participates in finite-state enumeration");
                    if (reached.add(next)) pending.add(next);
                }
            }
        }
        assertEquals(6, reached.stream().mapToInt(Materials::dirt).max().orElseThrow());
        assertTrue(reached.contains(new Materials(6, 0, 0, 0)));
    }

    @Test
    void repeatableCycleGrowsTheByproductButConservesTheBaseMaterials() {
        var initial = new Materials(2, 2, 0, 0);
        var cycle = List.of(SPREAD_WITH_BYPRODUCT, RESTORE_DIRT, RESTORE_DIRT, RESTORE_GRAVEL, RESTORE_GRAVEL);
        var state = initial;
        for (var operation : cycle) {
            // 每个变换都守恒，因此不论执行顺序，砂土都不可能超过初始的四份基材。
            // Every transition preserves base stock, bounding coarse dirt by the starting total in any order.
            assertEquals(operation.input().baseCount(), operation.output().baseCount());
            assertTrue(operation.enabled(state), "The witness must execute in order from real seed stock");
            state = operation.apply(state);
        }
        // 回到同一组基材并多交付副产物，证明该顺序能继续执行。
        // Restoring the exact base stock with positive byproduct certifies the same enabled sequence can repeat.
        assertEquals(new Materials(2, 2, 0, 1), state);
        assertEquals(new Materials(0, 0, 4, 1), SPREAD_WITH_BYPRODUCT.apply(initial));
    }

    @Test
    void recyclingBothInputsCannotStartWithGravelAlone() {
        var initial = new Materials(0, 8, 0, 0);
        for (var operation : List.of(SPREAD_WITH_BYPRODUCT, RESTORE_DIRT, RESTORE_GRAVEL)) {
            assertFalse(operation.enabled(initial), "The seedless state must have no enabled first step");
        }
    }

    private record Materials(int dirt, int gravel, int coarseDirt, int byproducts) {
        int baseCount() { return dirt + gravel + coarseDirt; }
    }

    private record Operation(Materials input, Materials output) {
        boolean enabled(Materials state) {
            return state.dirt() >= input.dirt() && state.gravel() >= input.gravel()
                    && state.coarseDirt() >= input.coarseDirt() && state.byproducts() >= input.byproducts();
        }

        Materials apply(Materials state) {
            if (!enabled(state)) throw new IllegalArgumentException("Insufficient stock");
            return new Materials(state.dirt() - input.dirt() + output.dirt(),
                    state.gravel() - input.gravel() + output.gravel(),
                    state.coarseDirt() - input.coarseDirt() + output.coarseDirt(),
                    state.byproducts() - input.byproducts() + output.byproducts());
        }
    }
}
