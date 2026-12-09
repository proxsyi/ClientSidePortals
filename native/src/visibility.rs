//! A conservative clipping volume extending the viewer's rays through a portal opening.
//! This selects candidate geometry; a pixel mask is still needed to clip draw output.

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Axis {
    X,
    Y,
    Z,
}

impl Axis {
    const fn index(self) -> usize {
        match self {
            Self::X => 0,
            Self::Y => 1,
            Self::Z => 2,
        }
    }
}

type Point = [f64; 3];

#[derive(Debug, Clone, Copy)]
pub struct Box3 {
    min: Point,
    max: Point,
}

impl Box3 {
    pub fn new(min: Point, max: Point) -> Option<Self> {
        (finite(min) && finite(max) && (0..3).all(|i| min[i] <= max[i]))
            .then_some(Self { min, max })
    }
}

#[derive(Debug, Clone, Copy)]
struct Plane {
    normal: Point,
    origin: Point,
}

impl Plane {
    fn max_distance(self, bounds: Box3) -> f64 {
        // The positive support vertex has the greatest signed distance from this plane.
        let corner = std::array::from_fn(|i| {
            if self.normal[i] >= 0.0 {
                bounds.max[i]
            } else {
                bounds.min[i]
            }
        });
        dot(self.normal, sub(corner, self.origin))
    }
}

#[derive(Debug, Clone, Copy)]
pub struct PortalView {
    planes: [Plane; 5],
}

impl PortalView {
    /// The opening is in the destination coordinate space after transforming the camera.
    /// The normal axis is the constant coordinate of both opposed corners.
    /// `padding` expands candidate selection only; it must not expand the pixel mask.
    pub fn new(
        eye: Point,
        min: Point,
        max: Point,
        normal_axis: Axis,
        padding: f64,
    ) -> Option<Self> {
        const EPS: f64 = 1e-8;
        let n = normal_axis.index();
        let u = (n + 1) % 3;
        let v = (n + 2) % 3;
        if !finite(eye)
            || !finite(min)
            || !finite(max)
            || !padding.is_finite()
            || padding < 0.0
            || min[n] != max[n]
            || min[u] >= max[u]
            || min[v] >= max[v]
            || (eye[n] - min[n]).abs() <= EPS
        {
            return None;
        }
        let point = |a, b| {
            let mut p = min;
            p[u] = a;
            p[v] = b;
            p
        };
        let corners = [
            point(min[u] - padding, min[v] - padding),
            point(max[u] + padding, min[v] - padding),
            point(max[u] + padding, max[v] + padding),
            point(min[u] - padding, max[v] + padding),
        ];
        let middle = point(min[u] / 2.0 + max[u] / 2.0, min[v] / 2.0 + max[v] / 2.0);
        let middle_ray = sub(middle, eye);
        let mut through = [0.0; 3];
        through[n] = if eye[n] < min[n] { 1.0 } else { -1.0 };
        let mut planes = [Plane {
            normal: through,
            origin: min,
        }; 5];
        for i in 0..4 {
            let mut normal = cross(sub(corners[i], eye), sub(corners[(i + 1) % 4], eye));
            let interior = dot(normal, middle_ray);
            if !finite(normal) || !interior.is_finite() || interior.abs() <= EPS {
                return None;
            }
            if interior < 0.0 {
                normal = normal.map(|x| -x);
            }
            planes[i] = Plane {
                normal,
                origin: eye,
            };
        }
        Some(Self { planes })
    }

    /// False means definitely outside. True includes partially intersecting sections.
    pub fn may_intersect(&self, bounds: Box3) -> bool {
        self.planes.iter().all(|plane| {
            let distance = plane.max_distance(bounds);
            !distance.is_finite() || distance >= -1e-8
        })
    }
}

fn finite(p: Point) -> bool {
    p.into_iter().all(f64::is_finite)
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

    fn box_at(min: Point, max: Point) -> Box3 {
        Box3::new(min, max).unwrap()
    }

    #[test]
    fn rejects_geometry_in_front_of_or_to_the_side_of_the_opening() {
        let view =
            PortalView::new([0., 0., -2.], [-1., -1., 0.], [1., 1., 0.], Axis::Z, 0.).unwrap();
        assert!(view.may_intersect(box_at([-1., -1., 1.], [1., 1., 2.])));
        assert!(!view.may_intersect(box_at([-1., -1., -1.], [1., 1., -0.1])));
        assert!(!view.may_intersect(box_at([3., -1., 1.], [4., 1., 2.])));
        assert!(view.may_intersect(box_at([1.9, -1., 1.], [4., 1., 2.])));
    }

    #[test]
    fn looks_through_a_horizontal_portal_from_both_sides() {
        let lo = [-1., 0., -1.];
        let hi = [1., 0., 1.];
        for sign in [1., -1.] {
            let view = PortalView::new([0., 2. * sign, 0.], lo, hi, Axis::Y, 0.).unwrap();
            let y = -3. * sign;
            assert!(view.may_intersect(box_at([0., y, 0.], [0., y, 0.])));
            assert!(!view.may_intersect(box_at([0., -y, 0.], [0., -y, 0.])));
        }
    }

    #[test]
    fn hidden_padding_includes_sections_near_the_clip_edge() {
        let a = [2., 0., 0.];
        let lo = [0., -1., -1.];
        let hi = [0., 1., 1.];
        let section = box_at([-1., 1.6, 0.], [-1., 1.6, 0.]);
        assert!(
            !PortalView::new(a, lo, hi, Axis::X, 0.)
                .unwrap()
                .may_intersect(section)
        );
        assert!(
            PortalView::new(a, lo, hi, Axis::X, 0.25)
                .unwrap()
                .may_intersect(section)
        );
    }

    #[test]
    fn degeneracy_has_no_candidate_volume() {
        assert!(PortalView::new([0.; 3], [-1., -1., 0.], [1., 1., 0.], Axis::Z, 0.).is_none());
        assert!(PortalView::new([0., 0., -2.], [0.; 3], [1., 0., 0.], Axis::Z, 0.).is_none());
        assert!(Box3::new([f64::NAN, 0., 0.], [1.; 3]).is_none());
    }
}
