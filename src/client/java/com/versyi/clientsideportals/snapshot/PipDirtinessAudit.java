package com.versyi.clientsideportals.snapshot;

import net.fabricmc.loader.api.FabricLoader;

import java.util.EnumMap;

/** Counts why the unchanged renderer rejects a cache hit, not how to override it. */
final class PipDirtinessAudit {
    static final boolean ON = PipPerfCounters.ON && Boolean.getBoolean("clientSidePortals.testPipDirtinessAudit")
            && FabricLoader.getInstance().isDevelopmentEnvironment();

    enum Reason { HIT, COLD, PREVIOUS_NESTED, GRAPH, PROJECTILE, WEATHER, PROPS, DISTANCE, LIGHT, ATMOSPHERE,
        POSE, MESH, SCISSOR, AGE_ONLY }
    enum AgeRisk { ATLAS, SKY, CLOCK, WEATHER, PROPS, CHEST, PROJECTILE, FRAME_DECORATION, DESCENDANT, SHADER, NOT_PROVEN }
    enum Branch { FIRST, VIEW, EXTENT, MESH, ENVIRONMENT, ATLAS_OR_TIMED_EFFECT, CHILD }

    private static final EnumMap<Reason, Integer> ROOT = new EnumMap<>(Reason.class);
    private static final EnumMap<AgeRisk, Integer> AGE = new EnumMap<>(AgeRisk.class);
    private static final EnumMap<Branch, Integer> BRANCH = new EnumMap<>(Branch.class);

    private PipDirtinessAudit() {}

    static void root(Reason reason) { ROOT.merge(reason, 1, Integer::sum); }
    static void ageRisk(AgeRisk blocker, boolean present) { if (present) AGE.merge(blocker, 1, Integer::sum); }
    static void branch(Branch reason, boolean present) { if (present) BRANCH.merge(reason, 1, Integer::sum); }

    static void reset() {
        ROOT.clear();
        AGE.clear();
        BRANCH.clear();
    }

    static String summary() {
        return "root=" + ROOT + ", age-only-proof-blockers(overlap)=" + AGE + ", branch-dirtiness(overlap)=" + BRANCH;
    }
}
