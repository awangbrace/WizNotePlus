use std::process::Command;

fn main() {
    if let Ok(output) = Command::new("git").args(["rev-parse", "--git-path", "HEAD"]).output() {
        if output.status.success() {
            if let Ok(head_path) = String::from_utf8(output.stdout) {
                let head_path = head_path.trim();
                if !head_path.is_empty() {
                    println!("cargo:rerun-if-changed={head_path}");
                }
            }
        }
    }
    let git_hash = Command::new("git")
        .args(["rev-parse", "--short", "HEAD"])
        .output()
        .ok()
        .filter(|o| o.status.success())
        .and_then(|o| String::from_utf8(o.stdout).ok())
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "unknown".to_string());
    let target = std::env::var("TARGET").unwrap_or_else(|_| "unknown".to_string());
    println!("cargo:rustc-env=APP_GIT_HASH={git_hash}");
    println!("cargo:rustc-env=APP_BUILD_TARGET={target}");
    tauri_build::build()
}
