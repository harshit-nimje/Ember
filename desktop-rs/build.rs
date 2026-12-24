use std::{env, process::Command};
fn main() {
    if env::var("CARGO_CFG_WINDOWS").is_err() {
        return;
    }
    let out = format!("{}/icon.o", env::var("OUT_DIR").unwrap());
    let ok = Command::new("x86_64-w64-mingw32-windres").args(["icon.rc", &out]).status().unwrap().success();
    assert!(ok, "windres failed");
    println!("cargo:rustc-link-arg-bins={out}");
}
