use std::env;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

const TOP_LEVEL_FILES: &[&str] = &[
    "confluo_setup.py",
    "docker-compose.yml",
    ".env.example",
    "setup.sh",
];

const INCLUDE_DIRS: &[&str] = &["ai-bot", "custom-bridge", "stt", "relay"];

const EXCLUDED_DIRS: &[&str] = &[
    "tests",
    "__pycache__",
    ".pytest_cache",
    "data",
    "config",
    ".venv",
    "venv",
    "node_modules",
    ".git",
    "target",
    "dist",
    "build",
];

fn should_skip_file(name: &str) -> bool {
    if name == ".env"
        || name == ".DS_Store"
        || name == "registration.yaml"
        || (name.starts_with(".env.") && name != ".env.example")
    {
        return true;
    }
    let lower = name.to_ascii_lowercase();
    lower.ends_with(".pyc")
        || lower.ends_with(".pyo")
        || lower.ends_with("_test.go")
        || lower.ends_with(".db")
        || lower.ends_with(".sqlite")
        || lower.ends_with(".sqlite3")
        || lower.ends_with(".key")
        || lower.ends_with(".pem")
        || lower.contains("service-account")
}

fn is_executable(rel: &str, path: &Path) -> bool {
    if rel == "confluo_setup.py" || rel.ends_with(".sh") {
        return true;
    }
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt;
        if let Ok(meta) = fs::metadata(path) {
            return (meta.permissions().mode() & 0o111) != 0;
        }
    }
    false
}

fn collect_dir(base: &Path, dir: &Path, out: &mut Vec<(String, PathBuf)>) {
    println!("cargo:rerun-if-changed={}", dir.display());
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    for entry in entries.flatten() {
        let path = entry.path();
        let Some(name) = path.file_name().and_then(|n| n.to_str()) else {
            continue;
        };
        let Ok(file_type) = entry.file_type() else {
            continue;
        };
        if file_type.is_symlink() {
            continue;
        }
        if file_type.is_dir() {
            if EXCLUDED_DIRS.contains(&name) {
                continue;
            }
            collect_dir(base, &path, out);
        } else if file_type.is_file() {
            if should_skip_file(name) {
                continue;
            }
            if let Ok(rel) = path.strip_prefix(base) {
                let rel_str = rel.to_string_lossy().replace('\\', "/");
                out.push((rel_str, path));
            }
        }
    }
}

fn fnv1a_update(mut hash: u64, bytes: &[u8]) -> u64 {
    for &b in bytes {
        hash ^= b as u64;
        hash = hash.wrapping_mul(0x100000001b3);
    }
    hash
}

fn main() {
    let manifest_dir = PathBuf::from(env::var("CARGO_MANIFEST_DIR").expect("CARGO_MANIFEST_DIR"));
    let backend_dir = manifest_dir.join("../../..").join("backend");
    let out_dir = PathBuf::from(env::var("OUT_DIR").expect("OUT_DIR"));
    let out_path = out_dir.join("embedded_backend.rs");

    let mut files: Vec<(String, PathBuf)> = Vec::new();

    if backend_dir.join("confluo_setup.py").is_file() {
        println!("cargo:rerun-if-changed={}", backend_dir.display());
        for &name in TOP_LEVEL_FILES {
            let path = backend_dir.join(name);
            if fs::symlink_metadata(&path)
                .map(|m| m.file_type().is_file())
                .unwrap_or(false)
            {
                files.push((name.to_string(), path));
            }
        }
        for &subdir in INCLUDE_DIRS {
            let dir = backend_dir.join(subdir);
            if fs::symlink_metadata(&dir)
                .map(|m| m.file_type().is_dir())
                .unwrap_or(false)
            {
                collect_dir(&backend_dir, &dir, &mut files);
            }
        }
    }

    files.sort_by(|a, b| a.0.cmp(&b.0));

    let mut hash: u64 = 0xcbf29ce484222325;
    let mut generated = String::new();
    let mut entries_src = String::new();

    for (rel, path) in &files {
        println!("cargo:rerun-if-changed={}", path.display());
        let canon = fs::canonicalize(path).unwrap_or_else(|_| path.clone());
        let bytes = fs::read(&canon).expect("read embedded backend file");
        let exec = is_executable(rel, &canon);
        hash = fnv1a_update(hash, rel.as_bytes());
        hash = fnv1a_update(hash, &[0]);
        hash = fnv1a_update(hash, &bytes);
        hash = fnv1a_update(hash, &[if exec { 1 } else { 0 }]);
        entries_src.push_str(&format!(
            "    ({rel:?}, {exec}, include_bytes!({canon_str:?})),\n",
            rel = rel,
            exec = exec,
            canon_str = canon.to_string_lossy(),
        ));
    }

    let fingerprint = format!("{hash:016x}");
    generated.push_str(&format!(
        "pub const EMBEDDED_BACKEND_FINGERPRINT: &str = {fingerprint:?};\n"
    ));
    generated.push_str("pub const EMBEDDED_BACKEND_FILES: &[(&str, bool, &[u8])] = &[\n");
    generated.push_str(&entries_src);
    generated.push_str("];\n");

    let mut f = fs::File::create(&out_path).expect("create embedded_backend.rs");
    f.write_all(generated.as_bytes())
        .expect("write embedded_backend.rs");
}
