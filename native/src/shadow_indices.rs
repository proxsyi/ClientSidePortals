//! Fail-open prototype for filtering a shadow-only index stream.
//!
//! This module does not hook Minecraft, Iris or Sodium. A renderer adapter
//! must supply verified *final draw-order* provenance for every quad after
//! sorting/splitting, and issue a permit before the shadow pass only if it can
//! commit the exact same complete portal pose to the later composition.

use std::borrow::Cow;

const TRIANGLE_INDICES_PER_QUAD: usize = 6;

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct FrameKey {
    pub frame: u64,
    pub world: u64,
    pub view: u64,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct MeshKey {
    pub section: u64,
    pub revision: u64,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum DrawPass {
    TranslucentShadow,
    Other,
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum QuadOwner {
    PortalFilm(u64),
    Other,
    Unknown,
}

/// Adapter-issued authorization for one prepared portal in the current frame.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct ShadowPermit {
    pub frame: FrameKey,
    pub opening: u64,
}

pub struct QuadProvenance<'a> {
    pub mesh: MeshKey,
    pub owners_in_draw_order: &'a [QuadOwner],
}

/// Return the original stream unless all structural prerequisites match.
/// Preserve final triangle order and every index of any surviving quad.
pub fn shadow_indices<'a>(
    indices: &'a [u32],
    pass: DrawPass,
    frame: FrameKey,
    mesh: MeshKey,
    permit: Option<ShadowPermit>,
    provenance: Option<QuadProvenance<'_>>,
) -> Cow<'a, [u32]> {
    let (Some(permit), Some(provenance)) = (permit, provenance) else {
        return Cow::Borrowed(indices);
    };
    let owners = provenance.owners_in_draw_order;
    if pass != DrawPass::TranslucentShadow
        || permit.frame != frame
        || provenance.mesh != mesh
        || !indices.len().is_multiple_of(TRIANGLE_INDICES_PER_QUAD)
        || owners.len() != indices.len() / TRIANGLE_INDICES_PER_QUAD
    {
        return Cow::Borrowed(indices);
    }

    let selected_film = QuadOwner::PortalFilm(permit.opening);
    let removed = owners
        .iter()
        .filter(|owner| **owner == selected_film)
        .count();
    if removed == 0 {
        return Cow::Borrowed(indices);
    }
    let mut filtered = Vec::with_capacity(indices.len() - removed * TRIANGLE_INDICES_PER_QUAD);
    for (quad, owner) in indices.chunks_exact(TRIANGLE_INDICES_PER_QUAD).zip(owners) {
        if *owner != selected_film {
            filtered.extend_from_slice(quad);
        }
    }
    Cow::Owned(filtered)
}

#[cfg(test)]
mod tests {
    use super::*;

    const FRAME: FrameKey = FrameKey {
        frame: 19,
        world: 2,
        view: 3,
    };
    const MESH: MeshKey = MeshKey {
        section: 7,
        revision: 41,
    };
    const PERMIT: ShadowPermit = ShadowPermit {
        frame: FRAME,
        opening: 12,
    };

    fn plan<'a>(
        indices: &'a [u32],
        pass: DrawPass,
        frame: FrameKey,
        mesh: MeshKey,
        permit: Option<ShadowPermit>,
        owners: &[QuadOwner],
    ) -> Cow<'a, [u32]> {
        shadow_indices(
            indices,
            pass,
            frame,
            mesh,
            permit,
            Some(QuadProvenance {
                mesh: MESH,
                owners_in_draw_order: owners,
            }),
        )
    }

    #[test]
    fn removes_only_selected_portal_film_in_final_draw_order() {
        let source: Vec<u32> = (0..30).rev().collect();
        let owners = [
            QuadOwner::Other,
            QuadOwner::PortalFilm(12),
            QuadOwner::Unknown,
            QuadOwner::PortalFilm(7),
            QuadOwner::PortalFilm(12),
        ];
        let original = source.clone();
        let result = plan(
            &source,
            DrawPass::TranslucentShadow,
            FRAME,
            MESH,
            Some(PERMIT),
            &owners,
        );
        assert_eq!(result.as_ref(), [&source[..6], &source[12..24]].concat());
        assert_eq!(source, original);
    }

    #[test]
    fn preserves_normal_rendering_and_falls_back_without_exact_current_frame() {
        let indices = [0, 1, 2, 2, 3, 0];
        let owners = [QuadOwner::PortalFilm(12)];
        for (pass, frame, mesh, permit) in [
            (DrawPass::Other, FRAME, MESH, Some(PERMIT)),
            (DrawPass::TranslucentShadow, FRAME, MESH, None),
            (
                DrawPass::TranslucentShadow,
                FrameKey { frame: 20, ..FRAME },
                MESH,
                Some(PERMIT),
            ),
            (
                DrawPass::TranslucentShadow,
                FrameKey { view: 4, ..FRAME },
                MESH,
                Some(PERMIT),
            ),
            (
                DrawPass::TranslucentShadow,
                FrameKey { world: 3, ..FRAME },
                MESH,
                Some(PERMIT),
            ),
            (
                DrawPass::TranslucentShadow,
                FRAME,
                MeshKey {
                    revision: 42,
                    ..MESH
                },
                Some(PERMIT),
            ),
        ] {
            assert!(matches!(
                plan(&indices, pass, frame, mesh, permit, &owners),
                Cow::Borrowed(_)
            ));
        }
    }

    #[test]
    fn preserves_unknown_missing_and_mismatched_layouts() {
        let indices = [0, 1, 2, 2, 3, 0];
        for owners in [
            &[][..],
            &[QuadOwner::Unknown][..],
            &[QuadOwner::Other][..],
            &[QuadOwner::PortalFilm(13)][..],
            &[QuadOwner::PortalFilm(12); 2][..],
        ] {
            assert!(matches!(
                plan(
                    &indices,
                    DrawPass::TranslucentShadow,
                    FRAME,
                    MESH,
                    Some(PERMIT),
                    owners
                ),
                Cow::Borrowed(_)
            ));
        }
        assert!(matches!(
            plan(
                &indices[..5],
                DrawPass::TranslucentShadow,
                FRAME,
                MESH,
                Some(PERMIT),
                &[QuadOwner::PortalFilm(12)]
            ),
            Cow::Borrowed(_)
        ));
        assert!(matches!(
            shadow_indices(
                &indices,
                DrawPass::TranslucentShadow,
                FRAME,
                MESH,
                Some(PERMIT),
                None
            ),
            Cow::Borrowed(_)
        ));
    }

    #[test]
    fn all_matching_quads_can_leave_an_empty_shadow_batch() {
        let indices = [0, 1, 2, 2, 3, 0];
        let result = plan(
            &indices,
            DrawPass::TranslucentShadow,
            FRAME,
            MESH,
            Some(PERMIT),
            &[QuadOwner::PortalFilm(12)],
        );
        assert!(matches!(result, Cow::Owned(ref v) if v.is_empty()));
    }
}
