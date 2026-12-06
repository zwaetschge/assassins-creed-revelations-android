//! Clean-room Cheat Engine `.CT` XML parser and x86-32 AutoAssembler engine.
//!
//! Enables user-supplied `.CT` gameplay mods (such as ACB parkour / camera / HUD
//! tables) to run natively inside the Lazy JIT by assembling `[ENABLE]` x86-32
//! AutoAssembler scripts directly into a guest code-cave arena and patching hook
//! sites in the mapped guest PE image before JIT compilation begins.

use crate::sha256;
use iced_x86::{Code, Encoder, Instruction, MemoryOperand, Register};
use std::collections::{HashMap, HashSet};
use std::fs;

const BUTTON_SYMBOL_NAMES: [&str; 16] = [
    "buttonA",
    "buttonX",
    "buttonY",
    "buttonB",
    "buttonDPadDown",
    "buttonDPadLeft",
    "buttonDPadUp",
    "buttonDPadRight",
    "buttonBack",
    "buttonStart",
    "buttonLT",
    "buttonLB",
    "buttonRT",
    "buttonRB",
    "buttonLS",
    "buttonRS",
];

#[derive(Debug, Clone)]
pub struct CtEntry {
    pub id: String,
    pub description: String,
    pub var_type: String,
    pub address: String,
    pub script: Option<String>,
    pub children: Vec<CtEntry>,
}

#[derive(Debug, Clone)]
pub struct ActiveTableSpec {
    pub path: String,
    pub disabled: HashSet<String>,
    pub values: HashMap<String, f64>,
}

#[derive(Debug, Default)]
pub struct CtApplyReport {
    pub tables_loaded: usize,
    pub scripts_applied: usize,
    pub scripts_failed: usize,
    pub patches_written: usize,
    pub cave_bytes_used: u32,
    pub eagle_bridge_active: bool,
    pub fingerprint_hex: String,
    pub button_vas: [u32; 16],
    pub patched_code_vas: Vec<u32>,
}

/* ============================================================ XML parser == */

fn unescape_xml(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    let b = s.as_bytes();
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'&' {
            if let Some(semi) = s[i..].find(';') {
                let ent = &s[i + 1..i + semi];
                let ch = match ent {
                    "lt" => Some('<'),
                    "gt" => Some('>'),
                    "amp" => Some('&'),
                    "quot" => Some('"'),
                    "apos" => Some('\''),
                    _ if ent.starts_with("#x") || ent.starts_with("#X") => {
                        u32::from_str_radix(&ent[2..], 16).ok().and_then(char::from_u32)
                    }
                    _ if ent.starts_with('#') => {
                        ent[1..].parse::<u32>().ok().and_then(char::from_u32)
                    }
                    _ => None,
                };
                if let Some(c) = ch {
                    out.push(c);
                    i += semi + 1;
                    continue;
                }
            }
        }
        let c = s[i..].chars().next().unwrap();
        out.push(c);
        i += c.len_utf8();
    }
    out
}

fn find_matching_close(xml: &str, tag: &str, after_open: usize) -> Option<(usize, usize)> {
    let open_pat = format!("<{tag}");
    let close_pat = format!("</{tag}>");
    let mut depth = 1usize;
    let mut pos = after_open;
    let bytes = xml.as_bytes();
    while pos < xml.len() {
        let next_lt = xml[pos..].find('<')? + pos;
        if xml[next_lt..].starts_with(&close_pat) {
            depth -= 1;
            if depth == 0 {
                return Some((next_lt, next_lt + close_pat.len()));
            }
            pos = next_lt + close_pat.len();
        } else if xml[next_lt..].starts_with(&open_pat) {
            let after_name = next_lt + open_pat.len();
            if after_name < bytes.len()
                && matches!(bytes[after_name], b'>' | b' ' | b'\t' | b'\r' | b'\n' | b'/')
            {
                let tag_end = xml[next_lt..].find('>')? + next_lt;
                let self_close = tag_end > next_lt && bytes[tag_end - 1] == b'/';
                if !self_close {
                    depth += 1;
                }
                pos = tag_end + 1;
            } else {
                pos = next_lt + 1;
            }
        } else {
            pos = next_lt + 1;
        }
    }
    None
}

fn extract_direct_tag(xml: &str, tag: &str) -> Option<String> {
    let open_pat = format!("<{tag}");
    let mut pos = 0usize;
    let mut entry_depth = 0usize;
    let bytes = xml.as_bytes();
    while pos < xml.len() {
        let next_lt = xml[pos..].find('<')? + pos;
        if xml[next_lt..].starts_with("<CheatEntries") {
            let end = xml[next_lt..].find('>')? + next_lt;
            if bytes[end - 1] != b'/' {
                entry_depth += 1;
            }
            pos = end + 1;
            continue;
        }
        if xml[next_lt..].starts_with("</CheatEntries>") {
            entry_depth = entry_depth.saturating_sub(1);
            pos = next_lt + "</CheatEntries>".len();
            continue;
        }
        if entry_depth == 0 && xml[next_lt..].starts_with(&open_pat) {
            let after_name = next_lt + open_pat.len();
            if after_name < bytes.len()
                && matches!(bytes[after_name], b'>' | b' ' | b'\t' | b'\r' | b'\n' | b'/')
            {
                let tag_end = xml[next_lt..].find('>')? + next_lt;
                if bytes[tag_end - 1] == b'/' {
                    return Some(String::new());
                }
                let (close_start, _) = find_matching_close(xml, tag, tag_end + 1)?;
                return Some(unescape_xml(&xml[tag_end + 1..close_start]));
            }
        }
        pos = next_lt + 1;
    }
    None
}

fn parse_entries_list(xml: &str) -> Vec<CtEntry> {
    let mut out = Vec::new();
    let mut pos = 0usize;
    let bytes = xml.as_bytes();
    while pos < xml.len() {
        let Some(rel) = xml[pos..].find("<CheatEntry") else {
            break;
        };
        let start = pos + rel;
        let after_name = start + "<CheatEntry".len();
        if after_name >= bytes.len()
            || !matches!(bytes[after_name], b'>' | b' ' | b'\t' | b'\r' | b'\n' | b'/')
        {
            pos = start + 1;
            continue;
        }
        let Some(end_rel) = xml[start..].find('>') else {
            break;
        };
        let tag_end = start + end_rel;
        if bytes[tag_end - 1] == b'/' {
            pos = tag_end + 1;
            continue;
        }
        let Some((close_start, close_end)) = find_matching_close(xml, "CheatEntry", tag_end + 1)
        else {
            break;
        };
        let inner = &xml[tag_end + 1..close_start];
        let id = extract_direct_tag(inner, "ID").unwrap_or_default().trim().to_string();
        let desc_raw = extract_direct_tag(inner, "Description").unwrap_or_default();
        let description = desc_raw.trim().trim_matches('"').to_string();
        let var_type = extract_direct_tag(inner, "VariableType")
            .unwrap_or_default()
            .trim()
            .to_string();
        let address = extract_direct_tag(inner, "Address")
            .unwrap_or_default()
            .trim()
            .to_string();
        let script = extract_direct_tag(inner, "AssemblerScript");
        let children = if let Some(ce_rel) = inner.find("<CheatEntries") {
            let ce_start = ce_rel;
            if let Some(ce_end_rel) = inner[ce_start..].find('>') {
                let ce_tag_end = ce_start + ce_end_rel;
                if inner.as_bytes()[ce_tag_end - 1] != b'/' {
                    if let Some((ce_close, _)) =
                        find_matching_close(inner, "CheatEntries", ce_tag_end + 1)
                    {
                        parse_entries_list(&inner[ce_tag_end + 1..ce_close])
                    } else {
                        Vec::new()
                    }
                } else {
                    Vec::new()
                }
            } else {
                Vec::new()
            }
        } else {
            Vec::new()
        };
        out.push(CtEntry {
            id,
            description,
            var_type,
            address,
            script,
            children,
        });
        pos = close_end;
    }
    out
}

pub fn parse_ct_xml(xml: &str) -> Vec<CtEntry> {
    if let Some(start) = xml.find("<CheatEntries") {
        if let Some(end_rel) = xml[start..].find('>') {
            let tag_end = start + end_rel;
            if let Some((close_start, _)) =
                find_matching_close(xml, "CheatEntries", tag_end + 1)
            {
                return parse_entries_list(&xml[tag_end + 1..close_start]);
            }
        }
    }
    parse_entries_list(xml)
}

/* =================================================== Manifest JSON parser == */

fn parse_json_string(s: &str, pos: &mut usize) -> Option<String> {
    let b = s.as_bytes();
    while *pos < b.len() && b[*pos].is_ascii_whitespace() {
        *pos += 1;
    }
    if *pos >= b.len() || b[*pos] != b'"' {
        return None;
    }
    *pos += 1;
    let mut out = String::new();
    while *pos < b.len() {
        let ch = b[*pos];
        *pos += 1;
        if ch == b'"' {
            return Some(out);
        }
        if ch == b'\\' && *pos < b.len() {
            let esc = b[*pos];
            *pos += 1;
            match esc {
                b'"' => out.push('"'),
                b'\\' => out.push('\\'),
                b'/' => out.push('/'),
                b'n' => out.push('\n'),
                b'r' => out.push('\r'),
                b't' => out.push('\t'),
                b'u' if *pos + 4 <= b.len() => {
                    if let Ok(v) = u32::from_str_radix(&s[*pos..*pos + 4], 16) {
                        if let Some(c) = char::from_u32(v) {
                            out.push(c);
                        }
                    }
                    *pos += 4;
                }
                _ => out.push(esc as char),
            }
        } else {
            let start = *pos - 1;
            let c = s[start..].chars().next().unwrap();
            out.push(c);
            *pos = start + c.len_utf8();
        }
    }
    None
}

fn skip_ws(s: &str, pos: &mut usize) {
    let b = s.as_bytes();
    while *pos < b.len() && b[*pos].is_ascii_whitespace() {
        *pos += 1;
    }
}

fn skip_json_value(s: &str, pos: &mut usize) {
    skip_ws(s, pos);
    let b = s.as_bytes();
    if *pos >= b.len() {
        return;
    }
    match b[*pos] {
        b'"' => {
            let _ = parse_json_string(s, pos);
        }
        b'{' => {
            *pos += 1;
            let mut d = 1;
            while *pos < b.len() && d > 0 {
                match b[*pos] {
                    b'"' => {
                        let _ = parse_json_string(s, pos);
                    }
                    b'{' => {
                        d += 1;
                        *pos += 1;
                    }
                    b'}' => {
                        d -= 1;
                        *pos += 1;
                    }
                    _ => *pos += 1,
                }
            }
        }
        b'[' => {
            *pos += 1;
            let mut d = 1;
            while *pos < b.len() && d > 0 {
                match b[*pos] {
                    b'"' => {
                        let _ = parse_json_string(s, pos);
                    }
                    b'[' => {
                        d += 1;
                        *pos += 1;
                    }
                    b']' => {
                        d -= 1;
                        *pos += 1;
                    }
                    _ => *pos += 1,
                }
            }
        }
        _ => {
            while *pos < b.len()
                && !matches!(b[*pos], b',' | b'}' | b']' | b' ' | b'\t' | b'\r' | b'\n')
            {
                *pos += 1;
            }
        }
    }
}

pub fn parse_manifest_json(json: &str) -> Vec<ActiveTableSpec> {
    let mut out = Vec::new();
    let Some(t_idx) = json.find("\"tables\"") else {
        return out;
    };
    let Some(arr_rel) = json[t_idx..].find('[') else {
        return out;
    };
    let mut pos = t_idx + arr_rel + 1;
    let b = json.as_bytes();
    while pos < b.len() {
        skip_ws(json, &mut pos);
        if pos >= b.len() || b[pos] == b']' {
            break;
        }
        if b[pos] == b',' {
            pos += 1;
            continue;
        }
        if b[pos] != b'{' {
            skip_json_value(json, &mut pos);
            continue;
        }
        pos += 1;
        let mut spec = ActiveTableSpec {
            path: String::new(),
            disabled: HashSet::new(),
            values: HashMap::new(),
        };
        while pos < b.len() {
            skip_ws(json, &mut pos);
            if pos >= b.len() || b[pos] == b'}' {
                pos += 1;
                break;
            }
            if b[pos] == b',' {
                pos += 1;
                continue;
            }
            let Some(key) = parse_json_string(json, &mut pos) else {
                break;
            };
            skip_ws(json, &mut pos);
            if pos < b.len() && b[pos] == b':' {
                pos += 1;
            }
            skip_ws(json, &mut pos);
            match key.as_str() {
                "path" => {
                    if let Some(p) = parse_json_string(json, &mut pos) {
                        spec.path = p;
                    }
                }
                "disabled" => {
                    if pos < b.len() && b[pos] == b'[' {
                        pos += 1;
                        while pos < b.len() {
                            skip_ws(json, &mut pos);
                            if pos >= b.len() || b[pos] == b']' {
                                pos += 1;
                                break;
                            }
                            if b[pos] == b',' {
                                pos += 1;
                                continue;
                            }
                            if let Some(name) = parse_json_string(json, &mut pos) {
                                spec.disabled.insert(name);
                            } else {
                                skip_json_value(json, &mut pos);
                            }
                        }
                    } else {
                        skip_json_value(json, &mut pos);
                    }
                }
                "values" => {
                    if pos < b.len() && b[pos] == b'{' {
                        pos += 1;
                        while pos < b.len() {
                            skip_ws(json, &mut pos);
                            if pos >= b.len() || b[pos] == b'}' {
                                pos += 1;
                                break;
                            }
                            if b[pos] == b',' {
                                pos += 1;
                                continue;
                            }
                            let Some(vk) = parse_json_string(json, &mut pos) else {
                                break;
                            };
                            skip_ws(json, &mut pos);
                            if pos < b.len() && b[pos] == b':' {
                                pos += 1;
                            }
                            skip_ws(json, &mut pos);
                            let start = pos;
                            while pos < b.len()
                                && !matches!(b[pos], b',' | b'}' | b' ' | b'\t' | b'\r' | b'\n')
                            {
                                pos += 1;
                            }
                            let raw = json[start..pos].trim().trim_matches('"');
                            if let Ok(v) = raw.parse::<f64>() {
                                spec.values.insert(vk, v);
                            }
                        }
                    } else {
                        skip_json_value(json, &mut pos);
                    }
                }
                _ => skip_json_value(json, &mut pos),
            }
        }
        if !spec.path.is_empty() {
            out.push(spec);
        }
    }
    out
}

/* =================================================== AutoAssembler core == */

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum MemSize {
    Unsized,
    Byte,
    Word,
    Dword,
    Qword,
    Xmmword,
}

#[derive(Clone, Debug)]
enum Operand {
    Reg(Register),
    Imm { val: u32, raw_hex_len: usize },
    Mem { size: MemSize, expr: String },
    Sym(String),
}

struct GuestSpace {
    exe_base: u32,
    exe_ptr: *mut u8,
    exe_size: u32,
    cave_base: u32,
    cave_ptr: *mut u8,
    cave_size: u32,
    cave_cursor: u32,
    modules: HashMap<String, u32>,
    global_syms: HashMap<String, u32>,
    patches_written: usize,
    patched_code_vas: Vec<u32>,
}

impl GuestSpace {
    fn new(
        exe_base: u32,
        exe_ptr: *mut u8,
        exe_size: u32,
        cave_base: u32,
        cave_ptr: *mut u8,
        cave_size: u32,
    ) -> Self {
        let mut modules = HashMap::new();
        modules.insert("assassinscreediigame.exe".to_string(), exe_base);
        Self {
            exe_base,
            exe_ptr,
            exe_size,
            cave_base,
            cave_ptr,
            cave_size,
            cave_cursor: 0,
            modules,
            global_syms: HashMap::new(),
            patches_written: 0,
            patched_code_vas: Vec::new(),
        }
    }

    fn alloc_cave(&mut self, size: u32) -> Result<u32, String> {
        let aligned = (self.cave_cursor + 15) & !15;
        let sz = size.max(16);
        let sz_aligned = (sz + 15) & !15;
        if aligned.saturating_add(sz_aligned) > self.cave_size {
            return Err(format!(
                "CT code-cave arena exhausted (need {sz_aligned}, left {})",
                self.cave_size.saturating_sub(aligned)
            ));
        }
        unsafe {
            core::ptr::write_bytes(self.cave_ptr.add(aligned as usize), 0, sz_aligned as usize);
        }
        let va = self.cave_base.wrapping_add(aligned);
        self.cave_cursor = aligned + sz_aligned;
        Ok(va)
    }

    fn global_alloc(&mut self, name: &str, size: u32) -> Result<u32, String> {
        let key = name.to_ascii_lowercase();
        if let Some(&va) = self.global_syms.get(&key) {
            return Ok(va);
        }
        let va = self.alloc_cave(size)?;
        self.global_syms.insert(key, va);
        Ok(va)
    }

    fn ptr_for_va(&self, va: u32, len: usize) -> Option<*mut u8> {
        if va >= self.exe_base && va.saturating_add(len as u32) <= self.exe_base + self.exe_size {
            return Some(unsafe { self.exe_ptr.add((va - self.exe_base) as usize) });
        }
        if va >= self.cave_base && va.saturating_add(len as u32) <= self.cave_base + self.cave_size
        {
            return Some(unsafe { self.cave_ptr.add((va - self.cave_base) as usize) });
        }
        None
    }

    fn read_bytes(&self, va: u32, len: usize) -> Option<Vec<u8>> {
        let p = self.ptr_for_va(va, len)?;
        let mut out = vec![0u8; len];
        unsafe {
            core::ptr::copy_nonoverlapping(p, out.as_mut_ptr(), len);
        }
        Some(out)
    }

    fn write_bytes(&mut self, va: u32, bytes: &[u8]) -> Result<(), String> {
        let Some(p) = self.ptr_for_va(va, bytes.len()) else {
            return Err(format!(
                "write out of bounds at 0x{va:08x} len={}",
                bytes.len()
            ));
        };
        unsafe {
            core::ptr::copy_nonoverlapping(bytes.as_ptr(), p, bytes.len());
        }
        if va >= self.exe_base && va < self.exe_base + self.exe_size {
            self.patches_written += 1;
            self.patched_code_vas.push(va);
        }
        Ok(())
    }

    /// Clean-room virtual `"EaglePatchACB.asi"` bridge for `PadProxyPC::Update`.
    /// Hooks `ACBSP.exe+108B047` -> bridge -> `ACBSP.exe+108B096`,
    /// exposing the exact 4 hook offsets (`+1171`, `+1180`, `+1187`, `+118E`) used by
    /// ACB Cheat Engine parkour tables even when no external `EaglePatchACB.asi` is installed.
    fn install_eagle_patch_bridge(&mut self, sync_pad_va: u32) -> Result<bool, String> {
        let pad_update_va = self.exe_base.wrapping_add(0x0108_AFA0);
        let expected_sig: [u8; 12] = [
            0x56, 0x8B, 0xF1, 0x8B, 0x86, 0x94, 0x05, 0x00, 0x00, 0x83, 0xF8, 0x04,
        ];
        let Some(actual) = self.read_bytes(pad_update_va, expected_sig.len()) else {
            return Ok(false);
        };
        if actual.as_slice() != expected_sig {
            return Ok(false);
        }
        let hook_va = self.exe_base.wrapping_add(0x0108_B047);
        let resume_va = self.exe_base.wrapping_add(0x0108_B096);
        let expected_hook: [u8; 7] = [0x8B, 0x01, 0xF3, 0x0F, 0x7E, 0x40, 0x18];
        let Some(actual_hook) = self.read_bytes(hook_va, expected_hook.len()) else {
            return Ok(false);
        };
        if actual_hook.as_slice() != expected_hook {
            return Ok(false);
        }

        let eagle_base = self.alloc_cave(0x2000)?;
        self.modules
            .insert("eaglepatchac2.asi".to_string(), eagle_base);

        let entry_va = eagle_base + 0x1120;
        let slot_1171 = eagle_base + 0x1171;
        let slot_1179 = eagle_base + 0x1179;
        let slot_1180 = eagle_base + 0x1180;
        let slot_1187 = eagle_base + 0x1187;
        let slot_118e = eagle_base + 0x118E;
        let slot_1195 = eagle_base + 0x1195;

        // Fill entry_va..slot_1171 with NOPs first so fallthrough into +1171 is guaranteed.
        self.write_bytes(entry_va, &vec![0x90u8; (slot_1171 - entry_va) as usize])?;

        // Prologue at entry_va:
        //   push edx
        //   push ecx
        //   mov eax, [ecx]
        //   test eax, eax
        //   je skip_va
        //   call sync_pad_va  (if sync_pad_va != 0; preserves all regs)
        //   mov edx, [esi+0x594]
        //   imul edx, edx, 0x218
        //   mov eax, [ecx]
        //   (fall through to +1171)
        let mut pro = Vec::new();
        pro.push(0x52); // push edx
        pro.push(0x51); // push ecx
        pro.extend_from_slice(&[0x8B, 0x01]); // mov eax, [ecx]
        pro.extend_from_slice(&[0x85, 0xC0]); // test eax, eax
        let jz_pos = pro.len();
        pro.extend_from_slice(&[0x0F, 0x84, 0, 0, 0, 0]); // je skip_va (patched below)
        if sync_pad_va != 0 {
            let call_ip = entry_va + pro.len() as u32;
            let rel = sync_pad_va.wrapping_sub(call_ip + 5);
            pro.push(0xE8);
            pro.extend_from_slice(&rel.to_le_bytes());
        }
        // mov edx, [esi+0x594]
        pro.extend_from_slice(&[0x8B, 0x96, 0x94, 0x05, 0x00, 0x00]);
        // imul edx, edx, 0x218
        pro.extend_from_slice(&[0x69, 0xD2, 0x18, 0x02, 0x00, 0x00]);
        // mov eax, [ecx]
        pro.extend_from_slice(&[0x8B, 0x01]);
        assert!(entry_va + pro.len() as u32 <= slot_1171);

        // Exact 4 EaglePatchACB.asi hookable slots:
        // +1171 (8B): movups xmm0,[eax+18]; movups [esi+18],xmm0
        self.write_bytes(slot_1171, &[0x0F, 0x10, 0x40, 0x18, 0x0F, 0x11, 0x46, 0x18])?;
        // +1179 (7B): reload eax = [[esp]] (= activePad*) after ingame_binds clobbered eax
        self.write_bytes(slot_1179, &[0x8B, 0x04, 0x24, 0x8B, 0x00, 0x90, 0x90])?;
        // +1180 (7B): movups xmm0,[eax+0x190]
        self.write_bytes(slot_1180, &[0x0F, 0x10, 0x80, 0x90, 0x01, 0x00, 0x00])?;
        // +1187 (7B): movups [esi+0x190],xmm0
        self.write_bytes(slot_1187, &[0x0F, 0x11, 0x86, 0x90, 0x01, 0x00, 0x00])?;
        // +118E (7B): mov eax,[edx+esi+0x59C]
        self.write_bytes(slot_118e, &[0x8B, 0x84, 0x32, 0x9C, 0x05, 0x00, 0x00])?;

        // Epilogue at +1195:
        //   movups xmm0, [eax+0x1A0]
        //   movups [esi+0x1A0], xmm0
        //   movq xmm0, [eax+0x1A8]
        // skip_va:
        //   pop ecx
        //   pop edx
        //   movss xmm1, [exe_base + 0x18A7B14]
        //   xorps xmm2, xmm2
        //   jmp resume_va
        let mut epi = Vec::new();
        epi.extend_from_slice(&[0x0F, 0x10, 0x80, 0xA0, 0x01, 0x00, 0x00]); // movups xmm0,[eax+1A0]
        epi.extend_from_slice(&[0x0F, 0x11, 0x86, 0xA0, 0x01, 0x00, 0x00]); // movups [esi+1A0],xmm0
        epi.extend_from_slice(&[0xF3, 0x0F, 0x7E, 0x80, 0xA8, 0x01, 0x00, 0x00]); // movq xmm0,[eax+1A8]
        let skip_va = slot_1195 + epi.len() as u32;
        epi.push(0x59); // pop ecx
        epi.push(0x5A); // pop edx
        let one_const = self.exe_base.wrapping_add(0x018A_7B14);
        epi.extend_from_slice(&[0xF3, 0x0F, 0x10, 0x0D]); // movss xmm1, [one_const]
        epi.extend_from_slice(&one_const.to_le_bytes());
        epi.extend_from_slice(&[0x0F, 0x57, 0xD2]); // xorps xmm2, xmm2
        let jmp_ip = slot_1195 + epi.len() as u32;
        let rel_back = resume_va.wrapping_sub(jmp_ip + 5);
        epi.push(0xE9);
        epi.extend_from_slice(&rel_back.to_le_bytes());

        // Patch jz skip_va in prologue
        let jz_rel = skip_va.wrapping_sub(entry_va + jz_pos as u32 + 6);
        pro[jz_pos + 2..jz_pos + 6].copy_from_slice(&jz_rel.to_le_bytes());

        self.write_bytes(entry_va, &pro)?;
        self.write_bytes(slot_1195, &epi)?;

        // Patch PadProxyPC::Update+0xA7 (`hook_va`, 7 bytes): jmp entry_va; nop; nop
        let mut detour = [0x90u8; 7];
        detour[0] = 0xE9;
        let rel_to_entry = entry_va.wrapping_sub(hook_va + 5);
        detour[1..5].copy_from_slice(&rel_to_entry.to_le_bytes());
        self.write_bytes(hook_va, &detour)?;
        Ok(true)
    }
}

fn parse_register(tok: &str) -> Option<Register> {
    match tok.to_ascii_lowercase().as_str() {
        "al" => Some(Register::AL),
        "cl" => Some(Register::CL),
        "dl" => Some(Register::DL),
        "bl" => Some(Register::BL),
        "ah" => Some(Register::AH),
        "ch" => Some(Register::CH),
        "dh" => Some(Register::DH),
        "bh" => Some(Register::BH),
        "ax" => Some(Register::AX),
        "cx" => Some(Register::CX),
        "dx" => Some(Register::DX),
        "bx" => Some(Register::BX),
        "sp" => Some(Register::SP),
        "bp" => Some(Register::BP),
        "si" => Some(Register::SI),
        "di" => Some(Register::DI),
        "eax" => Some(Register::EAX),
        "ecx" => Some(Register::ECX),
        "edx" => Some(Register::EDX),
        "ebx" => Some(Register::EBX),
        "esp" => Some(Register::ESP),
        "ebp" => Some(Register::EBP),
        "esi" => Some(Register::ESI),
        "edi" => Some(Register::EDI),
        "xmm0" => Some(Register::XMM0),
        "xmm1" => Some(Register::XMM1),
        "xmm2" => Some(Register::XMM2),
        "xmm3" => Some(Register::XMM3),
        "xmm4" => Some(Register::XMM4),
        "xmm5" => Some(Register::XMM5),
        "xmm6" => Some(Register::XMM6),
        "xmm7" => Some(Register::XMM7),
        "st" | "st(0)" => Some(Register::ST0),
        "st(1)" => Some(Register::ST1),
        "st(2)" => Some(Register::ST2),
        "st(3)" => Some(Register::ST3),
        "st(4)" => Some(Register::ST4),
        "st(5)" => Some(Register::ST5),
        "st(6)" => Some(Register::ST6),
        "st(7)" => Some(Register::ST7),
        _ => None,
    }
}

fn reg_bits(r: Register) -> u8 {
    match r {
        Register::AL
        | Register::CL
        | Register::DL
        | Register::BL
        | Register::AH
        | Register::CH
        | Register::DH
        | Register::BH => 8,
        Register::AX
        | Register::CX
        | Register::DX
        | Register::BX
        | Register::SP
        | Register::BP
        | Register::SI
        | Register::DI => 16,
        Register::EAX
        | Register::ECX
        | Register::EDX
        | Register::EBX
        | Register::ESP
        | Register::EBP
        | Register::ESI
        | Register::EDI => 32,
        Register::XMM0
        | Register::XMM1
        | Register::XMM2
        | Register::XMM3
        | Register::XMM4
        | Register::XMM5
        | Register::XMM6
        | Register::XMM7 => 128,
        _ => 80,
    }
}

fn parse_ce_number(s: &str) -> Option<(u32, usize)> {
    let t = s.trim();
    if t.is_empty() {
        return None;
    }
    if let Some(fstr) = t.strip_prefix("(float)").or_else(|| t.strip_prefix("(FLOAT)")) {
        let f: f32 = fstr.trim().parse().ok()?;
        return Some((f.to_bits(), 8));
    }
    if let Some(istr) = t.strip_prefix("(int)").or_else(|| t.strip_prefix("(INT)")) {
        let v: i32 = istr.trim().parse().ok()?;
        return Some((v as u32, 8));
    }
    if let Some(dec) = t.strip_prefix('#') {
        let v: i64 = dec.parse().ok()?;
        return Some((v as u32, 8));
    }
    if let Some(hex) = t.strip_prefix("0x").or_else(|| t.strip_prefix("0X")) {
        let v = u32::from_str_radix(hex, 16).ok()?;
        return Some((v, hex.len()));
    }
    if let Some(neg) = t.strip_prefix('-') {
        let (v, l) = parse_ce_number(neg)?;
        return Some((v.wrapping_neg(), l));
    }
    if t.bytes().all(|c| c.is_ascii_hexdigit()) {
        let v = u32::from_str_radix(t, 16).ok()?;
        return Some((v, t.len()));
    }
    None
}

fn resolve_expr(
    expr: &str,
    modules: &HashMap<String, u32>,
    globals: &HashMap<String, u32>,
    locals: &HashMap<String, u32>,
    allow_unresolved: bool,
) -> Result<u32, String> {
    let cleaned = expr.trim().replace('"', "");
    let mut acc: i64 = 0;
    let mut sign: i64 = 1;
    let mut tok = String::new();
    let flush = |tok: &mut String, sign: i64, acc: &mut i64| -> Result<(), String> {
        let t = tok.trim();
        if t.is_empty() {
            return Ok(());
        }
        let key = t.to_ascii_lowercase();
        let val: u32 = if let Some(&v) = locals.get(&key) {
            v
        } else if let Some(&v) = globals.get(&key) {
            v
        } else if let Some(&v) = modules.get(&key) {
            v
        } else if let Some((v, _)) = parse_ce_number(t) {
            v
        } else if allow_unresolved {
            0x0600_0000
        } else {
            return Err(format!("unresolved symbol '{t}' in '{expr}'"));
        };
        *acc = acc.wrapping_add(sign * (val as i64));
        tok.clear();
        Ok(())
    };
    for ch in cleaned.chars() {
        match ch {
            '+' => {
                flush(&mut tok, sign, &mut acc)?;
                sign = 1;
            }
            '-' => {
                flush(&mut tok, sign, &mut acc)?;
                sign = -1;
            }
            _ => tok.push(ch),
        }
    }
    flush(&mut tok, sign, &mut acc)?;
    Ok(acc as u32)
}

fn parse_mem_operand(
    expr: &str,
    modules: &HashMap<String, u32>,
    globals: &HashMap<String, u32>,
    locals: &HashMap<String, u32>,
    allow_unresolved: bool,
) -> Result<MemoryOperand, String> {
    let cleaned = expr.trim().replace('"', "");
    let mut base = Register::None;
    let mut index = Register::None;
    let mut scale: u32 = 1;
    let mut disp: i64 = 0;
    let mut sign: i64 = 1;
    let mut tok = String::new();

    let mut apply_term = |t_raw: &str, sign: i64| -> Result<(), String> {
        let t = t_raw.trim();
        if t.is_empty() {
            return Ok(());
        }
        if let Some((lhs, rhs)) = t.split_once('*') {
            let l = lhs.trim();
            let r = rhs.trim();
            if let Some(reg) = parse_register(l) {
                let sc = parse_ce_number(r).map(|x| x.0).unwrap_or(1);
                index = reg;
                scale = sc;
                return Ok(());
            } else if let Some(reg) = parse_register(r) {
                let sc = parse_ce_number(l).map(|x| x.0).unwrap_or(1);
                index = reg;
                scale = sc;
                return Ok(());
            }
        }
        if let Some(reg) = parse_register(t) {
            if sign < 0 {
                return Err(format!("negative register in memory operand '[{expr}]'"));
            }
            if base == Register::None {
                base = reg;
            } else if index == Register::None {
                index = reg;
                scale = 1;
            } else {
                return Err(format!("too many registers in '[{expr}]'"));
            }
            return Ok(());
        }
        let v = resolve_expr(t, modules, globals, locals, allow_unresolved)?;
        disp = disp.wrapping_add(sign * (v as i64));
        Ok(())
    };

    for ch in cleaned.chars() {
        match ch {
            '+' => {
                apply_term(&tok, sign)?;
                tok.clear();
                sign = 1;
            }
            '-' => {
                apply_term(&tok, sign)?;
                tok.clear();
                sign = -1;
            }
            _ => tok.push(ch),
        }
    }
    apply_term(&tok, sign)?;

    if base == Register::None && index == Register::None {
        Ok(MemoryOperand::with_displ(disp as u32 as u64, 4))
    } else if index == Register::None {
        if disp == 0 {
            Ok(MemoryOperand::with_base(base))
        } else {
            Ok(MemoryOperand::with_base_displ(base, disp))
        }
    } else {
        Ok(MemoryOperand::with_base_index_scale_displ_size(
            base,
            index,
            scale,
            disp,
            if disp == 0 { 0 } else if (-128..=127).contains(&disp) { 1 } else { 4 },
        ))
    }
}

fn parse_operand(raw: &str) -> Result<Operand, String> {
    let s = raw.trim();
    if s.is_empty() {
        return Err("empty operand".to_string());
    }
    let low = s.to_ascii_lowercase();
    let (size, rest) = if let Some(r) = low.strip_prefix("byte ptr ") {
        (MemSize::Byte, s[s.len() - r.len()..].trim())
    } else if let Some(r) = low.strip_prefix("word ptr ") {
        (MemSize::Word, s[s.len() - r.len()..].trim())
    } else if let Some(r) = low.strip_prefix("dword ptr ") {
        (MemSize::Dword, s[s.len() - r.len()..].trim())
    } else if let Some(r) = low.strip_prefix("qword ptr ") {
        (MemSize::Qword, s[s.len() - r.len()..].trim())
    } else if let Some(r) = low.strip_prefix("xmmword ptr ") {
        (MemSize::Xmmword, s[s.len() - r.len()..].trim())
    } else if let Some(r) = low.strip_prefix("oword ptr ") {
        (MemSize::Xmmword, s[s.len() - r.len()..].trim())
    } else if let Some(r) = low.strip_prefix("byte ") {
        (MemSize::Byte, s[s.len() - r.len()..].trim())
    } else if let Some(r) = low.strip_prefix("word ") {
        (MemSize::Word, s[s.len() - r.len()..].trim())
    } else if let Some(r) = low.strip_prefix("dword ") {
        (MemSize::Dword, s[s.len() - r.len()..].trim())
    } else if let Some(r) = low.strip_prefix("qword ") {
        (MemSize::Qword, s[s.len() - r.len()..].trim())
    } else {
        (MemSize::Unsized, s)
    };

    if rest.starts_with('[') && rest.ends_with(']') {
        return Ok(Operand::Mem {
            size,
            expr: rest[1..rest.len() - 1].trim().to_string(),
        });
    }
    if size == MemSize::Unsized {
        if let Some(reg) = parse_register(rest) {
            return Ok(Operand::Reg(reg));
        }
        if let Some((val, raw_hex_len)) = parse_ce_number(rest) {
            return Ok(Operand::Imm { val, raw_hex_len });
        }
    }
    Ok(Operand::Sym(rest.to_string()))
}

fn split_operands(rest: &str) -> Vec<String> {
    let mut out = Vec::new();
    let mut cur = String::new();
    let mut bracket = 0i32;
    let mut paren = 0i32;
    for ch in rest.chars() {
        match ch {
            '[' => {
                bracket += 1;
                cur.push(ch);
            }
            ']' => {
                bracket -= 1;
                cur.push(ch);
            }
            '(' => {
                paren += 1;
                cur.push(ch);
            }
            ')' => {
                paren -= 1;
                cur.push(ch);
            }
            ',' if bracket == 0 && paren == 0 => {
                out.push(cur.trim().to_string());
                cur.clear();
            }
            _ => cur.push(ch),
        }
    }
    if !cur.trim().is_empty() {
        out.push(cur.trim().to_string());
    }
    out
}

fn infer_mem_size(explicit: MemSize, imm_hex_len: usize) -> MemSize {
    if explicit != MemSize::Unsized {
        return explicit;
    }
    if imm_hex_len <= 2 {
        MemSize::Byte
    } else if imm_hex_len <= 4 {
        MemSize::Word
    } else {
        MemSize::Dword
    }
}

fn encode_instruction(
    ip: u32,
    mnem: &str,
    ops: &[Operand],
    modules: &HashMap<String, u32>,
    globals: &HashMap<String, u32>,
    locals: &HashMap<String, u32>,
    allow_unresolved: bool,
) -> Result<Vec<u8>, String> {
    let m = mnem.to_ascii_lowercase();
    if m == "nop" {
        let count = if let Some(Operand::Imm { val, .. }) = ops.first() {
            (*val as usize).clamp(1, 64)
        } else {
            1
        };
        return Ok(vec![0x90u8; count]);
    }

    let resolve_imm = |op: &Operand| -> Result<(u32, usize), String> {
        match op {
            Operand::Imm { val, raw_hex_len } => Ok((*val, *raw_hex_len)),
            Operand::Sym(s) => {
                let v = resolve_expr(s, modules, globals, locals, allow_unresolved)?;
                Ok((v, 8))
            }
            _ => Err(format!("expected immediate/symbol in '{mnem}'")),
        }
    };
    let resolve_mem = |expr: &str| -> Result<MemoryOperand, String> {
        parse_mem_operand(expr, modules, globals, locals, allow_unresolved)
    };

    let ins = match m.as_str() {
        // ---- Control flow ----
        "jmp" | "call" | "je" | "jz" | "jne" | "jnz" | "ja" | "jnbe" | "jae" | "jnb"
        | "jb" | "jnae" | "jbe" | "jna" | "jg" | "jnle" | "jge" | "jnl" | "jl" | "jnge"
        | "jle" | "jng" => {
            if ops.len() != 1 {
                return Err(format!("{m}: expected 1 operand"));
            }
            let target = match &ops[0] {
                Operand::Sym(s) => resolve_expr(s, modules, globals, locals, allow_unresolved)?,
                Operand::Imm { val, .. } => *val,
                Operand::Mem { expr, .. } if m == "jmp" || m == "call" => {
                    let mem = resolve_mem(expr)?;
                    let code = if m == "jmp" {
                        Code::Jmp_rm32
                    } else {
                        Code::Call_rm32
                    };
                    let ins = Instruction::with1(code, mem).map_err(|e| e.to_string())?;
                    return encode_iced(ip, &ins);
                }
                Operand::Reg(r) if m == "jmp" || m == "call" => {
                    let code = if m == "jmp" {
                        Code::Jmp_rm32
                    } else {
                        Code::Call_rm32
                    };
                    let ins = Instruction::with1(code, *r).map_err(|e| e.to_string())?;
                    return encode_iced(ip, &ins);
                }
                _ => return Err(format!("{m}: unsupported operand {:?}", ops[0])),
            };
            // Always use near 32-bit branch encoding so 2-pass layout is 100% fixed-width & stable!
            let code = match m.as_str() {
                "jmp" => Code::Jmp_rel32_32,
                "call" => Code::Call_rel32_32,
                "je" | "jz" => Code::Je_rel32_32,
                "jne" | "jnz" => Code::Jne_rel32_32,
                "ja" | "jnbe" => Code::Ja_rel32_32,
                "jae" | "jnb" => Code::Jae_rel32_32,
                "jb" | "jnae" => Code::Jb_rel32_32,
                "jbe" | "jna" => Code::Jbe_rel32_32,
                "jg" | "jnle" => Code::Jg_rel32_32,
                "jge" | "jnl" => Code::Jge_rel32_32,
                "jl" | "jnge" => Code::Jl_rel32_32,
                "jle" | "jng" => Code::Jle_rel32_32,
                _ => unreachable!(),
            };
            Instruction::with_branch(code, target as u64).map_err(|e| e.to_string())?
        }

        "ret" => {
            if ops.is_empty() {
                Instruction::with(Code::Retnd)
            } else {
                let (v, _) = resolve_imm(&ops[0])?;
                Instruction::with1(Code::Retnd_imm16, v).map_err(|e| e.to_string())?
            }
        }

        "push" => match &ops[0] {
            Operand::Reg(r) => Instruction::with1(Code::Push_r32, *r).map_err(|e| e.to_string())?,
            Operand::Mem { expr, .. } => {
                Instruction::with1(Code::Push_rm32, resolve_mem(expr)?).map_err(|e| e.to_string())?
            }
            _ => {
                let (v, _) = resolve_imm(&ops[0])?;
                Instruction::with1(Code::Pushd_imm32, v).map_err(|e| e.to_string())?
            }
        },
        "pop" => match &ops[0] {
            Operand::Reg(r) => Instruction::with1(Code::Pop_r32, *r).map_err(|e| e.to_string())?,
            Operand::Mem { expr, .. } => {
                Instruction::with1(Code::Pop_rm32, resolve_mem(expr)?).map_err(|e| e.to_string())?
            }
            _ => return Err(format!("pop: unsupported {:?}", ops[0])),
        },

        "inc" | "dec" => {
            let is_inc = m == "inc";
            match &ops[0] {
                Operand::Reg(r) => {
                    let code = match (is_inc, reg_bits(*r)) {
                        (true, 8) => Code::Inc_rm8,
                        (true, 16) => Code::Inc_r16,
                        (true, 32) => Code::Inc_r32,
                        (false, 8) => Code::Dec_rm8,
                        (false, 16) => Code::Dec_r16,
                        (false, 32) => Code::Dec_r32,
                        _ => return Err(format!("{m}: bad reg {:?}", r)),
                    };
                    Instruction::with1(code, *r).map_err(|e| e.to_string())?
                }
                Operand::Mem { size, expr } => {
                    let code = match (is_inc, size) {
                        (true, MemSize::Byte) => Code::Inc_rm8,
                        (true, MemSize::Word) => Code::Inc_rm16,
                        (true, _) => Code::Inc_rm32,
                        (false, MemSize::Byte) => Code::Dec_rm8,
                        (false, MemSize::Word) => Code::Dec_rm16,
                        (false, _) => Code::Dec_rm32,
                    };
                    Instruction::with1(code, resolve_mem(expr)?).map_err(|e| e.to_string())?
                }
                _ => return Err(format!("{m}: bad op {:?}", ops[0])),
            }
        }

        // ---- MOV / MOVZX / MOVSX / LEA ----
        "mov" => match (&ops[0], &ops[1]) {
            (Operand::Reg(d), Operand::Reg(s)) => {
                let code = match reg_bits(*d) {
                    8 => Code::Mov_r8_rm8,
                    16 => Code::Mov_r16_rm16,
                    _ => Code::Mov_r32_rm32,
                };
                Instruction::with2(code, *d, *s).map_err(|e| e.to_string())?
            }
            (Operand::Reg(d), Operand::Mem { expr, .. }) => {
                let code = match reg_bits(*d) {
                    8 => Code::Mov_r8_rm8,
                    16 => Code::Mov_r16_rm16,
                    _ => Code::Mov_r32_rm32,
                };
                Instruction::with2(code, *d, resolve_mem(expr)?).map_err(|e| e.to_string())?
            }
            (Operand::Mem { expr, .. }, Operand::Reg(s)) => {
                let code = match reg_bits(*s) {
                    8 => Code::Mov_rm8_r8,
                    16 => Code::Mov_rm16_r16,
                    _ => Code::Mov_rm32_r32,
                };
                Instruction::with2(code, resolve_mem(expr)?, *s).map_err(|e| e.to_string())?
            }
            (Operand::Reg(d), rhs) => {
                let (v, _) = resolve_imm(rhs)?;
                let code = match reg_bits(*d) {
                    8 => Code::Mov_r8_imm8,
                    16 => Code::Mov_r16_imm16,
                    _ => Code::Mov_r32_imm32,
                };
                Instruction::with2(code, *d, v).map_err(|e| e.to_string())?
            }
            (Operand::Mem { size, expr }, rhs) => {
                let (v, hlen) = resolve_imm(rhs)?;
                let sz = infer_mem_size(*size, hlen);
                let code = match sz {
                    MemSize::Byte => Code::Mov_rm8_imm8,
                    MemSize::Word => Code::Mov_rm16_imm16,
                    _ => Code::Mov_rm32_imm32,
                };
                Instruction::with2(code, resolve_mem(expr)?, v).map_err(|e| e.to_string())?
            }
            _ => return Err(format!("mov: unsupported {:?}", ops)),
        },

        "movzx" | "movsx" => {
            let is_zx = m == "movzx";
            let Operand::Reg(d) = ops[0] else {
                return Err(format!("{m}: dst must be reg"));
            };
            match &ops[1] {
                Operand::Reg(s) => {
                    let code = match (is_zx, reg_bits(*s)) {
                        (true, 8) => Code::Movzx_r32_rm8,
                        (true, 16) => Code::Movzx_r32_rm16,
                        (false, 8) => Code::Movsx_r32_rm8,
                        (false, 16) => Code::Movsx_r32_rm16,
                        _ => return Err(format!("{m}: bad src reg {:?}", s)),
                    };
                    Instruction::with2(code, d, *s).map_err(|e| e.to_string())?
                }
                Operand::Mem { size, expr } => {
                    let code = match (is_zx, size) {
                        (true, MemSize::Word) => Code::Movzx_r32_rm16,
                        (true, _) => Code::Movzx_r32_rm8,
                        (false, MemSize::Word) => Code::Movsx_r32_rm16,
                        (false, _) => Code::Movsx_r32_rm8,
                    };
                    Instruction::with2(code, d, resolve_mem(expr)?).map_err(|e| e.to_string())?
                }
                _ => return Err(format!("{m}: bad src {:?}", ops[1])),
            }
        }

        "lea" => {
            let (Operand::Reg(d), Operand::Mem { expr, .. }) = (&ops[0], &ops[1]) else {
                return Err(format!("lea: unsupported {:?}", ops));
            };
            Instruction::with2(Code::Lea_r32_m, *d, resolve_mem(expr)?)
                .map_err(|e| e.to_string())?
        }

        // ---- ALU (add, sub, and, or, xor, cmp, test) ----
        "add" | "sub" | "and" | "or" | "xor" | "cmp" => {
            encode_alu(&m, &ops[0], &ops[1], &resolve_imm, &resolve_mem)?
        }

        "test" => match (&ops[0], &ops[1]) {
            (Operand::Reg(d), Operand::Reg(s)) => {
                let code = match reg_bits(*d) {
                    8 => Code::Test_rm8_r8,
                    16 => Code::Test_rm16_r16,
                    _ => Code::Test_rm32_r32,
                };
                Instruction::with2(code, *d, *s).map_err(|e| e.to_string())?
            }
            (Operand::Reg(d), rhs) => {
                let (v, _) = resolve_imm(rhs)?;
                let code = match reg_bits(*d) {
                    8 => Code::Test_rm8_imm8,
                    16 => Code::Test_rm16_imm16,
                    _ => Code::Test_rm32_imm32,
                };
                Instruction::with2(code, *d, v).map_err(|e| e.to_string())?
            }
            (Operand::Mem { size, expr }, rhs) => {
                let (v, hlen) = resolve_imm(rhs)?;
                let code = match infer_mem_size(*size, hlen) {
                    MemSize::Byte => Code::Test_rm8_imm8,
                    MemSize::Word => Code::Test_rm16_imm16,
                    _ => Code::Test_rm32_imm32,
                };
                Instruction::with2(code, resolve_mem(expr)?, v).map_err(|e| e.to_string())?
            }
            _ => return Err(format!("test: unsupported {:?}", ops)),
        },

        // ---- SSE / SSE2 / SSE3 ----
        "movss" => encode_sse_mv(
            Code::Movss_xmm_xmmm32,
            Code::Movss_xmmm32_xmm,
            &ops[0],
            &ops[1],
            &resolve_mem,
        )?,
        "movsd" => encode_sse_mv(
            Code::Movsd_xmm_xmmm64,
            Code::Movsd_xmmm64_xmm,
            &ops[0],
            &ops[1],
            &resolve_mem,
        )?,
        "movups" => encode_sse_mv(
            Code::Movups_xmm_xmmm128,
            Code::Movups_xmmm128_xmm,
            &ops[0],
            &ops[1],
            &resolve_mem,
        )?,
        "movaps" => encode_sse_mv(
            Code::Movaps_xmm_xmmm128,
            Code::Movaps_xmmm128_xmm,
            &ops[0],
            &ops[1],
            &resolve_mem,
        )?,
        "movq" => encode_sse_mv(
            Code::Movq_xmm_xmmm64,
            Code::Movq_xmmm64_xmm,
            &ops[0],
            &ops[1],
            &resolve_mem,
        )?,
        "addss" => encode_sse_rm(Code::Addss_xmm_xmmm32, &ops[0], &ops[1], &resolve_mem)?,
        "subss" => encode_sse_rm(Code::Subss_xmm_xmmm32, &ops[0], &ops[1], &resolve_mem)?,
        "mulss" => encode_sse_rm(Code::Mulss_xmm_xmmm32, &ops[0], &ops[1], &resolve_mem)?,
        "divss" => encode_sse_rm(Code::Divss_xmm_xmmm32, &ops[0], &ops[1], &resolve_mem)?,
        "minss" => encode_sse_rm(Code::Minss_xmm_xmmm32, &ops[0], &ops[1], &resolve_mem)?,
        "maxss" => encode_sse_rm(Code::Maxss_xmm_xmmm32, &ops[0], &ops[1], &resolve_mem)?,
        "sqrtss" => encode_sse_rm(Code::Sqrtss_xmm_xmmm32, &ops[0], &ops[1], &resolve_mem)?,
        "comiss" => encode_sse_rm(Code::Comiss_xmm_xmmm32, &ops[0], &ops[1], &resolve_mem)?,
        "ucomiss" => encode_sse_rm(Code::Ucomiss_xmm_xmmm32, &ops[0], &ops[1], &resolve_mem)?,
        "comisd" => encode_sse_rm(Code::Comisd_xmm_xmmm64, &ops[0], &ops[1], &resolve_mem)?,
        "ucomisd" => encode_sse_rm(Code::Ucomisd_xmm_xmmm64, &ops[0], &ops[1], &resolve_mem)?,
        "cvtps2pd" => encode_sse_rm(Code::Cvtps2pd_xmm_xmmm64, &ops[0], &ops[1], &resolve_mem)?,
        "cvtsd2ss" => encode_sse_rm(Code::Cvtsd2ss_xmm_xmmm64, &ops[0], &ops[1], &resolve_mem)?,
        "addps" => encode_sse_rm(Code::Addps_xmm_xmmm128, &ops[0], &ops[1], &resolve_mem)?,
        "subps" => encode_sse_rm(Code::Subps_xmm_xmmm128, &ops[0], &ops[1], &resolve_mem)?,
        "mulps" => encode_sse_rm(Code::Mulps_xmm_xmmm128, &ops[0], &ops[1], &resolve_mem)?,
        "divps" => encode_sse_rm(Code::Divps_xmm_xmmm128, &ops[0], &ops[1], &resolve_mem)?,
        "sqrtps" => encode_sse_rm(Code::Sqrtps_xmm_xmmm128, &ops[0], &ops[1], &resolve_mem)?,
        "haddps" => encode_sse_rm(Code::Haddps_xmm_xmmm128, &ops[0], &ops[1], &resolve_mem)?,
        "xorps" => encode_sse_rm(Code::Xorps_xmm_xmmm128, &ops[0], &ops[1], &resolve_mem)?,
        "andps" => encode_sse_rm(Code::Andps_xmm_xmmm128, &ops[0], &ops[1], &resolve_mem)?,
        "andpd" => encode_sse_rm(Code::Andpd_xmm_xmmm128, &ops[0], &ops[1], &resolve_mem)?,
        "shufps" => {
            let (v, _) = resolve_imm(&ops[2])?;
            let Operand::Reg(d) = ops[0] else {
                return Err("shufps: dst must be xmm".to_string());
            };
            match &ops[1] {
                Operand::Reg(s) => {
                    Instruction::with3(Code::Shufps_xmm_xmmm128_imm8, d, *s, v)
                        .map_err(|e| e.to_string())?
                }
                Operand::Mem { expr, .. } => {
                    Instruction::with3(Code::Shufps_xmm_xmmm128_imm8, d, resolve_mem(expr)?, v)
                        .map_err(|e| e.to_string())?
                }
                _ => return Err("shufps: bad op1".to_string()),
            }
        }

        // ---- x87 FPU ----
        "fld1" => Instruction::with(Code::Fld1),
        "fldz" => Instruction::with(Code::Fldz),
        "fabs" => Instruction::with(Code::Fabs),
        "fchs" => Instruction::with(Code::Fchs),
        "fsin" => Instruction::with(Code::Fsin),
        "fcos" => Instruction::with(Code::Fcos),
        "fld" => match &ops[0] {
            Operand::Reg(r) => Instruction::with1(Code::Fld_sti, *r).map_err(|e| e.to_string())?,
            Operand::Mem { size, expr } => {
                let code = if *size == MemSize::Qword {
                    Code::Fld_m64fp
                } else {
                    Code::Fld_m32fp
                };
                Instruction::with1(code, resolve_mem(expr)?).map_err(|e| e.to_string())?
            }
            _ => return Err(format!("fld: unsupported {:?}", ops)),
        },
        "fst" => match &ops[0] {
            Operand::Reg(r) => Instruction::with1(Code::Fst_sti, *r).map_err(|e| e.to_string())?,
            Operand::Mem { size, expr } => {
                let code = if *size == MemSize::Qword {
                    Code::Fst_m64fp
                } else {
                    Code::Fst_m32fp
                };
                Instruction::with1(code, resolve_mem(expr)?).map_err(|e| e.to_string())?
            }
            _ => return Err(format!("fst: unsupported {:?}", ops)),
        },
        "fstp" => match &ops[0] {
            Operand::Reg(r) => Instruction::with1(Code::Fstp_sti, *r).map_err(|e| e.to_string())?,
            Operand::Mem { size, expr } => {
                let code = if *size == MemSize::Qword {
                    Code::Fstp_m64fp
                } else {
                    Code::Fstp_m32fp
                };
                Instruction::with1(code, resolve_mem(expr)?).map_err(|e| e.to_string())?
            }
            _ => return Err(format!("fstp: unsupported {:?}", ops)),
        },
        "fxch" => {
            let r = match ops.first() {
                Some(Operand::Reg(r)) => *r,
                _ => Register::ST1,
            };
            Instruction::with2(Code::Fxch_st0_sti, Register::ST0, r).map_err(|e| e.to_string())?
        }
        "fcomip" => {
            let r = match ops.last() {
                Some(Operand::Reg(r)) => *r,
                _ => Register::ST1,
            };
            Instruction::with2(Code::Fcomip_st0_sti, Register::ST0, r)
                .map_err(|e| e.to_string())?
        }

        _ => return Err(format!("unsupported AutoAssembler mnemonic '{mnem}'")),
    };

    encode_iced(ip, &ins)
}

fn encode_iced(ip: u32, ins: &Instruction) -> Result<Vec<u8>, String> {
    let mut enc = Encoder::new(32);
    enc.encode(ins, ip as u64)
        .map_err(|e| format!("iced encode err at 0x{ip:08x}: {e}"))?;
    Ok(enc.take_buffer())
}

fn encode_sse_mv(
    load: Code,
    store: Code,
    op0: &Operand,
    op1: &Operand,
    resolve_mem: &dyn Fn(&str) -> Result<MemoryOperand, String>,
) -> Result<Instruction, String> {
    match (op0, op1) {
        (Operand::Reg(d), Operand::Reg(s)) => {
            Instruction::with2(load, *d, *s).map_err(|e| e.to_string())
        }
        (Operand::Reg(d), Operand::Mem { expr, .. }) => {
            Instruction::with2(load, *d, resolve_mem(expr)?).map_err(|e| e.to_string())
        }
        (Operand::Mem { expr, .. }, Operand::Reg(s)) => {
            Instruction::with2(store, resolve_mem(expr)?, *s).map_err(|e| e.to_string())
        }
        _ => Err(format!("sse mov: unsupported {:?}, {:?}", op0, op1)),
    }
}

fn encode_sse_rm(
    code: Code,
    op0: &Operand,
    op1: &Operand,
    resolve_mem: &dyn Fn(&str) -> Result<MemoryOperand, String>,
) -> Result<Instruction, String> {
    let Operand::Reg(d) = op0 else {
        return Err(format!("sse op: dst must be xmm, got {:?}", op0));
    };
    match op1 {
        Operand::Reg(s) => Instruction::with2(code, *d, *s).map_err(|e| e.to_string()),
        Operand::Mem { expr, .. } => {
            Instruction::with2(code, *d, resolve_mem(expr)?).map_err(|e| e.to_string())
        }
        _ => Err(format!("sse op: bad src {:?}", op1)),
    }
}

fn encode_alu(
    m: &str,
    op0: &Operand,
    op1: &Operand,
    resolve_imm: &dyn Fn(&Operand) -> Result<(u32, usize), String>,
    resolve_mem: &dyn Fn(&str) -> Result<MemoryOperand, String>,
) -> Result<Instruction, String> {
    let pick_rr = |bits: u8| -> Code {
        match (m, bits) {
            ("add", 8) => Code::Add_r8_rm8,
            ("add", 16) => Code::Add_r16_rm16,
            ("add", _) => Code::Add_r32_rm32,
            ("sub", 8) => Code::Sub_r8_rm8,
            ("sub", 16) => Code::Sub_r16_rm16,
            ("sub", _) => Code::Sub_r32_rm32,
            ("and", 8) => Code::And_r8_rm8,
            ("and", 16) => Code::And_r16_rm16,
            ("and", _) => Code::And_r32_rm32,
            ("or", 8) => Code::Or_r8_rm8,
            ("or", 16) => Code::Or_r16_rm16,
            ("or", _) => Code::Or_r32_rm32,
            ("xor", 8) => Code::Xor_r8_rm8,
            ("xor", 16) => Code::Xor_r16_rm16,
            ("xor", _) => Code::Xor_r32_rm32,
            ("cmp", 8) => Code::Cmp_r8_rm8,
            ("cmp", 16) => Code::Cmp_r16_rm16,
            _ => Code::Cmp_r32_rm32,
        }
    };
    let pick_mr = |bits: u8| -> Code {
        match (m, bits) {
            ("add", 8) => Code::Add_rm8_r8,
            ("add", 16) => Code::Add_rm16_r16,
            ("add", _) => Code::Add_rm32_r32,
            ("sub", 8) => Code::Sub_rm8_r8,
            ("sub", 16) => Code::Sub_rm16_r16,
            ("sub", _) => Code::Sub_rm32_r32,
            ("and", 8) => Code::And_rm8_r8,
            ("and", 16) => Code::And_rm16_r16,
            ("and", _) => Code::And_rm32_r32,
            ("or", 8) => Code::Or_rm8_r8,
            ("or", 16) => Code::Or_rm16_r16,
            ("or", _) => Code::Or_rm32_r32,
            ("xor", 8) => Code::Xor_rm8_r8,
            ("xor", 16) => Code::Xor_rm16_r16,
            ("xor", _) => Code::Xor_rm32_r32,
            ("cmp", 8) => Code::Cmp_rm8_r8,
            ("cmp", 16) => Code::Cmp_rm16_r16,
            _ => Code::Cmp_rm32_r32,
        }
    };
    let pick_ri = |bits: u8| -> Code {
        match (m, bits) {
            ("add", 8) => Code::Add_rm8_imm8,
            ("add", 16) => Code::Add_rm16_imm16,
            ("add", _) => Code::Add_rm32_imm32,
            ("sub", 8) => Code::Sub_rm8_imm8,
            ("sub", 16) => Code::Sub_rm16_imm16,
            ("sub", _) => Code::Sub_rm32_imm32,
            ("and", 8) => Code::And_rm8_imm8,
            ("and", 16) => Code::And_rm16_imm16,
            ("and", _) => Code::And_rm32_imm32,
            ("or", 8) => Code::Or_rm8_imm8,
            ("or", 16) => Code::Or_rm16_imm16,
            ("or", _) => Code::Or_rm32_imm32,
            ("xor", 8) => Code::Xor_rm8_imm8,
            ("xor", 16) => Code::Xor_rm16_imm16,
            ("xor", _) => Code::Xor_rm32_imm32,
            ("cmp", 8) => Code::Cmp_rm8_imm8,
            ("cmp", 16) => Code::Cmp_rm16_imm16,
            _ => Code::Cmp_rm32_imm32,
        }
    };

    match (op0, op1) {
        (Operand::Reg(d), Operand::Reg(s)) => {
            Instruction::with2(pick_rr(reg_bits(*d)), *d, *s).map_err(|e| e.to_string())
        }
        (Operand::Reg(d), Operand::Mem { expr, .. }) => {
            Instruction::with2(pick_rr(reg_bits(*d)), *d, resolve_mem(expr)?)
                .map_err(|e| e.to_string())
        }
        (Operand::Mem { expr, .. }, Operand::Reg(s)) => {
            Instruction::with2(pick_mr(reg_bits(*s)), resolve_mem(expr)?, *s)
                .map_err(|e| e.to_string())
        }
        (Operand::Reg(d), rhs) => {
            let (v, _) = resolve_imm(rhs)?;
            Instruction::with2(pick_ri(reg_bits(*d)), *d, v).map_err(|e| e.to_string())
        }
        (Operand::Mem { size, expr }, rhs) => {
            let (v, hlen) = resolve_imm(rhs)?;
            let bits = match infer_mem_size(*size, hlen) {
                MemSize::Byte => 8,
                MemSize::Word => 16,
                _ => 32,
            };
            Instruction::with2(pick_ri(bits), resolve_mem(expr)?, v).map_err(|e| e.to_string())
        }
        _ => Err(format!("{m}: unsupported {:?}, {:?}", op0, op1)),
    }
}

fn parse_data_line(kind: &str, rest: &str) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    let tokens: Vec<&str> = rest
        .split(|c: char| c.is_ascii_whitespace() || c == ',')
        .filter(|s| !s.is_empty())
        .collect();
    match kind {
        "db" => {
            for t in tokens {
                let b = u8::from_str_radix(t.trim_start_matches("0x"), 16)
                    .map_err(|_| format!("db: bad byte '{t}'"))?;
                out.push(b);
            }
        }
        "dw" => {
            for t in tokens {
                let w = u16::from_str_radix(t.trim_start_matches("0x"), 16)
                    .map_err(|_| format!("dw: bad word '{t}'"))?;
                out.extend_from_slice(&w.to_le_bytes());
            }
        }
        "dd" => {
            for t in tokens {
                if let Some(fstr) = t.strip_prefix("(float)").or_else(|| t.strip_prefix("(FLOAT)"))
                {
                    let f: f32 = fstr
                        .parse()
                        .map_err(|_| format!("dd: bad float '{t}'"))?;
                    out.extend_from_slice(&f.to_le_bytes());
                } else if let Some(istr) =
                    t.strip_prefix("(int)").or_else(|| t.strip_prefix("(INT)"))
                {
                    let v: i32 = istr
                        .parse()
                        .map_err(|_| format!("dd: bad int '{t}'"))?;
                    out.extend_from_slice(&v.to_le_bytes());
                } else {
                    let (v, _) =
                        parse_ce_number(t).ok_or_else(|| format!("dd: bad dword '{t}'"))?;
                    out.extend_from_slice(&v.to_le_bytes());
                }
            }
        }
        "dq" => {
            for t in tokens {
                if let Some(dstr) =
                    t.strip_prefix("(double)").or_else(|| t.strip_prefix("(DOUBLE)"))
                {
                    let f: f64 = dstr
                        .parse()
                        .map_err(|_| format!("dq: bad double '{t}'"))?;
                    out.extend_from_slice(&f.to_le_bytes());
                } else if let Some(fstr) =
                    t.strip_prefix("(float)").or_else(|| t.strip_prefix("(FLOAT)"))
                {
                    let f: f64 = fstr
                        .parse()
                        .map_err(|_| format!("dq: bad float '{t}'"))?;
                    out.extend_from_slice(&f.to_le_bytes());
                } else {
                    let v = u64::from_str_radix(t.trim_start_matches("0x"), 16)
                        .map_err(|_| format!("dq: bad qword '{t}'"))?;
                    out.extend_from_slice(&v.to_le_bytes());
                }
            }
        }
        _ => return Err(format!("unknown data directive '{kind}'")),
    }
    Ok(out)
}

#[derive(Debug)]
enum AaStmt {
    SetCursorExpr(String),
    DefineLabel(String),
    Data(Vec<u8>),
    Insn { mnem: String, ops: Vec<Operand> },
}

fn strip_comment(line: &str) -> &str {
    if let Some(i) = line.find("//") {
        &line[..i]
    } else {
        line
    }
}

fn assemble_script(space: &mut GuestSpace, script: &str) -> Result<(), String> {
    let enable_part = if let Some(idx) = script.to_ascii_uppercase().find("[DISABLE]") {
        &script[..idx]
    } else {
        script
    };
    let enable_body = if let Some(idx) = enable_part.to_ascii_uppercase().find("[ENABLE]") {
        &enable_part[idx + "[ENABLE]".len()..]
    } else {
        enable_part
    };

    let mut locals: HashMap<String, u32> = HashMap::new();
    let mut alloc_names: HashSet<String> = HashSet::new();
    let mut stmts: Vec<AaStmt> = Vec::new();
    let mut in_brace_comment = false;
    let mut anon_counter: usize = 0;

    for raw in enable_body.lines() {
        let mut s = strip_comment(raw).trim();
        if in_brace_comment {
            if let Some(end) = s.find('}') {
                s = s[end + 1..].trim();
                in_brace_comment = false;
            } else {
                continue;
            }
        }
        if s.starts_with('{') {
            if let Some(end) = s.find('}') {
                s = s[end + 1..].trim();
            } else {
                in_brace_comment = true;
                continue;
            }
        }
        if s.is_empty() {
            continue;
        }
        let low = s.to_ascii_lowercase();
        if low.starts_with("alloc(") && s.ends_with(')') {
            let inner = &s[6..s.len() - 1];
            let parts: Vec<&str> = inner.split(',').map(|x| x.trim()).collect();
            if parts.len() >= 2 {
                let name = parts[0].to_ascii_lowercase();
                let sz: u32 = parts[1].parse().unwrap_or(2048);
                let va = space.alloc_cave(sz)?;
                locals.insert(name.clone(), va);
                alloc_names.insert(name);
            }
            continue;
        }
        if low.starts_with("globalalloc(") && s.ends_with(')') {
            let inner = &s[12..s.len() - 1];
            let parts: Vec<&str> = inner.split(',').map(|x| x.trim()).collect();
            if parts.len() >= 2 {
                let name = parts[0].to_ascii_lowercase();
                let sz: u32 = parts[1].parse().unwrap_or(16);
                let _ = space.global_alloc(&name, sz)?;
                alloc_names.insert(name);
            }
            continue;
        }
        if (low.starts_with("label(")
            || low.starts_with("registersymbol(")
            || low.starts_with("unregistersymbol(")
            || low.starts_with("dealloc("))
            && s.ends_with(')')
        {
            continue;
        }

        if let Some(lbl_raw) = s.strip_suffix(':') {
            let lbl = lbl_raw.trim();
            if lbl == "@@" {
                let name = format!("__anon_{anon_counter}");
                anon_counter += 1;
                stmts.push(AaStmt::DefineLabel(name));
                continue;
            }
            let key = lbl.to_ascii_lowercase();
            if lbl.contains('+')
                || lbl.contains('"')
                || alloc_names.contains(&key)
                || space.global_syms.contains_key(&key)
                || locals.contains_key(&key)
            {
                stmts.push(AaStmt::SetCursorExpr(lbl.to_string()));
            } else {
                // In Cheat Engine AutoAssembler, `@f` / `@b` also match the nearest
                // named label if no `@@:` appears before it!
                let anon_alias = format!("__anon_{anon_counter}");
                anon_counter += 1;
                stmts.push(AaStmt::DefineLabel(anon_alias));
                stmts.push(AaStmt::DefineLabel(key));
            }
            continue;
        }

        let mut split_it = s.splitn(2, |c: char| c.is_ascii_whitespace());
        let first = split_it.next().unwrap_or("");
        let rest = split_it.next().unwrap_or("").trim();
        let first_low = first.to_ascii_lowercase();
        if matches!(first_low.as_str(), "db" | "dw" | "dd" | "dq") {
            let bytes = parse_data_line(&first_low, rest)?;
            stmts.push(AaStmt::Data(bytes));
            continue;
        }

        let op_strs = if rest.is_empty() {
            Vec::new()
        } else {
            split_operands(rest)
        };
        let mut ops = Vec::with_capacity(op_strs.len());
        for os in op_strs {
            let mut op = parse_operand(&os)?;
            if let Operand::Sym(ref mut sym) = op {
                if sym.eq_ignore_ascii_case("@f") {
                    *sym = format!("__anon_{anon_counter}");
                } else if sym.eq_ignore_ascii_case("@b") && anon_counter > 0 {
                    *sym = format!("__anon_{}", anon_counter - 1);
                }
            }
            ops.push(op);
        }
        stmts.push(AaStmt::Insn {
            mnem: first_low,
            ops,
        });
    }

    // Pass 1 (and relaxation if needed): measure exact layout & bind all labels.
    let mut writes: Vec<(u32, Vec<u8>)> = Vec::new();
    for pass in 0..3 {
        let allow_unresolved = pass == 0;
        let mut cur_va: u32 = 0;
        let mut changed = false;
        writes.clear();

        for st in &stmts {
            match st {
                AaStmt::SetCursorExpr(expr) => {
                    cur_va = resolve_expr(
                        expr,
                        &space.modules,
                        &space.global_syms,
                        &locals,
                        false,
                    )?;
                }
                AaStmt::DefineLabel(name) => {
                    let prev = locals.insert(name.clone(), cur_va);
                    if prev != Some(cur_va) {
                        changed = true;
                    }
                }
                AaStmt::Data(bytes) => {
                    if !allow_unresolved {
                        writes.push((cur_va, bytes.clone()));
                    }
                    cur_va = cur_va.wrapping_add(bytes.len() as u32);
                }
                AaStmt::Insn { mnem, ops } => {
                    let bytes = encode_instruction(
                        cur_va,
                        mnem,
                        ops,
                        &space.modules,
                        &space.global_syms,
                        &locals,
                        allow_unresolved,
                    )?;
                    let len = bytes.len() as u32;
                    if !allow_unresolved {
                        writes.push((cur_va, bytes));
                    }
                    cur_va = cur_va.wrapping_add(len);
                }
            }
        }
        if pass >= 1 && !changed {
            break;
        }
    }

    for (va, bytes) in writes {
        space.write_bytes(va, &bytes)?;
    }
    Ok(())
}

fn collect_entries<'a>(
    entries: &'a [CtEntry],
    disabled: &HashSet<String>,
    scripts_out: &mut Vec<&'a CtEntry>,
    values_out: &mut Vec<&'a CtEntry>,
) {
    for e in entries {
        if !e.description.is_empty() && disabled.contains(&e.description) {
            continue;
        }
        if e.script.is_some() {
            scripts_out.push(e);
        } else if !e.address.is_empty() && !e.description.is_empty() {
            values_out.push(e);
        }
        collect_entries(&e.children, disabled, scripts_out, values_out);
    }
}

pub fn apply_tables(
    specs: &[ActiveTableSpec],
    exe_base: u32,
    exe_ptr: *mut u8,
    exe_size: u32,
    cave_base: u32,
    cave_ptr: *mut u8,
    cave_size: u32,
    sync_pad_va: u32,
) -> CtApplyReport {
    let mut report = CtApplyReport::default();
    if specs.is_empty() {
        return report;
    }

    let mut space = GuestSpace::new(exe_base, exe_ptr, exe_size, cave_base, cave_ptr, cave_size);
    let mut fp_buf = Vec::new();
    let mut loaded_tables: Vec<(&ActiveTableSpec, Vec<CtEntry>, String)> = Vec::new();
    let mut needs_eagle = false;

    for spec in specs {
        let Ok(xml) = fs::read_to_string(&spec.path) else {
            eprintln!("ac_ct: cannot read '{}'", spec.path);
            continue;
        };
        if xml.to_ascii_lowercase().contains("eaglepatchac2.asi") {
            needs_eagle = true;
        }
        let entries = parse_ct_xml(&xml);
        fp_buf.extend_from_slice(xml.as_bytes());
        let mut dis_sorted: Vec<&String> = spec.disabled.iter().collect();
        dis_sorted.sort();
        for d in dis_sorted {
            fp_buf.extend_from_slice(b"|D:");
            fp_buf.extend_from_slice(d.as_bytes());
        }
        let mut vals_sorted: Vec<(&String, &f64)> = spec.values.iter().collect();
        vals_sorted.sort_by_key(|(k, _)| *k);
        for (k, v) in vals_sorted {
            fp_buf.extend_from_slice(b"|V:");
            fp_buf.extend_from_slice(k.as_bytes());
            fp_buf.extend_from_slice(&v.to_le_bytes());
        }
        loaded_tables.push((spec, entries, xml));
    }

    if loaded_tables.is_empty() {
        return report;
    }

    if needs_eagle {
        match space.install_eagle_patch_bridge(sync_pad_va) {
            Ok(true) => {
                report.eagle_bridge_active = true;
                eprintln!("ac_ct: installed clean-room EaglePatchACB.asi PadProxyPC::Update bridge");
            }
            Ok(false) => {
                eprintln!("ac_ct: EaglePatchACB.asi bridge skipped (EXE signature mismatch)");
            }
            Err(e) => {
                eprintln!("ac_ct: EaglePatchACB.asi bridge failed: {e}");
            }
        }
    }

    for (spec, entries, _) in &loaded_tables {
        report.tables_loaded += 1;
        let mut scripts = Vec::new();
        let mut value_recs = Vec::new();
        collect_entries(entries, &spec.disabled, &mut scripts, &mut value_recs);

        for sc_entry in scripts {
            let sc = sc_entry.script.as_deref().unwrap_or("");
            match assemble_script(&mut space, sc) {
                Ok(()) => {
                    report.scripts_applied += 1;
                }
                Err(e) => {
                    report.scripts_failed += 1;
                    eprintln!(
                        "ac_ct: script '{}' (ID {}) failed: {e}",
                        sc_entry.description, sc_entry.id
                    );
                }
            }
        }

        // Apply configured option/value overrides (e.g. Hud Hide Option, Ledge Drop Option)
        for vr in value_recs {
            if let Some(&val) = spec.values.get(&vr.description) {
                if let Ok(va) = resolve_expr(
                    &vr.address,
                    &space.modules,
                    &space.global_syms,
                    &HashMap::new(),
                    false,
                ) {
                    let bytes: Vec<u8> = match vr.var_type.to_ascii_lowercase().as_str() {
                        "byte" => vec![val as u8],
                        "2 bytes" => (val as u16).to_le_bytes().to_vec(),
                        "4 bytes" => (val as u32).to_le_bytes().to_vec(),
                        "float" => (val as f32).to_le_bytes().to_vec(),
                        "double" => val.to_le_bytes().to_vec(),
                        _ => vec![val as u8],
                    };
                    let _ = space.write_bytes(va, &bytes);
                }
            }
        }
    }

    for (i, name) in BUTTON_SYMBOL_NAMES.iter().enumerate() {
        if let Some(&va) = space.global_syms.get(&name.to_ascii_lowercase()) {
            report.button_vas[i] = va;
        }
    }
    report.patches_written = space.patches_written;
    report.cave_bytes_used = space.cave_cursor;
    report.patched_code_vas = space.patched_code_vas;
    report.fingerprint_hex = sha256::hex16(&sha256::sha256(&fp_buf));
    eprintln!(
        "ac_ct: loaded tables={} scripts={}/{} patches={} cave={}B eagle_bridge={} fp={}",
        report.tables_loaded,
        report.scripts_applied,
        report.scripts_applied + report.scripts_failed,
        report.patches_written,
        report.cave_bytes_used,
        report.eagle_bridge_active,
        report.fingerprint_hex
    );
    report
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::decoder::{decode_function, MappedPe32};
    use crate::lower::compile_function;

    #[test]
    fn assemble_definitive_acb_parkour_ct_if_present() {
        let ct_path = "/tmp/Definitive_ACB_v10.CT";
        let exe_path = "/w/work/ACBSP.unpacked.exe";
        if !std::path::Path::new(ct_path).exists() || !std::path::Path::new(exe_path).exists() {
            return;
        }
        let raw = fs::read(exe_path).unwrap();
        let pe_off = u32::from_le_bytes(raw[0x3c..0x40].try_into().unwrap()) as usize;
        let nsec = u16::from_le_bytes(raw[pe_off + 6..pe_off + 8].try_into().unwrap()) as usize;
        let opt_sz = u16::from_le_bytes(raw[pe_off + 20..pe_off + 22].try_into().unwrap()) as usize;
        let opt = pe_off + 24;
        let img_base = u32::from_le_bytes(raw[opt + 28..opt + 32].try_into().unwrap());
        let img_size = u32::from_le_bytes(raw[opt + 56..opt + 60].try_into().unwrap());
        let hdr_size = u32::from_le_bytes(raw[opt + 60..opt + 64].try_into().unwrap()) as usize;

        let mut exe_mem = vec![0u8; img_size as usize];
        exe_mem[..hdr_size].copy_from_slice(&raw[..hdr_size]);
        for s in 0..nsec {
            let o = opt + opt_sz + s * 40;
            let va = u32::from_le_bytes(raw[o + 12..o + 16].try_into().unwrap()) as usize;
            let rsz = u32::from_le_bytes(raw[o + 16..o + 20].try_into().unwrap()) as usize;
            let roff = u32::from_le_bytes(raw[o + 20..o + 24].try_into().unwrap()) as usize;
            let n = rsz.min(img_size as usize - va).min(raw.len() - roff);
            exe_mem[va..va + n].copy_from_slice(&raw[roff..roff + n]);
        }

        let cave_base = 0x0600_0000u32;
        let mut cave_mem = vec![0u8; 2 * 1024 * 1024];

        let spec = ActiveTableSpec {
            path: ct_path.to_string(),
            disabled: HashSet::new(),
            values: HashMap::new(),
        };
        let rep = apply_tables(
            &[spec],
            img_base,
            exe_mem.as_mut_ptr(),
            img_size,
            cave_base,
            cave_mem.as_mut_ptr(),
            cave_mem.len() as u32,
            0xFFF0_1234,
        );
        assert_eq!(rep.scripts_failed, 0, "all 42 Parkour CT scripts must assemble cleanly");
        assert_eq!(rep.scripts_applied, 42);
        assert!(rep.eagle_bridge_active);
        assert!(rep.button_vas.iter().all(|&v| v != 0), "all 16 button symbols must resolve");

        // Verify Cranelift compiles BOTH the EaglePatch bridge AND every patched EXE site & cave target!
        let exe_pe = unsafe { MappedPe32::from_memory(img_base, exe_mem.as_ptr(), exe_mem.len()) };
        let cave_pe = MappedPe32::from_raw_code(cave_base, cave_mem.as_ptr(), rep.cave_bytes_used as usize);

        // Decode & compile PadProxyPC::Update (which jumps into EaglePatch bridge)
        let d_pad = decode_function(&exe_pe, img_base + 0x0108_AFA0, |_| false).unwrap();
        compile_function(&d_pad).unwrap();

        // Decode & compile EaglePatch bridge entry (+1120) and every JMP target in cave_mem!
        let mut cave_entries = HashSet::new();
        cave_entries.insert(cave_base + 0x1120);
        for &pva in &rep.patched_code_vas {
            let off = (pva - img_base) as usize;
            if exe_mem[off] == 0xE9 {
                let rel = i32::from_le_bytes(exe_mem[off + 1..off + 5].try_into().unwrap());
                let tgt = pva.wrapping_add(5).wrapping_add(rel as u32);
                if cave_pe.contains_code(tgt) {
                    cave_entries.insert(tgt);
                }
            }
        }
        assert!(cave_entries.len() > 100, "expected >100 cave hook targets, got {}", cave_entries.len());
        for tgt in &cave_entries {
            let dec = decode_function(&cave_pe, *tgt, |_| false)
                .unwrap_or_else(|e| panic!("decode cave 0x{tgt:08x}: {e}"));
            compile_function(&dec)
                .unwrap_or_else(|e| panic!("compile cave 0x{tgt:08x}: {e}"));
        }
        eprintln!(
            "VERIFIED: 42/42 scripts assembled, {} cave functions decoded & Cranelift-compiled with 0 errors!",
            cave_entries.len()
        );
    }
}
