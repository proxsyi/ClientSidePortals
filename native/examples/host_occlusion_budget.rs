//! Deterministic workload estimate, not an in-game CPU/GPU benchmark.
use portal_core::visibility::{Axis, Box3, HostOcclusion};
use std::{hint::black_box, time::Instant};

fn main() {
    println!("opening | bounds origin | eye distance | hidden / candidates | median scout μs");
    for (width, height) in [(2., 3.), (8., 6.), (21., 21.)] {
        for phase in [0., 8.] {
            for distance in [4., 8., 16.] {
                measure(width, height, phase, distance);
            }
        }
    }
}

fn measure(width: f64, height: f64, phase: f64, distance: f64) {
    let eye = [0., 0., -distance];
    let mask = HostOcclusion::new(
        eye,
        [-width / 2., -height / 2., 0.],
        [width / 2., height / 2., 0.],
        Axis::Z,
        0.125,
    )
    .expect("fixed nondegenerate fixture");
    let mut candidates = Vec::new();
    let size = 16.;
    for forward in 0..8 {
        let z = f64::from(forward) * size;
        let far = z + size + distance;
        for horizontal in -8..8 {
            let x = f64::from(horizontal) * size + phase;
            for vertical in -4..4 {
                let y = f64::from(vertical) * size + phase;
                // Conservative outer cone for a square, forward, ~90-degree camera.
                // This is only a synthetic candidate grid: no game-world visibility,
                // empty-section pruning, material batching, or occupied terrain.
                if x > far || x + size < -far || y > far || y + size < -far {
                    continue;
                }
                let pad = 0.5;
                candidates.push(
                    Box3::new(
                        [x - pad, y - pad, z - pad],
                        [x + size + pad, y + size + pad, z + size + pad],
                    )
                    .expect("fixed finite ordered bounds"),
                );
            }
        }
    }
    let count = || {
        black_box(&candidates)
            .iter()
            .filter(|bounds| black_box(&mask).fully_hidden(**bounds))
            .count()
    };
    let hidden = count();
    let mut samples = [0.; 19];
    for sample in &mut samples {
        let start = Instant::now();
        for _ in 0..100 {
            debug_assert_eq!(hidden, count());
            black_box(count());
        }
        *sample = start.elapsed().as_secs_f64() * 10_000.;
    }
    samples.sort_by(f64::total_cmp);
    println!(
        "{width:>2}×{height:<2} | {phase:>3} blocks    | {distance:>3} blocks    | {hidden:>4} / {:<4} | {:>7.2}",
        candidates.len(),
        samples[samples.len() / 2]
    );
}
