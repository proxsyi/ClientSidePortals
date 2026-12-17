# Fair refresh turns at both portal admission stages — local, patch-ready handoff

**Scope:** this round's work only, done entirely inside this git-free disposable copy
(`/tmp/csp-both-guards.sy0Z5d`), itself a separate copy of the just-completed depth-three fix.
The previous copy (`/tmp/csp-pip-feature.z4UDu6`), the original Git worktree, the tested candidate
JAR (checksum `57fc2d3ab69ed1fab40a8ea69f9dc72ffb5b3278f4dcf6398ca99566ff442704`, reconfirmed
unchanged below), and Cash's playable profile/world were never opened or touched. No game/client
was launched, no full suite was rerun, no commit/push/remote/Notion edit/initialization/provider
change/approval was made or requested.

## What this round completes

The prior round's fix rotated the **second** admission guard
(`PreviewSession.prepareBranches()`'s own real-extent pixel-budget recheck) and explicitly named
two residual limits: (1) depth-2 siblings directly under the literal root didn't rotate yet
(no stable identity was available for the root), and (2) the graph's own **first** admission guard
(`PortalViewGraph.build()`'s internal discovery-unit/render-pixel budget) was entirely untouched.
This round closes both.

## What was implemented

### 1. `PortalViewGraph.java` — fairness inside `build()` itself (the first guard)

New 7-arg `build(..., Function<Occurrence<K>, Object> siblingIdentity, ToIntFunction<Object>
nextCursor)` overload. The existing 4-arg and 5-arg overloads are now trivial delegators (`occurrence
-> null`, `identity -> 0`) — **zero behavior change for every other existing caller**.

```java
public static <K> Plan<K> build(PortalPixelPolicy.Framebuffer framebuffer, Budget budget,
                                Iterable<Projection<K>> roots, Children<K> children, Retain<K> retain,
                                Function<Occurrence<K>, Object> siblingIdentity, ToIntFunction<Object> nextCursor) {
    ...
    var rootBatch = enqueue(queue, roots, null, 1, 0, budget.discoveryUnits, null, nextCursor);
    ...
    var batch = enqueue(queue, Objects.requireNonNull(children.of(node)), node, next.depth + 1,
            examined, budget.discoveryUnits, siblingIdentity.apply(node), nextCursor);
    ...
}
```

`enqueue()` now pulls exactly the same number of items from `children.of(...)` as before (the
discovery-unit cap is completely unchanged — **no discovery work is expanded**), but rotates the
already-pulled, already-bounded batch before assigning queue order, when the caller resolves a
stable identity for the parent:

```java
private static <K> Batch enqueue(PriorityQueue<QueueEntry<K>> queue, Iterable<Projection<K>> projections,
                                  Occurrence<K> parent, int depth, int used, int limit,
                                  Object siblingIdentityKey, ToIntFunction<Object> nextCursor) {
    var iterator = projections.iterator();
    int room = limit - used;
    var batch = new ArrayList<Projection<K>>(Math.max(0, room));
    while (batch.size() < room && iterator.hasNext()) batch.add(Objects.requireNonNull(iterator.next()));
    boolean deferred = batch.size() == room && iterator.hasNext();
    if (parent != null && batch.size() > 1 && siblingIdentityKey != null) {
        int cursor = Math.floorMod(nextCursor.applyAsInt(siblingIdentityKey), batch.size());
        if (cursor != 0) Collections.rotate(batch, -cursor);
    }
    for (var projected : batch) {
        if (parent != null && !isWithin(projected.mask, parent.view.mask))
            throw new IllegalArgumentException("Child mask was not clipped to its parent");
        queue.add(new QueueEntry<>(parent == null ? -1 : parent.id, depth, used, projected));
        used++;
    }
    return new Batch(used, deferred);
}
```

Because rotation only reshuffles slot assignment within one already-bounded parent's batch and
never touches a child's own coverage/depth, **ancestor priority is unaffected** (depth always
sorts first in the queue comparator), **clipping is unaffected** (`isWithin` still runs per child
against its own actual parent, regardless of order), and **genuinely different-sized siblings
still outrank each other** (rotation only ever breaks ties).

### 2. `PortalViewGraph.java` — the literal root is now a valid `siblingIdentity` target

`siblingIdentity` is called with the PARENT occurrence about to be expanded, **including the
literal root occurrence itself** (depth 1) — the caller can resolve it to its own scene identity
instead of a per-branch edge, which is exactly what PreviewSession now does.

### 3. `PreviewSession.java` — wiring both guards, decorrelated

- `PipChain` (one per root/session) gained three fields: `Active rootFairnessScene`, `int
  rootDiscoveryCursor`, `int rootAdmitCursor` — the literal root's stable "scene identity" and its
  **two independent** cursors (one per guard). Reset to zero (and the scene reference cleared)
  whenever the root scene changes, or whenever `clearBranches()` discards the whole chain — bounded
  to exactly one root's worth of state at a time, never growing across a session.
- `PipEdge` gained a second field, `int siblingDiscoveryCursor`, deliberately separate from the
  existing `siblingAdmitCursor` — each guard advances its own counter for the same edge.
- `prepareBranches()` now supplies the new 7-arg `build()` with:
  ```java
  java.util.function.Function<PortalViewGraph.Occurrence<PipWork>, Object> discoveryIdentity = occurrence -> {
      if (occurrence.depth() == 1) return root.scene;
      var parentView = views.get(occurrence.view());
      return parentView == null ? null : parentView.edge;
  };
  java.util.function.ToIntFunction<Object> discoveryCursor = identity ->
          identity == root.scene ? rootDiscoveryCursor++ : ((PipEdge) identity).siblingDiscoveryCursor++;
  ```
  and the existing second-guard `fairAdmissionOrder` call now also special-cases the literal root
  (`parentId == 0`) to `root.scene`, with its own `rootAdmitCursor` — **never** `rootDiscoveryCursor`:
  ```java
  var admissionOrder = PortalViewGraph.fairAdmissionOrder(graph.occurrences(),
          parentId -> {
              if (parentId == 0) return root.scene;
              var parentView = views.get(graph.occurrences().get(parentId).view());
              return parentView == null ? null : parentView.edge;
          },
          identity -> identity == root.scene ? rootAdmitCursor++ : ((PipEdge) identity).siblingAdmitCursor++);
  ```

### 4. Why the two cursors must stay independent (the correlation trap)

Both guards legitimately key off the **same** stable identity for one sibling group (one cached
edge, or the root's own scene) — that's correct and intended, "one identity per branch." But if
they shared the **same counter/storage** for that identity, each tick would advance it twice (once
per guard). For an **even-sized** group, two same-parity advances per tick only ever visit half the
group's rotation offsets — the other half would never lead either guard, silently re-creating the
exact starvation this feature exists to fix, just at a different stage. `PortalViewGraph.build`'s
own doc comment states this explicitly; `PreviewSession` keeps `rootDiscoveryCursor` strictly
separate from `rootAdmitCursor`, and `PipEdge.siblingDiscoveryCursor` strictly separate from
`siblingAdmitCursor`, to avoid it.

### 5. Changing visible sets / stale state

- **Per-edge cursors** (`PipEdge.siblingDiscoveryCursor`/`siblingAdmitCursor`): no extra handling
  needed — they live and die with the edge object itself, which is already pruned by the existing
  `retireBranch`/`evictBranches` machinery whenever a branch goes stale or off-screen (unchanged,
  reused as-is). A changing number of visible children under one edge is handled for free: the
  cursor is only ever used via `Math.floorMod(cursor, currentGroupSize)`, recomputed fresh every
  call against whatever the group's size is *this* frame.
- **Root-level cursors** (`PipChain.rootDiscoveryCursor`/`rootAdmitCursor`): explicitly reset to
  zero, with the tracked scene reference cleared, whenever `root.scene != rootFairnessScene` (a
  genuinely new root) or whenever `clearBranches()` discards the whole chain. Bounded to exactly
  one root's state at a time — no map, no possibility of unbounded growth across many different
  roots over a long session.

## Proof

### A. Both new checks genuinely exercise the production methods, and genuinely catch the bug

`PortalViewGraphCheck.java` gained two checks, wired into `main()`:

- **`rootFairness()`**: four equal depth-2 lanes directly under a literal root, this graph's own
  render-pixel budget fitting exactly three of four (`Budget(400, 100)`, root+3 lanes = 400).
  Across 8 successive real `PortalViewGraph.build()` calls on an unchanged scene with a resolvable
  root-scene identity, every lane is admitted at least once (`everRendered.size() == 4`). A second
  loop, using the plain unmodified 5-arg overload (no identity resolver available), proves the
  *same* scenario keeps starving the *same* lane forever (`withoutIdentity.size() == 3`) — showing
  the rotation is what closes the gap, not an incidental change to default behavior.
- **`bothGuardsTogether()`**: the identical sibling group contended at **both** guards in the
  **same** tick (first guard's own tight render budget; second guard's `fairAdmissionOrder` on a
  separately tight simulated real-extent budget), using two independent cursors as production
  does — both guards give every lane a turn within 8 ticks. A **negative control** then calls
  `fairAdmissionOrder` twice per tick against one deliberately *shared* cursor map for the same
  identity and proves it demonstrably re-correlates: only 2 of 4 lanes ever lead
  (`leadersWithSharedCursor.size() < 4`) — a real, reproduced instance of the exact failure mode
  the design avoids, not just an assertion that it's avoided.

**Regression-proof**: temporarily forced `build()`'s `siblingIdentity` to `occurrence -> null`
(bypassing the fix) and reran — `rootFairness()` failed exactly as expected:
```
Exception in thread "main" java.lang.AssertionError: every literal-root sibling lane got a refresh
turn within a bounded number of builds -- root-level starvation, the depth-three fix's own named
residual gap, is closed
	at com.versyi.clientsideportals.pip.PortalViewGraphCheck.require(PortalViewGraphCheck.java:350)
	at com.versyi.clientsideportals.pip.PortalViewGraphCheck.rootFairness(PortalViewGraphCheck.java:233)
	at com.versyi.clientsideportals.pip.PortalViewGraphCheck.main(PortalViewGraphCheck.java:22)
```
Restored the real implementation and reran clean.

### B. Fully offline, zero game/Minecraft dependency

```
$ JAVA_HOME=".../jbr/Contents/Home" sh tools/check-pip.sh
PIP policy passed: native/deep resolution, 3/5/8 and 2048 levels, clipped masks, branches,
feedback, budgets, exact leases and fair refresh turns
```
All prior assertions (ladders, clipping, branches, cycles, budgets, leases, the depth-three
`fairness()` check) still pass unchanged alongside the two new checks.

### C. `PreviewSession.java` still compiles against the real client classpath; no other regression

```
$ ./gradlew --offline compileClientJava
...
BUILD SUCCESSFUL in 1s
$ ./gradlew --offline --console=plain checkPortalSnapshots
...
Portal snapshot checks passed.
BUILD SUCCESSFUL in 2s
```
No `runClientGameTest`, `build`, or game/client launch; only plain compile + the existing headless
`JavaExec` checks.

### D. Original artifacts confirmed untouched

```
$ shasum -a 256 .../Client Side Portals/.csp-combined-qa-02e357e/build/libs/ClientSidePortals-0.0.0-dev.jar
57fc2d3ab69ed1fab40a8ea69f9dc72ffb5b3278f4dcf6398ca99566ff442704
```
Unchanged from before this round. The previous depth-three-fix copy
(`/tmp/csp-pip-feature.z4UDu6`) was independently reconfirmed still self-consistent (its own
`tools/check-pip.sh` still passes, and it has none of this round's new checks) — this round never
wrote to it.

## Changed files (complete list, this round only)

| File | Change |
| --- | --- |
| `src/client/java/com/versyi/clientsideportals/pip/PortalViewGraph.java` | New 7-arg `build(...)` overload (the 4-/5-arg overloads now delegate, unchanged behavior for every other caller); `enqueue()` gained bounded, identity-keyed rotation of its already-pulled batch, with 2 new imports (`Function` was the only addition needed; `Collections`/`IntFunction`/`ToIntFunction`/`LinkedHashMap` already present from the prior round). |
| `src/client/java/com/versyi/clientsideportals/snapshot/PreviewSession.java` | `PipChain` gained `rootFairnessScene`/`rootDiscoveryCursor`/`rootAdmitCursor` (reset in `clearBranches()` and on root change); `PipEdge` gained `siblingDiscoveryCursor` (separate from `siblingAdmitCursor`); `prepareBranches()` now supplies `discoveryIdentity`/`discoveryCursor` to `build()` and extends `fairAdmissionOrder`'s own resolver/cursor to treat the literal root (`parentId == 0`) as a valid, rotatable sibling group via `root.scene`. |
| `src/snapshotCheck/java/com/versyi/clientsideportals/pip/PortalViewGraphCheck.java` | New `rootFairness()` and `bothGuardsTogether()` checks + call sites in `main()`. |

No other file in this copy was modified this round. The previous copy
(`/tmp/csp-pip-feature.z4UDu6`) and the original checkout were not opened.

## Exact limitations

- **Rotation is still turn-based fairness among genuine ties, not a priority weighting system.**
  A sibling with trivially small coverage and one with large, important coverage get equal turns
  within a contended group once their difference stops dominating the sort; this is the same
  deliberate simplification as the depth-three round, now applied at both guards. A perceptual-
  priority scheduler is a different, larger design question, out of scope here.
- **The first guard's fairness only ever changes ties, by construction** — if two siblings under
  the same parent have genuinely different coverage, the priority queue's coverage-desc comparator
  still decides before `order` (hence before rotation) is ever consulted. This is correct and
  intended, but it means rotation has **zero effect** on a non-tied or lightly-tied contended group
  even when it is otherwise budget-starved — only a true near-tie (the demonstrated bug's actual
  shape: several near-identical lanes) benefits.
- **Root-level state is scoped to exactly one root per `PipChain` at a time.** If a single chain's
  root could ever legitimately represent two *simultaneously relevant* roots needing independent
  rotation progress, the current single-pair-of-fields design would not distinguish them (it would
  just reset on the most recent switch). No evidence this situation exists in this codebase's own
  usage (`PipChain` is documented as "materializes one sightline per parent," i.e. one root at a
  time by design) — named here only as an explicit, honest boundary of the chosen bounded-state
  shape, not an observed defect.
- **No live, real-client proof that this round's fix visually resolves a root-level or dual-guard
  starvation scenario in an actual running game.** Per explicit instruction, no game was launched
  and the full suite was not rerun. What is proven, with real evidence: (a) the exact production
  `PortalViewGraph.build`/`fairAdmissionOrder` methods demonstrably close the root-level and dual-
  guard starvation shapes in isolation, and demonstrably fail without the fix (section A); (b) the
  real call-site wiring into `PreviewSession` compiles cleanly and introduces no regression in the
  headless check suite (section C). A live run of the real `PipDiscoveryBudgetTest`/
  `PipBranchTest`-style fixtures against this exact fix, under the normal muted/clear-lane
  discipline, remains the next concrete step for whoever picks this up next.
- **Native dylib / packaging are entirely out of scope here** — no packaging or build-output
  change, no jar built, no `build/libs/*` touched.
