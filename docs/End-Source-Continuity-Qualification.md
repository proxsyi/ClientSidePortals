# Brief source continuity for a witnessed End transfer

On the pinned development renderer, the native loading GUI is extracted
before the destination world producer runs that cycle. The positive End
routes previously exposed one loading frame before the first authoritative
client position and another before a rendered destination was available.
No renderer is allowed to call those unconfirmed destination views ready.

This candidate uses only the last genuinely drawn gameplay frame from the
same player, private integrated world, and completed End opening. The
ordinary retained, authoritative End transfer must first be accepted
before the old Minecraft level is detached. One same-size GPU color copy
owns that previous host frame; neither the mutable host target nor the
portal's off-axis texture is lent to the loading UI. There is no readback
or disk write in production, no CPU copy, no extra recurring GPU pass and
no depth allocation. Reuse is limited to two render epochs and less than
100 ms total source age, and to the actual native loading screen. A
different level/route, stale or resized target, missing complete source
view, unsupported renderer, or expired copy retains vanilla presentation.
The candidate checks no plane/near data before the actual renderer
witness and stays off with Iris. A source bridge never counts as a
destination frame or authorizes input or scene readiness. It disappears
when the true destination is drawn; replacement and closure retire the
copy only after the last enclosing GUI submission and a GPU fence.

The focused stock End fixture descends through the already seen portal
using actual flight input. It requires zero native loading background or
foreground in both covered directions, a single source copy over one or
two early frames, matched actual outgoing and bridged host RGB samples,
then a distinct position-witnessed drawable destination. Test-only
readbacks are limited to these reference frames; there are no readiness
holds for that test. Cold and changed-spawn controls must submit no
source bridge or destination instead of vanilla. The production source
policy and test fixture have been compiled and CPU checks run; live proof
is still required, as is timing/resize/network negative qualification.
