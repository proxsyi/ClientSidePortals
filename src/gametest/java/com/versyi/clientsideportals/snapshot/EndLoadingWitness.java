package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.transition.PortalTransitions.EndLoadingPhase;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;

/** Records the first real extraction decisions; never changes native readiness or timing. */
public final class EndLoadingWitness {
    private static final int EARLY_SAMPLE_LIMIT = 12;
    private static ResourceKey<Level> destination;
    private static final ArrayList<String> EARLY = new ArrayList<>();
    private static final EnumMap<EndLoadingPhase, Integer> BACKGROUND = new EnumMap<>(EndLoadingPhase.class);
    private static final EnumMap<EndLoadingPhase, Integer> FOREGROUND = new EnumMap<>(EndLoadingPhase.class);
    private static int mismatches;
    private static long commitsAtStart, rejectedAtStart, framesAtStart;

    private EndLoadingWitness() {}

    static synchronized void begin(ResourceKey<Level> target) {
        destination = target;
        EARLY.clear();
        BACKGROUND.clear();
        FOREGROUND.clear();
        mismatches = 0;
        commitsAtStart = PortalTransitions.endSnapshotCommitCount();
        rejectedAtStart = PortalTransitions.rejectedArrivalCount();
        framesAtStart = PortalTransitions.endSnapshotFrameCount();
    }

    public static synchronized void observe(ResourceKey<Level> target, EndLoadingPhase phase,
                                             boolean foreground, boolean replaced) {
        if (destination == null || !destination.equals(target)) return;
        if (EARLY.size() < EARLY_SAMPLE_LIMIT)
            EARLY.add((foreground ? "foreground " : "background ") + phase + " replaced=" + replaced);
        (foreground ? FOREGROUND : BACKGROUND).merge(phase, 1, Integer::sum);
        if (replaced != (phase == EndLoadingPhase.COVERED)) mismatches++;
    }

    static synchronized void finish(String label) {
        destination = null;
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                "{}: first extraction decisions={}, background={}, foreground={}, retained={}, rejected={}, drawn={}",
                label, List.copyOf(EARLY), BACKGROUND, FOREGROUND,
                PortalTransitions.endSnapshotCommitCount() - commitsAtStart,
                PortalTransitions.rejectedArrivalCount() - rejectedAtStart,
                PortalTransitions.endSnapshotFrameCount() - framesAtStart);
        if (mismatches != 0)
            throw new AssertionError(label + " replaced native UI without a confirmed frame, or left native UI over one: "
                    + mismatches + " mismatches");
    }
}
