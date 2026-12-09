//! Connected End portal tiles at one height. The precise tile set is the aperture,
//! including holes around the exit fountain, not the rectangle surrounding it.

use std::collections::{BTreeSet, VecDeque};

/// Refuse an unexpectedly large connected component instead of clipping it to a misleading size.
pub const MAX_END_TILES: usize = 128;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct EndOpening {
    pub y: i32,
    tiles: BTreeSet<(i32, i32)>,
}

impl EndOpening {
    /// `is_lit` should return false for unloaded columns and any non-portal tile.
    pub fn detect(start: [i32; 3], mut is_lit: impl FnMut([i32; 3]) -> bool) -> Option<Self> {
        let [sx, y, sz] = start;
        if !is_lit(start) {
            return None;
        }
        let mut tiles = BTreeSet::from([(sx, sz)]);
        let mut seen = BTreeSet::from([(sx, sz)]);
        let mut frontier = VecDeque::from([(sx, sz)]);
        while let Some((x, z)) = frontier.pop_front() {
            for (dx, dz) in [(1, 0), (0, 1), (-1, 0), (0, -1)] {
                let Some(nx) = x.checked_add(dx) else {
                    continue;
                };
                let Some(nz) = z.checked_add(dz) else {
                    continue;
                };
                if !seen.insert((nx, nz)) || !is_lit([nx, y, nz]) {
                    continue;
                }
                if tiles.len() == MAX_END_TILES {
                    return None;
                }
                tiles.insert((nx, nz));
                frontier.push_back((nx, nz));
            }
        }
        Some(Self { y, tiles })
    }

    /// Deterministic order makes the portal's identity independent of the starting tile.
    pub fn tiles(&self) -> impl Iterator<Item = [i32; 3]> + '_ {
        self.tiles.iter().map(move |&(x, z)| [x, self.y, z])
    }

    pub fn contains(&self, pos: [i32; 3]) -> bool {
        pos[1] == self.y && self.tiles.contains(&(pos[0], pos[2]))
    }

    /// One quad per occupied tile, so a bedrock island or any other hole is never overdrawn.
    pub fn mask_quads(&self, surface_in_block: f64) -> impl Iterator<Item = [[f64; 3]; 4]> + '_ {
        self.tiles().map(move |[x, y, z]: [i32; 3]| {
            let (x, y, z) = (f64::from(x), f64::from(y) + surface_in_block, f64::from(z));
            [
                [x, y, z],
                [x + 1.0, y, z],
                [x + 1.0, y, z + 1.0],
                [x, y, z + 1.0],
            ]
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_a_standard_entry_independently_of_hit_tile() {
        let field = |[x, y, z]: [i32; 3]| y == 64 && (-2..=0).contains(&x) && (1..=3).contains(&z);
        let side = EndOpening::detect([-2, 64, 1], field).unwrap();
        let middle = EndOpening::detect([-1, 64, 2], field).unwrap();
        assert_eq!(side, middle);
        assert_eq!(side.tiles().count(), 9);
        assert_eq!(side.mask_quads(0.75).next().unwrap()[0], [-2.0, 64.75, 1.0]);
    }

    #[test]
    fn exit_fountain_holes_and_other_heights_are_not_masked() {
        let ring = |[x, y, z]: [i32; 3]| {
            y == 60 && (0..=4).contains(&x) && (0..=4).contains(&z) && (x != 2 || z != 2)
        };
        let exit = EndOpening::detect([0, 60, 0], ring).unwrap();
        assert_eq!(exit.mask_quads(0.75).count(), 24);
        assert!(!exit.contains([2, 60, 2]));
        assert!(!exit.contains([0, 61, 0]));
    }

    #[test]
    fn refuses_unbounded_or_unlit_inputs() {
        assert!(EndOpening::detect([0, 0, 0], |_| true).is_none());
        assert!(EndOpening::detect([0, 0, 0], |_| false).is_none());
    }
}
