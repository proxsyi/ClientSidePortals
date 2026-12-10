# PIP local texture crop (not enabled)

Given **source-local** reference size W×H and clipped source bounds, take the
rectangle enclosing touched pixel cells plus verified sampler/raster guard.
It owns only its local viewport and attachment extent. First two levels retain
one render texel per reference cell. A deeper view can inherit the old scaled
reference unchanged (the qualification method), or separately opt into a proven
density policy. The parent continues to use its existing native aperture
geometry, depth test, z/w and exact mask (including End holes and foreground).
A crop rectangle must never stand in for that mask.

Use top-left reference pixels. For rectangle origin (x0,y0) and extent (w,h),
left-multiply the existing projection with the homogeneous rows
x′=W/w·x+((W−2x0)/w−1)·wClip and
y′=H/h·y+(1−(H−2y0)/h)·wClip, leaving both z and wClip unchanged. Sample with
the existing parent→source transformation then an affine crop-local UV remap,
including explicit texture V origin. Screen mode uses its previous logical
reference pixel, not bare parent fragCoord after a parent crop. Stable End
mode uses its existing perspective-correct UV plus affine remap, not host
screen UV. A full-size scene may reuse its old projection/sampling for parity;
fail open on unknown matrices, unstable/near-plane bounds, unknown filter or
sample footprint, shader pack effects, or unsupported framebuffer state.
This code does not infer any of those backend guarantees itself. Math alone
cannot guarantee GPU-level bitwise parity (raster edge rules, float precision,
scissor/clip, translucency, filtering and pack reads may matter).

The completed one-pair 480p internal test allocated 12,584,464 logical color+
depth bytes with PIP on, of which 3,279,360 were the unchanged root and
9,305,104 were branch attachments. Those logs did not capture individual
bounds, so an exact saved-byte value cannot be reconstructed from summed
multi-frame mask areas. The unchanged PIP branch fixture now reports per-window
real masks, existing byte counts and the candidate crop byte total on the
next authorized sample, preserving effective texel density even for its
deeper window. Its all-Nether parallel screen-sampled topology makes that
estimate relevant only to this fixture, not stable/mixed End paths. Keep the
same exact visible windows, initial seed, resize, CPU limit, and camera for a
future measured full-vs-cropped comparison. Validate each known color and End
holes/foreground/near-plane and abrupt yaw before adopting either path; use
complete full-view output if any required sample cannot be qualified.

## Isolated all-Nether GPU candidate

Only the development-only matched branch fixture can request
`-PportalPipCrop`. It retains the previous closer and deeper texel densities
by mapping this branch geometry into the old reference rasters. Stock and
mixed End remain on their full-view paths. OpenGL only, no Iris loaded; all
nodes must provide eligible screen-space, positive-w geometry and a known
root-coordinate mapping. Reused sources stay full size until a conservative
union of their sampling footprints is known. Draw order and ownership are
unchanged. Both the parent matrix and shader sampling incorporate independent
crop rectangles; the crop shader keeps the exact aperture world geometry
and host depth pipeline. Candidate plans are value identities in the existing
dirty gate, not a separate animation/refresh trigger.

Run the same strict render/drawable setup and pinned muted artifact twice with
`-PportalPipPerf=branch -PportalPipCropProof=/private/location/marks.bin`,
first full and then with `-PportalPipCrop`. Use a fresh private proof filename
for each pair. The fixture compares identical three-window screen mask
classes before/after a compiled host gold block occlusion (exact mask/foreground
and ≤2% changed marker classifications); it guards real narrowed target
allocations and no warm reallocations. Report repaints normalized to sample
counts rather than asserting performance based on one pair. This is not raw
pixel/raster/shader parity outside the tested native aperture and has no
bearing on the End or on older physical hardware.

The first real crop run allocated 4,631,176 bytes vs 12,584,464 bytes but failed
strict raster parity. The follow-up compares after matched fixture settling
and keeps the marker threshold. It logs per-class differences and derives the
foreground witness from blocked-minus-open frames, not unrelated gold tones in
the original image. OpenGL crop now uses exact integer center mapping with
`texelFetch` through cropped parents, and projects the old full target scissor
onto the local raster instead of recalculating guard tiles in a different
viewport. The stock path still uses its unchanged nearest shader. The pure UV
affine helper remains useful for a future stable perspective path, not proof
that End sampling has been qualified.

Optional fault isolation: add `-PportalPipCropDetachedWitness` to the same
cropped branch fixture, without the A/B proof path. After the fixture sees
and settles the same three branches, it draws one matched full/cropped copy of
the static depth-three leaf terrain into scratch attachments on the **same
encoder**, with the identical mesh list, appearance and camera. The readback
compares the same texel lattice before any parent composition, excluding two
guard texels, and reports exact RGBA plus lime-marker changes. The diagnostic
does not include detached props or any parent stage, changes no default
path, does not run the A/B parity gate, and cannot report useful timings or
memory savings (the duplicate buffers are intentional).

If the leaf discrepancy reproduces there, inspect homogeneous transforms,
clip-generated triangles, interpolated depth, and legacy section sampling.
If native leaf texels agree, examine parent compositor depth, masks/stencil,
texel remapping, nested content or cross-run fixture drift. In both cases
keep the validated full-view/scissor renderer in the beta. Physical crop is
experimental even where it saves allocation bytes; no shipping feature
depends on these scratch passes.
