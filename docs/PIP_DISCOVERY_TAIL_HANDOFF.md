# Discovery-cap tail-starvation fix — local, patch-ready handoff

**Scope:** this round only, entirely inside `/tmp/csp-discovery-tail.8Oz8Ia`, a git-free snapshot
of the completed dual-guard change. The two earlier copies (`/tmp/csp-both-guards.sy0Z5d`,
`/tmp/csp-pip-feature.z4UDu6`), the original Git worktree, the tested candidate JAR (checksum
`57fc2d3ab69ed1fab40a8ea69f9dc72ffb5b3278f4dcf6398ca99566ff442704`, reconfirmed unchanged below)
and Cash's playable profile/world were never opened or touched. No game/client was launched, no
full suite was rerun, no Git/Notion/remote/approval/provider action was taken.

## The defect, exactly as named

`PortalViewGraph.enqueue()`'s fairness rotation (added in the prior two rounds) only ever rotated
the batch it had already pulled — and it pulled strictly the first `room` (`limit - used`,
the globally remaining discovery-unit budget) items off the `Children<K>` iterator, in order,
every single call. In production, `branchChildren()` already returns one finite, fully-
materialized, already internally-bounded `List<Projection<K>>` (confirmed in an earlier round —
it is capped at `PIP_DISCOVERY_WORK` internally, sorted by covered pixels). If that list is
**longer than `room`** (the per-call remaining slice of the *global* discovery cap, which shrinks
as other branches consume it), every element from index `room` onward was **never even pulled
from the iterator**, in any call, ever, under sustained pressure — not a lost rotation tie, a
permanent blind spot the two prior rounds' fairness work never reached. The task's own example —
"one remaining slot never advances" — is the limiting case: `room == 1`, list length > 1, and the
single discoverable slot was always list index 0, forever.

## What was implemented

Only `PortalViewGraph.enqueue()` changed. No other method, no `PreviewSession.java` call site —
the fix is entirely internal to how `enqueue()` selects which already-known-size List elements to
pull, given the exact same inputs (`siblingIdentityKey`, `nextCursor`) the previous two rounds
already wired through every call site.

```java
private static <K> Batch enqueue(PriorityQueue<QueueEntry<K>> queue, Iterable<Projection<K>> projections,
                                  Occurrence<K> parent, int depth, int used, int limit,
                                  Object siblingIdentityKey, ToIntFunction<Object> nextCursor) {
    int room = limit - used;
    List<Projection<K>> batch;
    boolean deferred;
    if (parent != null && projections instanceof List<?> fixed && !fixed.isEmpty()) {
        @SuppressWarnings("unchecked") // the Children<K> contract guarantees Projection<K> elements
        var list = (List<Projection<K>>) fixed;
        int n = list.size();
        int windowSize = Math.max(0, Math.min(room, n));
        int start = siblingIdentityKey == null ? 0 : Math.floorMod(nextCursor.applyAsInt(siblingIdentityKey), n);
        var window = new ArrayList<Projection<K>>(windowSize);
        for (int i = 0; i < windowSize; i++) window.add(Objects.requireNonNull(list.get((start + i) % n)));
        batch = window;
        deferred = windowSize < n;
    } else {
        var iterator = projections.iterator();
        var prefix = new ArrayList<Projection<K>>(Math.max(0, room));
        while (prefix.size() < room && iterator.hasNext()) prefix.add(Objects.requireNonNull(iterator.next()));
        deferred = prefix.size() == room && iterator.hasNext();
        if (parent != null && prefix.size() > 1 && siblingIdentityKey != null) {
            int cursor = Math.floorMod(nextCursor.applyAsInt(siblingIdentityKey), prefix.size());
            if (cursor != 0) Collections.rotate(prefix, -cursor);
        }
        batch = prefix;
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

- **Only applies when `projections` is already a `List`** (production's real shape) **and** there
  is a parent (never the root batch, which is a different "independent peer roots" concept, not
  "siblings"). A genuinely lazy/non-List supplier (the `budgets()` test's infinite generator) falls
  through to the **unmodified, original, lazy-safe prefix-pull path** unchanged — "generic lazy
  supplier semantics" is fully preserved, including its own pre-existing tie-break rotation.
- **Zero extra discovery-unit cost**: `windowSize = min(room, n)`, never larger than before. The
  exact same number of items (`<= room`) are ever added to the queue per call.
- **Zero extra scanning**: a `List`'s own `.size()` and `.get(int)` are O(1)/already-known — no
  iteration beyond the `windowSize` items actually selected, no probing a non-List supplier for a
  size it may not have.
- **Keyed by the same stable parent/root scene identity already threaded through from the prior
  two rounds** (`siblingIdentityKey`) — this is the *exact same* identity `fairAdmissionOrder` and
  the rest of `build()`'s fairness already use; no new identity concept was introduced, "stable
  order" comes from reusing the SAME cursor source (frame-stable edge or root scene) as before.
- **When `siblingIdentityKey == null`** (no fairness opted in — every pre-existing call site in
  `PortalViewGraphCheck`'s `ladders`/`clipping`/`branches`/`cycles`/`budgets`/`leases` tests, and
  any future caller of the plain 4-/5-arg overloads), `start` is forced to `0`: the window is
  mathematically identical to the ORIGINAL fixed `[0, room)` prefix, in original order — **exact,
  provable backward compatibility**, not just "should be fine."
- **When `windowSize == n`** (list fits entirely within `room`, the common/prior-round case), the
  circular window reduces to exactly the prior round's own `Collections.rotate(batch, -cursor)`
  behavior, verified algebraically: `window[i] = list.get((start+i) mod n)` is the same element as
  `Collections.rotate(copy, -cursor)` places at index `i` when `start == cursor`. The `fairness()`,
  `rootFairness()`, and `bothGuardsTogether()` checks from the two prior rounds all still pass
  unchanged (confirmed below), proving this identity in practice, not just on paper.

## Proof

### A. The new check genuinely exercises production behavior and genuinely catches the defect

One new method, `discoveryTailWindow()`, added to `PortalViewGraphCheck.java` and wired into
`main()`:

1. **The named one-slot case** — a real `List` of 4 tied siblings under one parent, discovery
   budget leaving exactly **one** remaining slot per call (`discoveryUnits=2`: 1 for the root, 1
   for its children). Across 8 successive real `PortalViewGraph.build()` calls on an unchanged
   scene, every one of the 4 siblings is eventually discovered (`everDiscovered.size() == 4`). A
   parallel loop using the plain unmodified overload (no identity resolver) proves the *same*
   scenario keeps discovering only list index 0 forever (`withoutIdentity.size() == 1`).
2. **A wider cap-smaller-than-list case** (`room=2`, 6 siblings) — same shape, generalized beyond
   the one-slot edge; all 6 eventually discovered.
3. **Successive membership changes** — the same identity/cursor is used across 10 calls while the
   underlying list's own size alternates (3 ↔ 5 members); the per-call cap is respected on every
   single call regardless of the current list's size, and every member actually present is
   eventually discovered. Nothing crashes on a shrinking/growing list.
4. **Priority preservation** — a mixed-coverage list (one `9x9` sibling among three `5x5` tied
   ones) is swept across several calls until the high-coverage sibling is actually included in a
   window; once it is, it still wins the queue's own depth-then-coverage comparator over its tied
   neighbor — windowing only changes who is *offered* to the comparator, never who wins once
   offered. The literal root is also confirmed still admitted strictly before any of its children,
   on every call, regardless of window position.
5. **Both guards together, with a list longer than the first guard's own room** — across 8 ticks,
   the second guard (`fairAdmissionOrder`) is confirmed to never see more siblings in a tick than
   the first guard's window actually discovered that tick, and across ticks both guards' coverage
   reaches all 6 siblings.

**Regression-proof**: temporarily gated the new windowing branch behind `if (!DISABLE_WINDOW_FOR_PROOF
&& ...)` with the flag set `true` (reverting to the pure prefix-only behavior) and reran — failed
exactly as expected:
```
Exception in thread "main" java.lang.AssertionError: all four siblings are eventually discovered
across successive one-slot-per-call builds -- the demonstrated prefix blind spot is closed
	at com.versyi.clientsideportals.pip.PortalViewGraphCheck.require(PortalViewGraphCheck.java:516)
	at com.versyi.clientsideportals.pip.PortalViewGraphCheck.discoveryTailWindow(PortalViewGraphCheck.java:346)
	at com.versyi.clientsideportals.pip.PortalViewGraphCheck.main(PortalViewGraphCheck.java:24)
```
Restored the real implementation and reran clean.

### B. Fully offline, zero game/Minecraft dependency

```
$ JAVA_HOME=".../jbr/Contents/Home" sh tools/check-pip.sh
PIP policy passed: native/deep resolution, 3/5/8 and 2048 levels, clipped masks, branches,
feedback, budgets, exact leases and fair refresh turns
```
Every prior check (ladders, clipping, branches, cycles, budgets, leases, `fairness()`,
`rootFairness()`, `bothGuardsTogether()`, and now `discoveryTailWindow()`) passes together.

### C. Client source still compiles; headless snapshot checks unaffected

```
$ ./gradlew --offline compileClientJava
...
BUILD SUCCESSFUL in 1s
$ ./gradlew --offline --console=plain checkPortalSnapshots
...
Portal snapshot checks passed.
BUILD SUCCESSFUL in 2s
```
`PreviewSession.java` was not modified this round (the fix lives entirely in `PortalViewGraph`'s
own `enqueue()`, and the existing `discoveryIdentity`/`discoveryCursor` wiring from the dual-guard
round already supplies exactly the identity this fix needed — no new plumbing was required there).
No `runClientGameTest`, no `build`, no game/client launch.

### D. Original artifacts and earlier copies confirmed untouched

```
$ shasum -a 256 .../build/libs/ClientSidePortals-0.0.0-dev.jar
57fc2d3ab69ed1fab40a8ea69f9dc72ffb5b3278f4dcf6398ca99566ff442704
```
Unchanged. Both earlier copies (`/tmp/csp-both-guards.sy0Z5d`, `/tmp/csp-pip-feature.z4UDu6`)
independently reconfirmed still self-consistent (their own `tools/check-pip.sh` still pass,
neither touched this round).

## Changed files (complete list, this round only)

| File | Change |
| --- | --- |
| `src/client/java/com/versyi/clientsideportals/pip/PortalViewGraph.java` | `enqueue()` rewritten: a known-size `List` input (with a non-null parent) now selects a bounded circular window of size `min(room, listSize)` starting at a cursor-derived offset, instead of only ever pulling the list's fixed `[0, room)` prefix. The genuinely-lazy/non-List path is byte-for-byte the prior rounds' own prefix-pull-then-rotate logic, untouched. No signature changes anywhere in the file — every existing caller (including the two prior rounds' own `fairAdmissionOrder`/`build` overloads and `PreviewSession`'s wiring) is unaffected. |
| `src/snapshotCheck/java/com/versyi/clientsideportals/pip/PortalViewGraphCheck.java` | New `discoveryTailWindow()` check + call site in `main()`. |

No other file in this copy, and neither earlier copy, was modified this round.

## Exact boundary

- **Only applies to a `List`-shaped `Children<K>` result for a non-root parent.** This exactly
  matches the real, single production implementation (`branchChildren()` returns `List.copyOf(...)`)
  and every existing test helper that also happens to return `List.of(...)`. A hypothetical future
  `Children<K>` implementation that returns a non-List `Iterable` (e.g. a true lazy generator) gets
  the original, unchanged prefix-pull behavior — it is NOT swept, by design, since its size cannot
  be known without potentially unbounded enumeration (exactly what "never scan an unbounded
  iterable" forbids). If such a caller is ever introduced and tail-reaching behavior is wanted for
  it too, that caller would need to materialize to a `List` itself first (or a new, explicitly
  size-bounded variant of this fix would need to be designed for it) — not attempted here, out of
  this round's named scope.
- **The window sweeps across calls, not within one call.** A single call still only ever examines
  `min(room, n)` elements — reaching every element of a list longer than `room` requires multiple
  successive calls on the same identity (bounded by the list's own size, same as the existing
  `fairAdmissionOrder`/root/edge rotations from the two prior rounds). There is no single-call
  mechanism to discover more than `room` elements at once, nor should there be — that would be
  "expanding discovery work," explicitly disallowed.
- **Rotation only ever changes which already-eligible elements are offered to the existing
  priority-queue comparator; it never changes the comparator itself.** A genuinely higher-coverage
  sibling that happens to fall outside this call's window simply isn't discovered *this* call — it
  is not "skipped in favor of a lower-priority one that did get in," it is "not yet reached," and
  it will be reached on a future call via the same sweep. This is a deliberate, bounded fairness
  tradeoff (eventual reach over per-call optimality for excluded tail elements), consistent with
  the project's existing "bounded deterministic scheduling" framing from the two prior rounds, not
  a claim that every call sees the objectively best possible subset of an oversized list.
- **No live, real-client proof that this closes a tail-starvation symptom in an actual running
  game.** Per explicit instruction, no game was launched and the full suite was not rerun. What is
  proven, with real evidence: the exact production `PortalViewGraph.enqueue()` path (exercised
  through its real public `build()` entry point) demonstrably closes the one-slot and general
  cap-smaller-than-list starvation shapes in isolation, demonstrably fails without the fix, and
  the real `PreviewSession` call sites (unmodified this round) still compile and pass the existing
  headless check suite. A live run of the real branch-fixture tests against this exact fix remains
  the next concrete step for whoever picks this up next.
- **Native dylib / packaging are entirely out of scope here** — no packaging or build-output
  change, no jar built, no `build/libs/*` touched.
