# Fair refresh turns for crowded nested portals — local, patch-ready handoff

**Scope of this file:** this round's work only, done entirely inside this git-free disposable
copy (`/tmp/csp-pip-feature.z4UDu6`). The original checkout, its `.git`, the tested candidate
JAR, and Cash's playable profile were never opened or touched. No game/client was launched, no
full-suite (`runClientGameTest`) rerun was performed, no commit/push/remote/Notion edit was made.
Everything below is verified by commands actually run in this copy, logged where noted.

## The bug, exactly as the frozen handoff demonstrated it

Prior investigation (`docs/DEV_HANDOFF.md`, "Separate finding: a distinct, genuine render-pixel-
budget fairness gap") proved, from a real client run, that one of four live, continuously visible,
equal-depth-3 sibling lanes under the same depth-2 parent never appeared in the published render
proof list across a 400-tick window on an unchanged scene (`rendered 7 -> 7` flat). Root cause
isolated to `PreviewSession.prepareBranches()`'s **second** admission guard (distinct from
`PortalViewGraph.build()`'s own discovery-unit/pixel-budget check): it walks
`graph.occurrences()` in the graph's own fixed priority order and greedily admits against its
*own*, tighter, real-extent pixel budget (`fullExtent(...)` vs `8 * pixels - allocated`); once that
budget fills, every later-ordered occurrence is permanently skipped, identically, every frame,
forever, as long as nothing about the scene changes. No persisted "give it the next turn" state
existed anywhere. This is the item explicitly left open and scoped out in that round's "Next
experiment" note.

## What was implemented

### 1. `PortalViewGraph.java` — new pure, generic, fully-tested fairness primitive

Added `public static <K> List<Occurrence<K>> fairAdmissionOrder(List<Occurrence<K>> occurrences,
IntFunction<Object> parentIdentity, ToIntFunction<Object> nextCursor)`.

- Groups all `Decision.RENDER` occurrences by `occurrence.parent()` — by construction this is
  exactly "equal-depth siblings under the same node" (they were enqueued together by one
  `children.of(...)` call, so they share one depth and compete for the same remaining budget).
  Everything else (non-`RENDER` decisions, roots) passes straight through at its original
  position, untouched.
- For each contended group (size ≥ 2), asks the caller for a **stable, frame-persistent identity**
  for the group's parent (`parentIdentity`); if the caller has none yet (e.g. the very first frame,
  or the literal root), the group is left in the graph's own order — never crashes, never forces a
  identity that doesn't exist.
- Rotates the group by `cursor mod group size`, where `cursor` comes from a tiny, caller-owned,
  per-identity counter (`nextCursor`) — the same bounded-increment idiom this codebase already
  uses for `PipChain.branchPumpCursor`'s native-pump fairness, just applied to render admission.
- Only *which already-decided slot* a sibling occupies changes. No slot is invented, none is
  removed, nothing crosses depths or parents — ancestor-before-child admission ordering (enforced
  separately by the caller's own `admitted.contains(parent)` gate) is completely unaffected.

```java
public static <K> List<Occurrence<K>> fairAdmissionOrder(List<Occurrence<K>> occurrences,
        IntFunction<Object> parentIdentity, ToIntFunction<Object> nextCursor) {
    Objects.requireNonNull(occurrences);
    Objects.requireNonNull(parentIdentity);
    Objects.requireNonNull(nextCursor);
    var byParent = new LinkedHashMap<Integer, List<Occurrence<K>>>();
    for (var occurrence : occurrences) {
        if (occurrence.decision() != Decision.RENDER || occurrence.parent() < 0) continue;
        byParent.computeIfAbsent(occurrence.parent(), ignored -> new ArrayList<>()).add(occurrence);
    }
    if (byParent.isEmpty()) return occurrences;
    var rotated = new HashMap<Integer, List<Occurrence<K>>>();
    for (var entry : byParent.entrySet()) {
        var siblings = entry.getValue();
        if (siblings.size() < 2) { rotated.put(entry.getKey(), siblings); continue; }
        Object identity = parentIdentity.apply(entry.getKey());
        if (identity == null) { rotated.put(entry.getKey(), siblings); continue; }
        var copy = new ArrayList<>(siblings);
        int cursor = Math.floorMod(nextCursor.applyAsInt(identity), copy.size());
        if (cursor != 0) Collections.rotate(copy, -cursor);
        rotated.put(entry.getKey(), copy);
    }
    var slot = new HashMap<Integer, Integer>();
    var result = new ArrayList<Occurrence<K>>(occurrences.size());
    for (var occurrence : occurrences) {
        if (occurrence.decision() != Decision.RENDER || occurrence.parent() < 0) { result.add(occurrence); continue; }
        int index = slot.merge(occurrence.parent(), 1, Integer::sum) - 1;
        result.add(rotated.get(occurrence.parent()).get(index));
    }
    return List.copyOf(result);
}
```

Why this lives in `PortalViewGraph` and not `PreviewSession`: it is pure, engine-agnostic, and
directly unit-testable with plain `String` keys (see below) — "Coordinate `PortalViewGraph` and
the second admission guard" means the graph exposes the primitive, the second guard supplies real
identity/storage.

### 2. `PreviewSession.java` — wiring the second admission guard

- `PipEdge` gained one new mutable field, `int siblingAdmitCursor`, documented inline, mirroring
  the existing `branchPumpCursor` idiom already used for native-pump fairness in this same file.
  `PipEdge` instances are already frame-stable per sighting (the same object is reused from
  `bucket.edges.get(child.sighting())` across frames in `branchChildren` — confirmed by reading
  that method before relying on it), so this is the correct "stable full portal occurrence
  identity" to key rotation on: a sibling group's identity is its *parent's own cached edge*,
  which is itself only ever reached via one specific, already-verified owner+sighting path.
- `prepareBranches()`'s admission loop now walks `PortalViewGraph.fairAdmissionOrder(...)` instead
  of raw `graph.occurrences()`:

```java
var admissionOrder = PortalViewGraph.fairAdmissionOrder(graph.occurrences(),
        parentId -> {
            var parentView = views.get(graph.occurrences().get(parentId).view());
            return parentView == null ? null : parentView.edge;
        },
        identity -> ((PipEdge) identity).siblingAdmitCursor++);
for (var occurrence : admissionOrder) {
    if (occurrence.parent() < 0 || !admitted.contains(occurrence.parent())) continue;
    ... // unchanged: real-extent budget check, degrade, same-branch-only retain fallback
```

- Everything after that line — the real `fullExtent` budget re-check, the bounded degrade, the
  same-branch-only retain fallback (`edge.scene != null && ... && edge.published > 0`), the
  ancestor-admitted gate, the downstream `PipBorrow`/`draws` composition — is **untouched**. Only
  the iteration order changed.

### 3. Invariants preserved by construction (not bolted on after the fact)

- **Ancestor readiness**: rotation only ever permutes occurrences sharing one `parent`; the
  `admitted.contains(occurrence.parent())` gate still runs unchanged for every occurrence in every
  position, so a child can never be considered before its parent regardless of rotation.
- **Same-branch-only valid fallback**: the retain/degrade logic still reads only `view.edge` for
  *that exact occurrence* — rotation never substitutes one sibling's edge for another's, so a
  fallback still only ever shows a branch its own prior content.
- **Offscreen/invalid entries**: `fairAdmissionOrder` only ever reorders `Decision.RENDER`
  occurrences; anything `NOT_VISIBLE` (already filtered upstream in `branchChildren`'s own
  `!child.mask().coverage().onScreen()` check, confirmed unchanged) never becomes `RENDER` and so
  is never eligible for rotation in the first place.
- **No neighbor-tile reuse**: rotation changes *order*, never *content* — the new offline check
  below explicitly asserts the rotated set is byte-for-byte the original four lanes, not some
  substituted/aliased set, every single call.
- **Bounded**: the only new state is one `int` per `PipEdge`, incremented and wrapped via
  `Math.floorMod`, identical in shape to the pre-existing `branchPumpCursor` field already proven
  safe in long sessions.

## Proof

### A. The new check genuinely exercises the production method, and genuinely catches the bug

`src/snapshotCheck/java/com/versyi/clientsideportals/pip/PortalViewGraphCheck.java` gained
`fairness()` (wired into `main()`), which:
1. Builds a real `PortalViewGraph.Plan` with one root → one depth-2 node → four identical
   depth-3 siblings, all genuine `RENDER` decisions in the graph's own generous budget (asserted:
   `6` RENDER decisions) — exactly the demonstrated bug's shape, with contention modeled as coming
   from a second, tighter guard outside this graph, on an unchanged scene across 8 successive
   calls.
2. Calls the real, production `PortalViewGraph.fairAdmissionOrder` (not a reimplementation) each
   call with a persisted cursor map, then simulates a guard that can only admit 3-of-4.
3. Asserts: all four lanes are still present every call (`lanes.size() == 4`), the admitted+
   dropped set is always exactly the original four lane names (no neighbor-tile substitution), **every
   lane gets admitted within the bounded 8-call window** (`everAdmitted.size() == 4` — this is the
   literal fix for "the fourth lane never renders"), and the dropped lane itself rotates rather
   than being the same one every time.
4. Separately asserts a single-child group and a group with no resolvable parent identity pass
   through **byte-for-byte unchanged** — proving the opt-out path never crashes and never touches
   uncontended/unresolvable cases.

**Regression-proof, not just a passing assertion**: I temporarily replaced the method body with
`if (true) return occurrences;` (bypassing the fix entirely, leaving the graph's raw fixed order)
and reran — the check **failed** exactly on the "fourth-lane-never-renders" assertion:

```
Exception in thread "main" java.lang.AssertionError: every equal-depth sibling under the same
node got a refresh turn within a bounded number of calls -- the fourth-lane-never-renders gap is
closed
	at com.versyi.clientsideportals.pip.PortalViewGraphCheck.require(PortalViewGraphCheck.java:233)
	at com.versyi.clientsideportals.pip.PortalViewGraphCheck.fairness(PortalViewGraphCheck.java:186)
	at com.versyi.clientsideportals.pip.PortalViewGraphCheck.main(PortalViewGraphCheck.java:21)
```

Then restored the real implementation and reran — clean pass. This proves the check actually
exercises the new behavior rather than being vacuously true.

### B. Fully offline, zero game/Minecraft dependency — `tools/check-pip.sh`

This repo already ships a standalone script that `javac`s only `pip/*.java` +
`PortalViewGraphCheck.java` and runs it directly — no Gradle, no Minecraft classpath, no JVM
launch flags, nothing resembling a game. Ran it after the fix:

```
$ JAVA_HOME="/Applications/IntelliJ IDEA.app/Contents/jbr/Contents/Home" sh tools/check-pip.sh
PIP policy passed: native/deep resolution, 3/5/8 and 2048 levels, clipped masks, branches,
feedback, budgets, exact leases and fair refresh turns
```
All pre-existing `PortalViewGraphCheck` assertions (ladders, clipping, branches, cycles, budgets,
leases) still pass unchanged alongside the new `fairness()` check — no regression in the graph's
existing, already-proven behavior.

### C. `PreviewSession.java` still compiles against the real client classpath

`PreviewSession.java` is deeply tied to Minecraft/client types and can't be exercised by the
standalone script, so its compile correctness was checked the normal way — a plain compile task,
not a launch, not the full suite:

```
$ ./gradlew --offline compileClientJava
...
> Task :compileClientJava
Note: Some input files use or override a deprecated API.
BUILD SUCCESSFUL in 2s
```
Also ran the existing headless `checkPortalSnapshots` task (a plain `JavaExec`, not a game launch,
not `runClientGameTest`) to confirm nothing else in this large file regressed:
```
$ ./gradlew --offline --console=plain checkPortalSnapshots
...
Portal snapshot checks passed.
BUILD SUCCESSFUL in 3s
```
(`PortalViewGraphCheck` itself is not wired into `checkPortalSnapshots` — it already wasn't,
before this round; `tools/check-pip.sh` is this project's own established, dedicated way to run
it, deliberately kept Minecraft/Gradle-independent. Not changed in this round.)

No `runClientGameTest`, no `build`, no client/game launch, no world of any kind was touched.

## Changed files (complete list, this round only)

| File | Change |
| --- | --- |
| `src/client/java/com/versyi/clientsideportals/pip/PortalViewGraph.java` | New `fairAdmissionOrder(...)` static method + 4 new imports (`Collections`, `LinkedHashMap`, `IntFunction`, `ToIntFunction`). No existing method touched. |
| `src/client/java/com/versyi/clientsideportals/snapshot/PreviewSession.java` | `PipEdge` gained `int siblingAdmitCursor`. `prepareBranches()`'s admission loop now iterates `PortalViewGraph.fairAdmissionOrder(...)` instead of raw `graph.occurrences()`; everything else in that loop (budget re-check, degrade, retain, ancestor gate) is byte-for-byte unchanged. |
| `src/snapshotCheck/java/com/versyi/clientsideportals/pip/PortalViewGraphCheck.java` | New `fairness()` check + call-site in `main()` + updated final print line. |

No other file in this copy was modified this round.

## Honest residual visual limits — not claimed, not swept under anything

- **Scope of the fix is the second (pixel-budget) admission guard only**, exactly as the frozen
  handoff isolated it. `PortalViewGraph.build()`'s own internal discovery-unit/render-pixel budget
  (the graph's *first* guard) is untouched and still deterministically defers past its cap — this
  was never the demonstrated bug and is not touched here.
- **Depth-2 siblings directly under the literal root do not yet rotate.** The root's own
  projection is never registered in `views` (it's the literal starting projection, not something
  `branchChildren` ever returns), so `parentIdentity` has nothing to key a cursor on for a
  root-level sibling group and `fairAdmissionOrder` correctly, safely opts that group out of
  rotation rather than guessing an identity. The demonstrated bug and this fix's proof are both at
  **depth 3**, one level past the root, where this fully applies. If depth-2-under-root rotation is
  ever wanted, the smallest next step is giving `PipChain` itself a stable per-root-scene identity
  (e.g. keyed by the root `Active` instance) to pass in for that one case — not attempted here, to
  keep this change exactly as small as the demonstrated gap, per instruction.
  - Note: the "second experiment" controlled scaled-fixture investigation from the frozen handoff
    centers on a depth-3 group under one depth-2 parent (`DEEP_X[3]` losing the budget race while
    three sibling depth-3 lanes win) — exactly the case this fix covers.
- **Rotation fairness is turn-based, not priority-aware.** A sibling with genuinely larger/more
  important coverage and one with trivially small coverage now get equal turns within a contended
  group; this is a deliberate simplification matching "bounded deterministic scheduling," not a
  perceptual-priority scheduler. If some siblings should legitimately always outrank others (not
  just tie), that is a different, larger design question, out of scope here.
- **No live, real-client proof that this round's fix visually resolves the 400-tick repro.** Per
  the explicit instruction, no game was launched and the full suite was not rerun, so the exact
  scaled `PipDiscoveryBudgetTest` scenario that originally demonstrated the starvation was not
  re-run end-to-end against this fix in this round. What is proven, with real evidence: (a) the
  isolated, pure scheduling primitive the fix is built on demonstrably fixes the exact
  starvation shape and demonstrably fails without the fix (section A), and (b) the real call site
  wiring it into `PreviewSession` compiles cleanly and introduces no other regression in the
  headless check suite (section C). Closing the loop with a live run of
  `-PportalPipDiscoveryBudgetFixtureOnly -PportalPipDiscoveryBudgetSiblings=4 ...
  runClientGameTest` against this exact fix, in the real checkout, under the normal muted/clear-
  lane discipline, is the next concrete step for whoever picks this up next — not done here by
  explicit instruction.
- **Native dylib / packaging are entirely out of scope here** — this round made no packaging or
  build-output change, built no jar, touched no `build/libs/*`.
