//! Persistent ASLR-safe on-device relocatable JIT code cache.
//! Format: append-only binary log `<cache_dir>/acjit-v1-<arch>-<pe_sha16>.bin`.

use crate::arena::{CodeTable, WxArena};
use crate::cpu::AcJitFn;
use crate::helpers::HELPER_COUNT;
use crate::lower::{patch_relocs, CompiledCode};
use std::fs::{self, File, OpenOptions};
use std::io::{BufWriter, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::Mutex;

pub const CACHE_MAGIC: &[u8; 8] = b"ACJIT005";
pub const CACHE_VERSION: u32 = 5;
pub const RECORD_MAGIC: u32 = 0x5245_4331; // "REC1"

pub const FLAG_EH_BODY: u32 = 1;

/// Write a complete ASLR-safe relocatable ARM64 AOT code bundle compatible with
/// `DiskCache::open_and_load()`. Unharvested functions fall back seamlessly to Lazy JIT.
pub fn write_aot_bundle(
    out_path: &Path,
    pe_size: u64,
    records: &[(u32, u32, CompiledCode)],
) -> std::io::Result<u64> {
    if let Some(parent) = out_path.parent() {
        fs::create_dir_all(parent)?;
    }
    let tmp = out_path.with_extension("bin.tmp");
    let file = File::create(&tmp)?;
    let mut w = BufWriter::with_capacity(4 * 1024 * 1024, file);
    let mut hdr = [0u8; 24];
    hdr[0..8].copy_from_slice(CACHE_MAGIC);
    hdr[8..12].copy_from_slice(&CACHE_VERSION.to_le_bytes());
    hdr[12..16].copy_from_slice(&(HELPER_COUNT as u32).to_le_bytes());
    hdr[16..24].copy_from_slice(&pe_size.to_le_bytes());
    w.write_all(&hdr)?;
    let mut total = 24u64;
    for (va, flags, compiled) in records {
        let mut rh = [0u8; 20];
        rh[0..4].copy_from_slice(&RECORD_MAGIC.to_le_bytes());
        rh[4..8].copy_from_slice(&va.to_le_bytes());
        rh[8..12].copy_from_slice(&flags.to_le_bytes());
        rh[12..16].copy_from_slice(&(compiled.bytes.len() as u32).to_le_bytes());
        rh[16..20].copy_from_slice(&(compiled.relocs.len() as u32).to_le_bytes());
        w.write_all(&rh)?;
        for &(off, id) in &compiled.relocs {
            let mut rb = [0u8; 8];
            rb[0..4].copy_from_slice(&off.to_le_bytes());
            rb[4..6].copy_from_slice(&id.to_le_bytes());
            w.write_all(&rb)?;
        }
        w.write_all(&compiled.bytes)?;
        total += 20 + (compiled.relocs.len() as u64) * 8 + (compiled.bytes.len() as u64);
    }
    w.flush()?;
    drop(w);
    fs::rename(&tmp, out_path)?;
    Ok(total)
}

fn load_cache_file(
    path: &Path,
    pe_size: u64,
    arena: &WxArena,
    main_table: &CodeTable,
    eh_body_table: &CodeTable,
) -> (bool, u64, u64) {
    let mut loaded = 0u64;
    let mut valid_len = 0u64;
    let mut header_ok = false;

    if let Ok(mut f) = File::open(path) {
        let mut hdr = [0u8; 24];
        if f.read_exact(&mut hdr).is_ok()
            && &hdr[0..8] == CACHE_MAGIC
            && u32::from_le_bytes(hdr[8..12].try_into().unwrap()) == CACHE_VERSION
            && u32::from_le_bytes(hdr[12..16].try_into().unwrap()) == HELPER_COUNT as u32
            && u64::from_le_bytes(hdr[16..24].try_into().unwrap()) == pe_size
        {
            header_ok = true;
            valid_len = 24;
            let mut rec_hdr = [0u8; 20];
            let mut pending_meta: Vec<(u32, u32)> = Vec::new();
            let mut pending_code: Vec<Vec<u8>> = Vec::new();
            while f.read_exact(&mut rec_hdr).is_ok() {
                let rmagic = u32::from_le_bytes(rec_hdr[0..4].try_into().unwrap());
                if rmagic != RECORD_MAGIC {
                    break;
                }
                let va = u32::from_le_bytes(rec_hdr[4..8].try_into().unwrap());
                let flags = u32::from_le_bytes(rec_hdr[8..12].try_into().unwrap());
                let code_len = u32::from_le_bytes(rec_hdr[12..16].try_into().unwrap()) as usize;
                let reloc_count = u32::from_le_bytes(rec_hdr[16..20].try_into().unwrap()) as usize;
                if code_len == 0 || code_len > 4 * 1024 * 1024 || reloc_count > 65536 {
                    break;
                }
                let mut rel_buf = vec![0u8; reloc_count * 8];
                if f.read_exact(&mut rel_buf).is_err() {
                    break;
                }
                let mut code_buf = vec![0u8; code_len];
                if f.read_exact(&mut code_buf).is_err() {
                    break;
                }
                let mut relocs = Vec::with_capacity(reloc_count);
                for i in 0..reloc_count {
                    let off = u32::from_le_bytes(rel_buf[i * 8..i * 8 + 4].try_into().unwrap());
                    let id = u16::from_le_bytes(rel_buf[i * 8 + 4..i * 8 + 6].try_into().unwrap());
                    relocs.push((off, id));
                }
                if patch_relocs(&mut code_buf, &relocs).is_err() {
                    break;
                }
                pending_meta.push((va, flags));
                pending_code.push(code_buf);
                valid_len += 20 + (reloc_count as u64) * 8 + (code_len as u64);
            }
            if !pending_code.is_empty() {
                let slices: Vec<&[u8]> = pending_code.iter().map(|v| v.as_slice()).collect();
                if let Ok(ptrs) = arena.emit_batch(&slices) {
                    for ((va, flags), ptr) in pending_meta.into_iter().zip(ptrs.into_iter()) {
                        let func: AcJitFn = unsafe { core::mem::transmute(ptr) };
                        if (flags & FLAG_EH_BODY) != 0 {
                            eh_body_table.insert(va, func);
                        } else {
                            main_table.insert(va, func);
                        }
                        loaded += 1;
                    }
                } else {
                    header_ok = false;
                    valid_len = 0;
                }
            }
        }
    }
    (header_ok, loaded, valid_len)
}

pub struct DiskCache {
    path: PathBuf,
    writer: Mutex<Option<File>>,
}

impl DiskCache {
    pub fn open_and_load(
        cache_dir: &str,
        pe_sha16: &str,
        pe_size: u64,
        arena: &WxArena,
        main_table: &CodeTable,
        eh_body_table: &CodeTable,
    ) -> (Option<Self>, u64) {
        if cache_dir.is_empty() {
            return (None, 0);
        }
        let dir = PathBuf::from(cache_dir);
        if fs::create_dir_all(&dir).is_err() {
            return (None, 0);
        }
        let arch = if cfg!(target_arch = "aarch64") {
            "aarch64"
        } else if cfg!(target_arch = "x86_64") {
            "x86_64"
        } else {
            "other"
        };

        // 1. Load optional read-only Self-Build AOT bundle first (if seeded from APK assets/aot/).
        let aot_path = dir.join(format!("acjit-v{CACHE_VERSION}-{arch}-aot-{pe_sha16}.bin"));
        let (_, aot_loaded, aot_bytes) = if aot_path.is_file() {
            load_cache_file(&aot_path, pe_size, arena, main_table, eh_body_table)
        } else {
            (false, 0, 0)
        };
        if aot_loaded > 0 {
            eprintln!(
                "ac_jit_aot path={} loaded={} bytes={}",
                aot_path.display(),
                aot_loaded,
                aot_bytes
            );
        }

        // 2. Load mutable Lazy-JIT cache on top (any unharvested functions append here).
        let path = dir.join(format!("acjit-v{CACHE_VERSION}-{arch}-{pe_sha16}.bin"));
        let (header_ok, jit_loaded, valid_len) =
            load_cache_file(&path, pe_size, arena, main_table, eh_body_table);
        let loaded = aot_loaded + jit_loaded;

        let writer = if header_ok {
            let mut f = OpenOptions::new().read(true).write(true).open(&path).ok();
            if let Some(ref mut file) = f {
                let _ = file.set_len(valid_len);
                let _ = file.seek(SeekFrom::End(0));
            }
            f
        } else {
            let mut f = OpenOptions::new()
                .create(true)
                .truncate(true)
                .write(true)
                .open(&path)
                .ok();
            if let Some(ref mut file) = f {
                let mut hdr = [0u8; 24];
                hdr[0..8].copy_from_slice(CACHE_MAGIC);
                hdr[8..12].copy_from_slice(&CACHE_VERSION.to_le_bytes());
                hdr[12..16].copy_from_slice(&(HELPER_COUNT as u32).to_le_bytes());
                hdr[16..24].copy_from_slice(&pe_size.to_le_bytes());
                if file.write_all(&hdr).is_err() {
                    f = None;
                }
            }
            f
        };

        eprintln!(
            "ac_jit_cache path={} loaded={} bytes={}",
            path.display(),
            loaded,
            valid_len
        );

        (
            Some(Self {
                path,
                writer: Mutex::new(writer),
            }),
            loaded,
        )
    }

    pub fn append(&self, va: u32, flags: u32, unpatched: &CompiledCode) {
        let Ok(mut guard) = self.writer.lock() else {
            return;
        };
        let Some(ref mut f) = *guard else {
            return;
        };
        let mut buf = Vec::with_capacity(20 + unpatched.relocs.len() * 8 + unpatched.bytes.len());
        buf.extend_from_slice(&RECORD_MAGIC.to_le_bytes());
        buf.extend_from_slice(&va.to_le_bytes());
        buf.extend_from_slice(&flags.to_le_bytes());
        buf.extend_from_slice(&(unpatched.bytes.len() as u32).to_le_bytes());
        buf.extend_from_slice(&(unpatched.relocs.len() as u32).to_le_bytes());
        for &(off, id) in &unpatched.relocs {
            buf.extend_from_slice(&off.to_le_bytes());
            buf.extend_from_slice(&id.to_le_bytes());
            buf.extend_from_slice(&0u16.to_le_bytes());
        }
        buf.extend_from_slice(&unpatched.bytes);
        if f.write_all(&buf).is_err() {
            *guard = None;
        }
    }

    pub fn clear_dir(cache_dir: &str) -> usize {
        let mut removed = 0;
        if let Ok(entries) = fs::read_dir(cache_dir) {
            for ent in entries.flatten() {
                let p = ent.path();
                if let Some(name) = p.file_name().and_then(|n| n.to_str()) {
                    if name.starts_with("acjit-v") && name.ends_with(".bin") {
                        if fs::remove_file(&p).is_ok() {
                            removed += 1;
                        }
                    }
                }
            }
        }
        removed
    }

    pub fn path(&self) -> &PathBuf {
        &self.path
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::lower::CompiledCode;

    #[test]
    fn aot_bundle_roundtrip_and_lazy_overlay() {
        let dir = std::env::temp_dir().join(format!("acr_aot_test_{}", std::process::id()));
        let _ = fs::remove_dir_all(&dir);
        fs::create_dir_all(&dir).unwrap();

        let arch = if cfg!(target_arch = "aarch64") {
            "aarch64"
        } else if cfg!(target_arch = "x86_64") {
            "x86_64"
        } else {
            "other"
        };
        let sha16 = "0123456789abcdef";
        let pe_size = 0x2a20000u64;
        // 4-byte valid ret instruction on both x86_64 and aarch64 (only checked for emit/load, not executed)
        let mk_dummy = || CompiledCode {
            bytes: vec![0xC3, 0x90, 0x90, 0x90],
            relocs: vec![],
        };
        let aot_path = dir.join(format!("acjit-v{CACHE_VERSION}-{arch}-aot-{sha16}.bin"));
        let written = write_aot_bundle(
            &aot_path,
            pe_size,
            &[(0x0040_1000, 0, mk_dummy()), (0x0040_D200, FLAG_EH_BODY, mk_dummy())],
        )
        .unwrap();
        assert!(written > 24);

        let arena = WxArena::new();
        let main_t = CodeTable::new();
        let eh_t = CodeTable::new();
        let (dc, loaded) = DiskCache::open_and_load(dir.to_str().unwrap(), sha16, pe_size, &arena, &main_t, &eh_t);
        assert!(dc.is_some());
        assert_eq!(loaded, 2);
        assert!(main_t.get(0x0040_1000).is_some());
        assert!(eh_t.get(0x0040_D200).is_some());
        // Mutable Lazy-JIT append goes into separate file without touching AOT bundle
        let aot_len_before = fs::metadata(&aot_path).unwrap().len();
        dc.as_ref().unwrap().append(0x0040_2000, 0, &mk_dummy());
        assert_eq!(fs::metadata(&aot_path).unwrap().len(), aot_len_before);
        let _ = fs::remove_dir_all(&dir);
    }
}
