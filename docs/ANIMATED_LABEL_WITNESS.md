# Animated TextDisplay snapshot visual witness

Run isolated, stock pinned Sodium with the disposable client's master volume zero:

`./gradlew --offline --console=plain runClientGameTest -PportalAnimatedLabelWitnessOnly`

The selector changes only the gametest manifest (one entrypoint), with no
runtime behavior flags. Nothing in this fixture enters the production JAR.
Run on the fixed product and separately on its parent with this fixture commit
cherry-picked: both require real native visibility at a mid-animation frame and
a measurably different end frame, then a cyan-free absent-entity control. The
first detached submission from the production outgoing capture's serialized
label must reconstruct the native mid-frame, not the endpoint. Pose, projection
and dimensions match; count/centroid gates distinguish a missing label from a
real pose mismatch.

This diagnostic puts the native and detached draws at exactly the same camera
and projection so portal parallax cannot impersonate an interpolation jump.
It uses the production capture and production detached text geometry, but not a
physical dimension crossing, real reverse aperture, PIP child rebind or first
user-playable arrival. A successful calibrated A/B isolates the capture-phase
error; it does not qualify these other routes or establish why the user's label
bounced. The source entity is a temporary fixture only, not a user label.
