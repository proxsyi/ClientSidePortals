# Pinned Sodium 0.9.4 texture-phase isolation

The exact 26.3 default (Texture Filtering **None**) is not raw nearest.
Sodium forwards Minecraft's terrain sampler unchanged: CLAMP/LINEAR min and
mag, anisotropy 1, no mip cap. Its block texture view is
`TextureAtlas.LOCATION_BLOCKS`, the same array/atlas resources sampled by
the mod. Both default fragments use the same derivative-adjusted
`sampleNearest` before `textureGrad`. Turning all detached draws into raw
nearest would replace stock behavior and risk the previous plant shimmer.
RGSS selection and anisotropic settings are separate parity topics.

Sodium's compact terrain vertices encode X/Y/Z in 20 bits and atlas UVs in
15 magnitude bits plus quad-direction bias. The normal detached pass uses
Minecraft's float vertex layout. Sodium divides the UV by 32768 and uses
native atlas dimensions for subtexel correction. On macOS the pinned bytecode
uses four subtexel bits; with the observed 2048px atlas, the compensation is
zero, so the one-bin inset remains. Including normal UV rounding, the
per-component discrepancy is at most ~0.094 atlas texel away from wrapped
atlas edges; at 3–4 framebuffer pixels/texel that can move a mixture's phase
by ~0.28–0.38 framebuffer px without moving the whole image by one pixel.
It does not imply that every band of blended colors is inherent to Sodium.

`-PportalSodiumMagmaUvWitness` is a disposable fixture only. Within the
existing nice matched Nether pose it copies one exact front magma quad
into a test-only staging buffer and substitutes **only** the two UV values
with the decoded pinned compact values. It draws both detached targets on
the same command encoder using the same existing shaders and draw API,
with the same mesh/clock/lighting/scene, then queues native, raw detached,
and adjusted detached screenshot ROI copies together. The stock result
is the last completed host render; the test does not modify its atlas
animation or resource pack. An isolated compact-phase effect is possible
when the raw→adjusted change trends toward the pinned stock ROI; no claim
follows if the result improves only a corner or moves farther away.
No corrective effect is enabled anywhere.

If the phase knob does not materially improve the mismatch, inspect UBO
modes/actual derivative phase and final viewport projection, not global UV
quantization or per-material color overrides. A fit on one magma plate
cannot cover other opaque blocks, resource packs, texture res, geometry,
cutouts, translucent layers, or vanilla/Iris differences. Keep the previous
qualified sampling and unchanged image gate until broad compatibility is
measured. The added diagnostic reports L1 errors, not pass/fail based on
improvement, and does not relax the existing channel threshold.

## Residual after the first actual phase comparison

The one pinned OpenGL run (original fixture overlay 146e2c2) measured
raw→stock RGB L1 1,674, UV phase→stock 1,569, raw→phase 105 over 121 pixels.
This supports a small compact-UV contribution, not a broad fix. Do not assume
UV compaction accounts for the remaining 93.7% of error or that the result
generalizes beyond the test plate.

Both main Minecraft and detached targets request RGBA8_UNORM + D32_FLOAT.
Minecraft's screenshot uses the target's own width/height and a factor of
one, copies mip zero and flips Y, not desktop drawable scaling; the witness
never samples the portal composite. The synthetic plate local positions
x=7/8, y=3/4, z=10 map exactly through Sodium's 20-bit grid
`floor((position+8)·32768)/32768−8`. Packed POSITION cannot itself move
these integer corners (a different model can move by <1/32768 block).
Matrix and camera subtraction ordering, a different current viewport,
screen pose/fractional interpolation and derivative acquisition can still
change edge phase. Color/light may modulate gradients; an interior depth
mode mismatch normally changes ownership rather than this pure color blend.

The extended optional witness now obtains the actual pinned Sodium stored
projection via its read-only duck method and the same
`CameraRenderState.viewRotationMatrix` that LevelRenderer supplies for
modelview, plus its camera position. It verifies live/offscreen target
formats and sizes, prints actual projected corner delta in subpixels, and
renders a third raw-UV reference with only the matrix and camera updated.
If the native ROI remains distinct and raw-vs-authored is unchanged, this
rules out the camera-helper/viewport hypothesis for this case. To isolate
GPU derivative phase further one would need aligned per-fragment UV/grad
witnesses from both actual draw paths (or a held unchanged atlas/frame plus
a second derivative control), not an arbitrary raw-nearest substitution.
No production source/shaders or pass thresholds changed.
