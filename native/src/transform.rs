//! Rigid transforms between pairs of oriented apertures, without scaling unequal frames.

use crate::visibility::Axis;

type Point = [f64; 3];

#[derive(Clone, Copy, Debug)]
pub struct PortalFrame {
    center: Point,
    basis: [Point; 3],
}

impl PortalFrame {
    /// `outward` is the normal of the face visible from the corresponding world's approach side.
    /// `up` is a perpendicular cardinal direction (for an End opening this is an in-plane axis).
    pub fn new(center: Point, outward: Axis, positive: bool, up: Axis) -> Option<Self> {
        if outward == up || !center.into_iter().all(f64::is_finite) {
            return None;
        }
        let normal = unit(outward, if positive { 1.0 } else { -1.0 });
        let up = unit(up, 1.0);
        let right = cross(up, normal);
        Some(Self {
            center,
            basis: [right, up, normal],
        })
    }

    pub fn transform_to(self, other: Self) -> PortalTransform {
        PortalTransform {
            source: self,
            target: other,
        }
    }
}

#[derive(Clone, Copy, Debug)]
pub struct PortalTransform {
    source: PortalFrame,
    target: PortalFrame,
}

impl PortalTransform {
    /// Map the source-side camera through the plane. Its corresponding destination view is
    /// evaluated from behind the destination plane, looking into the destination's visible side.
    pub fn point(self, point: Point) -> Point {
        add(
            self.target.center,
            self.vector(sub(point, self.source.center)),
        )
    }

    /// Apply the proper 180 degree turn about the portal's local up axis, not a reflection.
    pub fn vector(self, vector: Point) -> Point {
        let local = self.source.basis.map(|axis| dot(vector, axis));
        let [right, up, normal] = self.target.basis;
        std::array::from_fn(|i| -right[i] * local[0] + up[i] * local[1] - normal[i] * local[2])
    }

    pub fn inverse(self) -> Self {
        self.target.transform_to(self.source)
    }
}

fn unit(axis: Axis, sign: f64) -> Point {
    match axis {
        Axis::X => [sign, 0.0, 0.0],
        Axis::Y => [0.0, sign, 0.0],
        Axis::Z => [0.0, 0.0, sign],
    }
}
fn add(a: Point, b: Point) -> Point {
    std::array::from_fn(|i| a[i] + b[i])
}
fn sub(a: Point, b: Point) -> Point {
    std::array::from_fn(|i| a[i] - b[i])
}
fn dot(a: Point, b: Point) -> f64 {
    (0..3).map(|i| a[i] * b[i]).sum()
}
fn cross(a: Point, b: Point) -> Point {
    std::array::from_fn(|i| {
        let j = (i + 1) % 3;
        let k = (i + 2) % 3;
        a[j] * b[k] - a[k] * b[j]
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn vertical_crossing_maps_approach_and_look_to_destination() {
        let a = PortalFrame::new([1.0, 281.0, 2.5], Axis::Z, false, Axis::Y).unwrap();
        let b = PortalFrame::new([5.0, 49.0, -2.5], Axis::Z, true, Axis::Y).unwrap();
        let view = a.transform_to(b);
        assert_eq!(view.point([1.0, 282.5, -1.5]), [5.0, 50.5, -6.5]);
        assert_eq!(view.vector([0.0, 0.0, 1.0]), [0.0, 0.0, 1.0]);
    }

    #[test]
    fn rotations_preserve_lengths_and_round_trip_without_scaling() {
        let a = PortalFrame::new([2.; 3], Axis::Z, true, Axis::Y).unwrap();
        let b = PortalFrame::new([22., 64., -8.], Axis::X, false, Axis::Y).unwrap();
        let view = a.transform_to(b);
        let v = [1., 2., 3.];
        assert_eq!(dot(v, v), dot(view.vector(v), view.vector(v)));
        assert_eq!(view.inverse().point(view.point(v)), v);
    }

    #[test]
    fn horizontal_approach_rotates_to_vertical_look_without_reflection() {
        let a = PortalFrame::new([0.; 3], Axis::Y, true, Axis::Z).unwrap();
        let b = PortalFrame::new([0.; 3], Axis::X, true, Axis::Y).unwrap();
        let view = a.transform_to(b);
        assert_eq!(view.vector([0., -1., 0.]), [1., 0., 0.]);
        let x = view.vector([1., 0., 0.]);
        let y = view.vector([0., 1., 0.]);
        let z = view.vector([0., 0., 1.]);
        assert_eq!(cross(x, y), z);
    }

    #[test]
    fn rejects_a_degenerate_basis() {
        assert!(PortalFrame::new([0.; 3], Axis::Y, true, Axis::Y).is_none());
        assert!(PortalFrame::new([f64::NAN; 3], Axis::X, true, Axis::Y).is_none());
    }
}
