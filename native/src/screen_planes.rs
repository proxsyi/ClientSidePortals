//! Conservative support-point culling for screen-space portal selection.

const PLANES: usize = 6;
const COEFFICIENTS: usize = PLANES * 4;
type Plane = [f64; 4];

fn outside([x, y, z, d]: Plane, min: [f32; 3]) -> bool {
    let support = |coefficient: f64, coordinate: f32| {
        coefficient * (f64::from(coordinate) + if coefficient >= 0.0 { 16.0 } else { 0.0 })
    };
    let a = support(x, min[0]);
    let b = support(y, min[1]);
    let c = support(z, min[2]);
    let tolerance = 1e-5 + (a.abs() + b.abs() + c.abs() + d.abs()) * 1e-6;
    a + b + c + d < -tolerance
}

fn accepts(planes: &[f64; COEFFICIENTS], min: [f32; 3]) -> bool {
    !min.into_iter().all(f32::is_finite)
        || !planes.iter().all(|coefficient| coefficient.is_finite())
        || !planes
            .chunks_exact(4)
            .any(|p| outside([p[0], p[1], p[2], p[3]], min))
}

/// ABI version for the client geometry adapter.
#[unsafe(no_mangle)]
pub extern "C" fn csp_screen_planes_abi() -> i32 {
    2
}

/// Returns 1 if a section must be kept and 0 if definitely outside.
///
/// # Safety
/// A nonnull pointer must reference 24 aligned native-endian doubles for the duration of this
/// call. The adapter supplies immutable per-view data; the native function never retains it.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn csp_screen_planes_accept(
    planes: *const [f64; COEFFICIENTS],
    x: f32,
    y: f32,
    z: f32,
) -> i32 {
    if planes.is_null() {
        return 1;
    }
    i32::from(accepts(unsafe { &*planes }, [x, y, z]))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn uses_the_positive_support_corner() {
        let mut planes = [0.0; COEFFICIENTS];
        planes[..4].copy_from_slice(&[1., 0., 0., -5.]);
        assert!(accepts(&planes, [-11., 0., 0.]));
        assert!(!accepts(&planes, [-12., 0., 0.]));
        planes[..4].copy_from_slice(&[-1., 0., 0., 10.]);
        assert!(accepts(&planes, [10., 0., 0.]));
        assert!(!accepts(&planes, [11., 0., 0.]));
    }

    #[test]
    fn exit_plane_participates_in_the_same_check() {
        let mut planes = [0.0; COEFFICIENTS];
        planes[20..24].copy_from_slice(&[0., 0., 1., 0.75]);
        assert!(!accepts(&planes, [0., 0., -32.]));
        assert!(accepts(&planes, [0., 0., -16.]));
        assert!(accepts(&planes, [0., 0., 0.]));
    }

    #[test]
    fn keeps_indeterminate_or_boundary_cases() {
        let mut planes = [0.0; COEFFICIENTS];
        planes[..4].copy_from_slice(&[1., 0., 0., -15.999_999]);
        assert!(accepts(&planes, [0., 0., 0.]));
        planes[4] = f64::NAN;
        assert!(accepts(&planes, [-100., 0., 0.]));
        assert_eq!(
            unsafe { csp_screen_planes_accept(core::ptr::null(), 0., 0., 0.) },
            1
        );
    }
}
