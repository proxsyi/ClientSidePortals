package com.versyi.clientsideportals.snapshot;

import com.versyi.clientsideportals.transition.PortalTransitions;
import com.versyi.clientsideportals.transition.PortalTransitions.EndLoadingPhase;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Screenshot;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Records the first real extraction decisions; never changes native readiness or timing. */
public final class EndLoadingWitness {
    private static final int EARLY_SAMPLE_LIMIT = 12;
    private static ResourceKey<Level> destination;
    private static final ArrayList<String> EARLY = new ArrayList<>();
    private static final EnumMap<EndLoadingPhase, Integer> BACKGROUND = new EnumMap<>(EndLoadingPhase.class);
    private static final EnumMap<EndLoadingPhase, Integer> FOREGROUND = new EnumMap<>(EndLoadingPhase.class);
    private static int mismatches;
    private static long commitsAtStart, rejectedAtStart, framesAtStart;
    private static long cycle, framesBeforeExtraction, firstProductionCycle;
    private static long firstLoadingCycle, firstWaitingForFrameCycle, firstCoveredCycle, firstBridgeCycle;
    private static long copyAtStart, presentationsAtStart;
    private static EndLoadingPhase backgroundInCycle;
    private static boolean gameplayInDestination;
    private static long lastBridgeCycle, firstDestinationCycle;
    private static final ArrayList<CompletableFuture<int[]>> BRIDGE_PIXELS = new ArrayList<>(2);
    private static CompletableFuture<int[]> lastRealSource, firstDestination;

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
        copyAtStart = PortalTransitions.endSourceBridgeCopyCount();
        presentationsAtStart = PortalTransitions.endSourceBridgePresentationCount();
        lastRealSource = firstDestination = null;
        BRIDGE_PIXELS.clear();
        lastBridgeCycle = firstDestinationCycle = -1;
        backgroundInCycle = null;
        cycle = 0;
        framesBeforeExtraction = framesAtStart;
        firstProductionCycle = firstLoadingCycle = firstWaitingForFrameCycle = firstCoveredCycle = firstBridgeCycle = -1;
    }

    /** Separate GUI extraction from the later world render of the same cycle. */
    public static synchronized void beforeExtraction(ResourceKey<Level> level, boolean gameplay) {
        if (destination == null) return;
        cycle++;
        gameplayInDestination = gameplay && destination.equals(level);
        backgroundInCycle = null;
        framesBeforeExtraction = PortalTransitions.endSnapshotFrameCount();
    }

    public static synchronized void afterRender(RenderTarget renderedHost) {
        if (destination == null) return;
        boolean producedThisCycle = PortalTransitions.endSnapshotFrameCount() > framesBeforeExtraction;
        if (lastRealSource != null && backgroundInCycle == EndLoadingPhase.SOURCE_CONTINUITY) {
            lastBridgeCycle = cycle;
            if (BRIDGE_PIXELS.size() < 2) BRIDGE_PIXELS.add(sample(renderedHost));
        }
        // The stock loading screen can close after the producer, without ever
        // extracting another GUI. Accept only the next actual gameplay render
        // in the destination, with its own packet-confirmed render submission.
        boolean authenticGameplay = gameplayInDestination && producedThisCycle;
        if (lastRealSource != null && firstDestination == null
                && (backgroundInCycle == EndLoadingPhase.COVERED || authenticGameplay)) {
            firstDestinationCycle = cycle;
            firstDestination = sample(renderedHost);
        }
        if (firstProductionCycle >= 0 || !producedThisCycle) return;
        firstProductionCycle = cycle;
        if (EARLY.size() < EARLY_SAMPLE_LIMIT)
            EARLY.add("cycle=" + cycle + " render completed first End snapshot submission");
    }

    public static synchronized void captureAcceptedSource(RenderTarget sourceHost) {
        if (destination != null && lastRealSource == null) lastRealSource = sample(sourceHost);
    }

    private static CompletableFuture<int[]> sample(RenderTarget target) {
        var future = new CompletableFuture<int[]>();
        Screenshot.takeScreenshot(target, image -> {
            try (image) {
                int[] pixels = new int[8 * 8];
                for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++) {
                    // Skip HUD edges and avoid the crosshair center.
                    int px = (x + 2) * image.getWidth() / 11;
                    int py = (y + 2) * image.getHeight() / 11;
                    pixels[y * 8 + x] = image.getPixel(px, py);
                }
                future.complete(pixels);
            } catch (RuntimeException failure) {
                future.completeExceptionally(failure);
            }
        });
        return future;
    }

    static synchronized boolean pixelProofDone() {
        return lastRealSource == null || (lastRealSource.isDone() && !BRIDGE_PIXELS.isEmpty()
                && BRIDGE_PIXELS.stream().allMatch(CompletableFuture::isDone)
                && firstDestination != null && firstDestination.isDone());
    }

    public static synchronized void observe(ResourceKey<Level> target, EndLoadingPhase phase,
                                             boolean foreground, boolean replaced) {
        if (destination == null || !destination.equals(target)) return;
        if (firstLoadingCycle < 0) firstLoadingCycle = cycle;
        if (phase == EndLoadingPhase.AWAITING_FRAME && firstWaitingForFrameCycle < 0)
            firstWaitingForFrameCycle = cycle;
        if (!foreground && replaced) backgroundInCycle = phase;
        if (phase == EndLoadingPhase.COVERED && firstCoveredCycle < 0) firstCoveredCycle = cycle;
        if (phase == EndLoadingPhase.SOURCE_CONTINUITY && firstBridgeCycle < 0) firstBridgeCycle = cycle;
        if (EARLY.size() < EARLY_SAMPLE_LIMIT)
            EARLY.add("cycle=" + cycle + (foreground ? " foreground " : " background ")
                    + phase + " replaced=" + replaced
                    + " submittedBeforeExtraction=" + (framesBeforeExtraction - framesAtStart));
        (foreground ? FOREGROUND : BACKGROUND).merge(phase, 1, Integer::sum);
        if (replaced != (phase == EndLoadingPhase.COVERED || phase == EndLoadingPhase.SOURCE_CONTINUITY))
            mismatches++;
    }

    static synchronized void finish(String label) {
        finish(label, false);
    }

    static synchronized void finish(String label, boolean expectPositiveBridge) {
        destination = null;
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                "{}: first extraction decisions={}, background={}, foreground={}, retained={}, rejected={}, drawn={}, "
                        + "firstLoadingCycle={}, firstAwaitingFrameCycle={}, firstSubmissionCycle={}, firstCoveredCycle={}, firstDestinationCycle={}",
                label, List.copyOf(EARLY), BACKGROUND, FOREGROUND,
                PortalTransitions.endSnapshotCommitCount() - commitsAtStart,
                PortalTransitions.rejectedArrivalCount() - rejectedAtStart,
                PortalTransitions.endSnapshotFrameCount() - framesAtStart,
                firstLoadingCycle, firstWaitingForFrameCycle, firstProductionCycle, firstCoveredCycle, firstDestinationCycle);
        if (mismatches != 0)
            throw new AssertionError(label + " replaced native UI without a submitted destination or queued source, "
                    + "or left native UI over one: " + mismatches + " mismatches");
        long copies = PortalTransitions.endSourceBridgeCopyCount() - copyAtStart;
        long presented = PortalTransitions.endSourceBridgePresentationCount() - presentationsAtStart;
        if (!expectPositiveBridge) {
            if (copies != 0 || presented != 0 || firstBridgeCycle >= 0)
                throw new AssertionError(label + " bridged an unknown or changed route");
            return;
        }
        if (copies != 1 || presented < 1 || presented > 2
                || BACKGROUND.getOrDefault(EndLoadingPhase.SOURCE_CONTINUITY, 0) != presented
                || FOREGROUND.getOrDefault(EndLoadingPhase.SOURCE_CONTINUITY, 0) != presented
                || firstLoadingCycle != firstBridgeCycle || lastBridgeCycle - firstBridgeCycle + 1 != presented
                || firstDestinationCycle != lastBridgeCycle + 1
                || firstProductionCycle <= 0 || firstDestinationCycle < firstProductionCycle)
            throw new AssertionError(label + " wrong physical bridge/producer sequence: copies=" + copies
                    + " presented=" + presented + " bridge=" + firstBridgeCycle + ".." + lastBridgeCycle
                    + " covered=" + firstCoveredCycle + " destination=" + firstDestinationCycle);
        for (var phase : List.of(EndLoadingPhase.NO_MATCHING_HOLD, EndLoadingPhase.AWAITING_POSE,
                EndLoadingPhase.AWAITING_FRAME)) {
            if (BACKGROUND.containsKey(phase) || FOREGROUND.containsKey(phase))
                throw new AssertionError(label + " showed a native loading background or label over a proven bridge: " + phase);
        }
        if (lastRealSource == null || BRIDGE_PIXELS.size() != presented || !pixelProofDone())
            throw new AssertionError(label + " missing actual renderer readbacks for source → bridge → destination");
        int[] outgoing = lastRealSource.join();
        int[] landing = firstDestination.join();
        int sourceMatch = BRIDGE_PIXELS.stream().mapToInt(frame -> matching(outgoing, frame.join())).min().orElse(0);
        int destinationDiff = 64 - matching(BRIDGE_PIXELS.getLast().join(), landing);
        int nonBlank = 64 - matching(new int[64], landing);
        if (sourceMatch < 60 || destinationDiff < 12 || nonBlank < 12)
            throw new AssertionError(label + " source mismatch or blank/missing destination: "
                    + sourceMatch + "/64 same, " + destinationDiff + "/64 destination changed, "
                    + nonBlank + "/64 destination nonblank");
        org.slf4j.LoggerFactory.getLogger("client_side_portals_test").info(
                "{}: {} one-copy source bridge frame(s), native 0, {}/64 outgoing RGB samples identical, "
                        + "{}/64 authentic destination samples distinct", label, presented, sourceMatch, destinationDiff);
    }

    private static int matching(int[] a, int[] b) {
        int matches = 0;
        for (int i = 0; i < a.length; i++) {
            int max = 0;
            for (int shift = 0; shift <= 16; shift += 8)
                max = Math.max(max, Math.abs((a[i] >>> shift & 255) - (b[i] >>> shift & 255)));
            if (max <= 6) matches++;
        }
        return matches;
    }
}
