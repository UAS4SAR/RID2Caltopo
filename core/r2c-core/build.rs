use std::env;
use std::path::PathBuf;

fn main() {
    let manifest = PathBuf::from(env::var("CARGO_MANIFEST_DIR").unwrap());
    let bearing = manifest.join("../../apple/Sources/CBtrxBearing");
    let sources = [
        "btrx_bearing.c",
        "bb_clock.c",
        "bb_pose.c",
        "bb_pattern.c",
        "bb_grid.c",
        "bb_tiles.c",
        "bb_diversity.c",
        "bb_lag.c",
        "bb_estimate.c",
        "bb_render.c",
        "bb_siphash.c",
        "bb_steer.c",
        "bb_src.c",
        "bb_ident.c",
        "bb_company.c",
    ];

    let mut build = cc::Build::new();
    build
        .include(bearing.join("include"))
        .include(&bearing)
        .flag_if_supported("-std=c11")
        .flag_if_supported("-O2")
        .flag_if_supported("-ffp-contract=off")
        .flag_if_supported("-fno-strict-aliasing")
        .warnings(false);
    for source in sources {
        let path = bearing.join(source);
        println!("cargo:rerun-if-changed={}", path.display());
        build.file(path);
    }
    println!(
        "cargo:rerun-if-changed={}",
        bearing.join("include/btrx_bearing.h").display()
    );
    println!(
        "cargo:rerun-if-changed={}",
        bearing.join("bb_internal.h").display()
    );
    build.compile("btrx_bearing_core");

    cc::Build::new()
        .file(manifest.join("csrc/r2c_bearing_shim.c"))
        .include(bearing.join("include"))
        .flag_if_supported("-std=c11")
        .flag_if_supported("-O2")
        .flag_if_supported("-ffp-contract=off")
        .compile("r2c_bearing_shim");
    println!(
        "cargo:rerun-if-changed={}",
        manifest.join("csrc/r2c_bearing_shim.c").display()
    );

    println!("cargo:rustc-link-lib=m");
    let target = env::var("TARGET").unwrap_or_default();
    // Android's pthread lives in libc. Apple uses libSystem. Host Linux needs -lpthread.
    if target.contains("linux") && !target.contains("android") {
        println!("cargo:rustc-link-lib=pthread");
    }
}
