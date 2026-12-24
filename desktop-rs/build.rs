use std::{env, process::Command};
fn main() {
    if env::var("CARGO_CFG_WINDOWS").is_err() {
        return;
    }
    let out = format!("{}/icon.o", env::var("OUT_DIR").unwrap());
    // The Windows SDK's rc.exe when it is on PATH (CI has it), windres otherwise.
    let ok = if Command::new("rc").arg("/?").output().is_ok() {
        Command::new("rc").args(["/nologo", "/fo", &out, "icon.rc"]).status().unwrap().success()
    } else {
        Command::new("x86_64-w64-mingw32-windres").args(["icon.rc", &out]).status().unwrap().success()
    };
    assert!(ok, "compiling icon.rc failed");
    println!("cargo:rustc-link-arg-bins={out}");
}
