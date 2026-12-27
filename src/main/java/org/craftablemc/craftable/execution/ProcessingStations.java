package org.craftablemc.craftable.execution;

import java.util.EnumMap;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.server.level.ServerPlayer;
import org.craftablemc.craftable.api.CraftingResultCode;
import org.craftablemc.craftable.environment.EnvironmentSnapshot;
import org.craftablemc.craftable.planner.CraftPlan;
import org.craftablemc.craftable.recipe.CraftingRecipes;
import org.craftablemc.craftable.recipe.FurnaceRecipe;
import org.craftablemc.craftable.workstation.WorkstationCapability;
import org.craftablemc.craftable.workstation.WorkstationEndpoint;
import org.craftablemc.craftable.workstation.WorkstationEndpoint.Availability;

/** 扫描限定候选，订单只会进一步收紧资格。预览不绑定工位。
 * Scans bound the candidates. Reservations only restrict access, and previews never reserve a station. */
final class ProcessingStations {
    private ProcessingStations() {}

    static Availability availability(ServerPlayer player, WorkstationEndpoint station) {
        var nativeState = station.availability(player);
        return nativeState == Availability.AVAILABLE && FurnaceJobs.reserved(player, station)
                ? Availability.INACTIVE : nativeState;
    }

    static int unavailableMask(ServerPlayer player, EnvironmentSnapshot snapshot) {
        return snapshot.inactiveStations() | busyMask(player, snapshot.workstations());
    }

    static int busyMask(ServerPlayer player, List<WorkstationEndpoint> stations) {
        return inspect(player, stations, WorkstationCapability.TIMED_MASK, null);
    }

    // 预览只收集状态，提交才记住具体端点。只要找到一台可用工位，同类的忙碌标记便失效。
    // Previews collect status only. Commit also keeps the first usable peer, which wins over any busy peers.
    private static int inspect(ServerPlayer player, List<WorkstationEndpoint> candidates, int remaining,
            @Nullable EnumMap<WorkstationCapability, WorkstationEndpoint> chosen) {
        int busy = 0;
        for (var endpoint : candidates) {
            int bit = endpoint.capability().bit();
            if ((remaining & bit) == 0) continue;
            switch (availability(player, endpoint)) {
                case AVAILABLE -> {
                    if (chosen != null) chosen.put(endpoint.capability(), endpoint);
                    remaining &= ~bit;
                }
                case INACTIVE -> busy |= bit;
                case HIDDEN -> { }
            }
            if (remaining == 0) break;
        }
        return busy & remaining;
    }

    /** 同单同能力复用一台。提交时对具体实体复验，不能临时换到同坐标的新工位。
     * Reuse one endpoint per capability in this order. Recheck its identity at commit, never substitute a replacement. */
    static CraftingResultCode select(ServerPlayer player, CraftPlan plan, EnvironmentSnapshot snapshot,
            EnumMap<WorkstationCapability, WorkstationEndpoint> stations, List<FurnaceJobs.Work> work) {
        for (var step : plan.steps()) {
            if (step.gridSize() != 1) continue;
            var station = CraftingRecipes.processingStation(step.recipe().value());
            if (station == null) return CraftingResultCode.ENVIRONMENT_CHANGED;
            var selected = stations.get(station);
            if (selected == null) {
                int busy = snapshot.inactiveStations() | inspect(player, snapshot.workstations(), station.bit(), stations);
                selected = stations.get(station);
                if (selected == null) return (busy & station.bit()) != 0
                        ? CraftingResultCode.FURNACE_BUSY : CraftingResultCode.ENVIRONMENT_CHANGED;
            }
            var furnace = FurnaceRecipe.of(step.recipe().value());
            if (furnace != null) work.add(new FurnaceJobs.Work(selected.position(), station, furnace.ticks()));
        }
        return null;
    }
}
