// Embed only regular files matching the shared /look/ filename rule.
// The HTTP handler never opens a path supplied by a request.
use std::{env, fs, path::PathBuf};

fn main() -> std::io::Result<()> {
    let dir = "../pingthrough_files/look";
    println!("cargo:rerun-if-changed={dir}");
    let mut entries = Vec::new();
    for entry in fs::read_dir(dir)? {
        let file = entry?;
        if !file.file_type()?.is_file() {
            continue;
        }
        let Ok(name) = file.file_name().into_string() else {
            continue;
        };
        let Some((stem, ext)) = name.split_once('.') else {
            continue;
        };
        let word = |c: char| c.is_alphanumeric() || c == '_';
        if stem.is_empty()
            || ext.is_empty()
            || !stem.chars().all(|c| word(c) || c == '-')
            || !ext.chars().all(word)
        {
            continue;
        }
        let mime = match ext {
            "css" => "text/css; charset=utf-8",
            "js" => "text/javascript; charset=utf-8",
            "woff2" => "font/woff2",
            "png" => "image/png",
            "webp" => "image/webp",
            _ => "text/plain; charset=utf-8",
        };
        let path = file.path().canonicalize()?;
        entries.push(format!(
            r#"("/look/{name}", {mime:?}, include_bytes!({path:?}))"#
        ));
    }
    entries.sort();
    let output = PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("look.rs");
    fs::write(output, format!("&[{}]", entries.join(",\n")))
}
