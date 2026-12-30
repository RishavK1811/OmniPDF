#![forbid(unsafe_code)]

//! Safe pure-Rust PDF metadata (read, write, deep privacy scrub) and outline/TOC extractor
//! reusing the already-installed `lopdf` crate (zero new dependencies).
//!
//! Safety & fallback contract:
//! - Encrypted PDFs (`/Encrypt` in trailer or `doc.is_encrypted()`) always return
//!   `MetaOutlineOutcome::FallbackUnsupported` so Kotlin falls back to PDFBox-Android.
//! - Write and scrub operations also return `FallbackUnsupported` for `/AcroForm`, `/Type /Sig`,
//!   or `/FT /Sig` documents so interactive forms and digital signatures are never disrupted.
//! - Outline traversal enforces cycle protection (`HashSet<ObjectId>`), max depth, max output
//!   nodes, and max visited nodes; unresolved named destinations return `FallbackUnsupported`.
//! - Binary wire serialization (big-endian `Vec<u8>`) avoids `org.json` / `serde_json`.

use lopdf::{Dictionary, Document, Object, ObjectId, StringFormat};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::fs::{self, File};
use std::io::{BufWriter, Write};
use std::sync::atomic::{AtomicBool, Ordering};

pub const STATUS_OK: u8 = 0;
pub const STATUS_CANCELLED: u8 = 1;
pub const STATUS_FALLBACK: u8 = 2;
pub const STATUS_ERROR: u8 = 3;

pub const MAX_PDF_PAGES: usize = 1_000;
pub const MAX_OBJECTS_LIMIT: usize = 500_000;
pub const MAX_OUTLINE_DEPTH_CAP: usize = 64;
pub const MAX_OUTLINE_NODES_CAP: usize = 10_000;
pub const MAX_VISITED_NODES_CAP: usize = 20_000;
const MAX_NAME_TREE_DEPTH: usize = 32;
const CANCEL_CHECK_INTERVAL: usize = 64;

const STANDARD_INFO_KEYS: [&str; 9] = [
    "Title",
    "Author",
    "Subject",
    "Keywords",
    "Creator",
    "Producer",
    "CreationDate",
    "ModDate",
    "Trapped",
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MetaOutlineOutcome {
    Ok,
    Cancelled,
    FallbackUnsupported,
    Error(String),
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PdfMetadataData {
    pub pdf_version: String,
    pub page_count: i32,
    pub has_xmp_metadata: bool,
    pub title: String,
    pub author: String,
    pub subject: String,
    pub keywords: String,
    pub creator: String,
    pub producer: String,
    pub creation_date_raw: String,
    pub modification_date_raw: String,
    pub trapped: String,
    pub custom_fields: Vec<(String, String)>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PdfOutlineEntry {
    pub title: String,
    pub page_index: i32,
    pub depth: i32,
}

/// Decodes PDF string bytes (UTF-16BE BOM, UTF-8 BOM, or exact PDFDocEncoding table).
pub fn decode_pdf_string(bytes: &[u8]) -> String {
    if let Some(rest) = bytes.strip_prefix(&[0xFE, 0xFF]) {
        let mut units = Vec::with_capacity(rest.len() / 2);
        let mut chunks = rest.chunks_exact(2);
        for pair in chunks.by_ref() {
            units.push(u16::from_be_bytes([pair[0], pair[1]]));
        }
        return char::decode_utf16(units)
            .map(|r| r.unwrap_or('\u{FFFD}'))
            .collect();
    }
    if let Some(rest) = bytes.strip_prefix(&[0xEF, 0xBB, 0xBF]) {
        return String::from_utf8_lossy(rest).into_owned();
    }
    let mut out = String::with_capacity(bytes.len());
    for &b in bytes {
        out.push(pdf_doc_encoding_char(b));
    }
    out
}

/// Encodes a Rust string for PDF `/Info` values: pure ASCII as `Literal`, non-ASCII as UTF-16BE
/// with `0xFE, 0xFF` BOM (`Hexadecimal`) so PDFBox and all viewers decode Unicode/Hindi identically.
pub fn encode_pdf_string(text: &str) -> Object {
    if text.is_ascii() {
        Object::String(text.as_bytes().to_vec(), StringFormat::Literal)
    } else {
        let mut bytes = Vec::with_capacity(2 + text.len().saturating_mul(2));
        bytes.push(0xFE);
        bytes.push(0xFF);
        for unit in text.encode_utf16() {
            let [hi, lo] = unit.to_be_bytes();
            bytes.push(hi);
            bytes.push(lo);
        }
        Object::String(bytes, StringFormat::Hexadecimal)
    }
}

/// Exact PDF 1.7 Table D.2 PDFDocEncoding mapping for bytes `0x00..=0xFF`.
fn pdf_doc_encoding_char(b: u8) -> char {
    match b {
        0x18 => '\u{02D8}', // breve
        0x19 => '\u{02C7}', // caron
        0x1A => '\u{02C6}', // circumflex accent
        0x1B => '\u{02D9}', // dot above
        0x1C => '\u{02DD}', // double acute accent
        0x1D => '\u{02DB}', // ogonek
        0x1E => '\u{02DA}', // ring above
        0x1F => '\u{02DC}', // small tilde
        0x80 => '\u{2022}', // bullet
        0x81 => '\u{2020}', // dagger
        0x82 => '\u{2021}', // double dagger
        0x83 => '\u{2026}', // ellipsis
        0x84 => '\u{2014}', // em dash
        0x85 => '\u{2013}', // en dash
        0x86 => '\u{0192}', // florin
        0x87 => '\u{2044}', // fraction slash
        0x88 => '\u{2039}', // guilsinglleft
        0x89 => '\u{203A}', // guilsinglright
        0x8A => '\u{2212}', // minus sign
        0x8B => '\u{2030}', // per mille
        0x8C => '\u{201E}', // quotedblbase
        0x8D => '\u{201C}', // quotedblleft
        0x8E => '\u{201D}', // quotedblright
        0x8F => '\u{2018}', // quoteleft
        0x90 => '\u{2019}', // quoteright
        0x91 => '\u{201A}', // quotesinglbase
        0x92 => '\u{2122}', // trademark
        0x93 => '\u{FB01}', // fi
        0x94 => '\u{FB02}', // fl
        0x95 => '\u{0141}', // Lslash
        0x96 => '\u{0152}', // OE
        0x97 => '\u{0160}', // Scaron
        0x98 => '\u{0178}', // Ydieresis
        0x99 => '\u{017D}', // Zcaron
        0x9A => '\u{0131}', // dotlessi
        0x9B => '\u{0142}', // lslash
        0x9C => '\u{0153}', // oe
        0x9D => '\u{0161}', // scaron
        0x9E => '\u{017E}', // zcaron
        0x9F => '\u{FFFD}', // undefined
        0xA0 => '\u{20AC}', // Euro
        _ => b as char,
    }
}

/// Reads standard `/Info` fields, custom keys, PDF version, page count, and XMP presence.
pub fn read_metadata(input_path: &str) -> Result<PdfMetadataData, MetaOutlineOutcome> {
    let doc = load_unencrypted_document(input_path, false)?;
    let pages = doc.get_pages();
    let page_count = i32::try_from(pages.len())
        .map_err(|_| MetaOutlineOutcome::Error("PDF page count overflow.".to_string()))?;

    let mut has_xmp = doc
        .catalog()
        .map(|cat| cat.has(b"Metadata"))
        .unwrap_or(false);
    if !has_xmp {
        for page_id in pages.values() {
            if let Ok(Object::Dictionary(page_dict)) = doc.get_object(*page_id) {
                if page_dict.has(b"Metadata") {
                    has_xmp = true;
                    break;
                }
            }
        }
    }

    let info_dict = resolve_info_dict(&doc);
    let read_std = |key: &[u8]| -> String {
        info_dict
            .map(|d| read_dict_text(&doc, d, key))
            .unwrap_or_default()
    };

    let mut custom_map: BTreeMap<String, String> = BTreeMap::new();
    if let Some(d) = info_dict {
        for (raw_key, _) in d.iter() {
            let key_str = String::from_utf8_lossy(raw_key).into_owned();
            if STANDARD_INFO_KEYS.contains(&key_str.as_str()) {
                continue;
            }
            let val = read_dict_text(&doc, d, raw_key);
            if !val.is_empty() {
                custom_map.insert(key_str, val);
            }
        }
    }

    Ok(PdfMetadataData {
        pdf_version: doc.version.clone(),
        page_count,
        has_xmp_metadata: has_xmp,
        title: read_std(b"Title"),
        author: read_std(b"Author"),
        subject: read_std(b"Subject"),
        keywords: read_std(b"Keywords"),
        creator: read_std(b"Creator"),
        producer: read_std(b"Producer"),
        creation_date_raw: read_std(b"CreationDate"),
        modification_date_raw: read_std(b"ModDate"),
        trapped: read_std(b"Trapped"),
        custom_fields: custom_map.into_iter().collect(),
    })
}

/// Updates `/Info` dictionary fields (blank/empty values remove the key) using UTF-16BE BOM for
/// non-ASCII text, and clears stale Catalog `/Metadata` XMP stream.
pub fn write_metadata(
    input_path: &str,
    output_path: &str,
    fields: &[(String, String)],
    cancel_flag: Option<&AtomicBool>,
) -> MetaOutlineOutcome {
    if output_path.is_empty() {
        return MetaOutlineOutcome::Error("Output PDF path is empty.".to_string());
    }
    if is_cancelled(cancel_flag) {
        return MetaOutlineOutcome::Cancelled;
    }

    let mut doc = match load_unencrypted_document(input_path, true) {
        Ok(d) => d,
        Err(outcome) => return outcome,
    };

    let info_id = match doc.trailer.get(b"Info").ok() {
        Some(Object::Reference(id)) if doc.has_object(*id) => *id,
        _ => {
            let new_id = doc.add_object(Object::Dictionary(Dictionary::new()));
            doc.trailer.set("Info", Object::Reference(new_id));
            new_id
        }
    };

    let mut new_info = match doc.get_object(info_id) {
        Ok(Object::Dictionary(d)) => d.clone(),
        _ => Dictionary::new(),
    };

    for (key, value) in fields {
        if is_cancelled(cancel_flag) {
            return MetaOutlineOutcome::Cancelled;
        }
        let trimmed_key = key.trim();
        if trimmed_key.is_empty() {
            continue;
        }
        let trimmed_val = value.trim();
        if trimmed_val.is_empty() {
            new_info.remove(trimmed_key.as_bytes());
        } else if trimmed_key == "Trapped" {
            new_info.set("Trapped", Object::Name(trimmed_val.as_bytes().to_vec()));
        } else {
            new_info.set(trimmed_key.as_bytes().to_vec(), encode_pdf_string(trimmed_val));
        }
    }

    if new_info.is_empty() {
        doc.trailer.remove(b"Info");
    } else {
        doc.objects.insert(info_id, Object::Dictionary(new_info));
    }

    // Clear stale Catalog XMP metadata so viewers/PDFBox agree with the updated /Info dictionary.
    if let Ok(cat) = doc.catalog_mut() {
        cat.remove(b"Metadata");
    }

    if let Err(e) = prune_unreachable_objects(&mut doc, cancel_flag) {
        return e;
    }

    save_document(&mut doc, output_path, cancel_flag)
}

/// Deeply wipes document `/Info` (standard & custom keys), catalog `/Metadata` & `/PieceInfo`,
/// page `/Metadata` & `/PieceInfo`, and embedded `/Metadata` & `/PieceInfo` across page
/// resources (XObjects, nested Form XObjects, Fonts, Patterns, FontDescriptors, DescendantFonts)
/// and page annotations/appearance streams, then prunes unreferenced metadata objects.
pub fn scrub_metadata(
    input_path: &str,
    output_path: &str,
    cancel_flag: Option<&AtomicBool>,
) -> MetaOutlineOutcome {
    if output_path.is_empty() {
        return MetaOutlineOutcome::Error("Output PDF path is empty.".to_string());
    }
    if is_cancelled(cancel_flag) {
        return MetaOutlineOutcome::Cancelled;
    }

    let mut doc = match load_unencrypted_document(input_path, true) {
        Ok(d) => d,
        Err(outcome) => return outcome,
    };

    let pages = doc.get_pages();
    if pages.len() > MAX_PDF_PAGES {
        return MetaOutlineOutcome::Error(format!(
            "This PDF exceeds the {MAX_PDF_PAGES}-page safety limit."
        ));
    }

    // Remove /Info from trailer (object itself is removed by mark-and-sweep below).
    let old_info_ref = match doc.trailer.remove(b"Info") {
        Some(Object::Reference(id)) => Some(id),
        _ => None,
    };
    if let Some(id) = old_info_ref {
        doc.objects.remove(&id);
    }

    // Strip catalog /Metadata and /PieceInfo.
    if let Ok(cat) = doc.catalog_mut() {
        cat.remove(b"Metadata");
        cat.remove(b"PieceInfo");
    }

    let mut visited: HashSet<ObjectId> = HashSet::new();
    let mut queue: Vec<ObjectId> = Vec::new();
    let mut steps = 0usize;

    let page_ids: Vec<ObjectId> = pages.into_values().collect();
    for page_id in page_ids {
        steps = steps.saturating_add(1);
        if steps.is_multiple_of(CANCEL_CHECK_INTERVAL) && is_cancelled(cancel_flag) {
            return MetaOutlineOutcome::Cancelled;
        }
        let (res_ref, annot_refs) = {
            let Ok(Object::Dictionary(page_dict)) = doc.get_object_mut(page_id) else {
                continue;
            };
            page_dict.remove(b"Metadata");
            page_dict.remove(b"PieceInfo");
            let r = page_dict.get(b"Resources").ok().cloned();
            let a = page_dict.get(b"Annots").ok().cloned();
            (r, a)
        };
        if let Some(r) = res_ref {
            strip_inline_or_enqueue(&doc, &r, &mut visited, &mut queue);
            scrub_inline_dict_in_page(&mut doc, page_id, b"Resources", &mut visited, &mut queue);
        }
        if let Some(a) = annot_refs {
            collect_array_refs(&doc, &a, &mut visited, &mut queue);
            scrub_inline_annots_in_page(&mut doc, page_id);
        }
    }

    while let Some(dict_id) = queue.pop() {
        steps = steps.saturating_add(1);
        if steps.is_multiple_of(CANCEL_CHECK_INTERVAL) && is_cancelled(cancel_flag) {
            return MetaOutlineOutcome::Cancelled;
        }
        let child_vals = {
            let Ok(obj) = doc.get_object_mut(dict_id) else {
                continue;
            };
            let dict = match obj {
                Object::Dictionary(d) => d,
                Object::Stream(s) => &mut s.dict,
                _ => continue,
            };
            dict.remove(b"Metadata");
            dict.remove(b"PieceInfo");
            extract_scrub_children(dict)
        };
        for child in child_vals {
            strip_inline_or_enqueue(&doc, &child, &mut visited, &mut queue);
        }
        // Also strip inline nested dictionaries inside this object (e.g. inline XObject/Font/AP).
        if let Ok(obj) = doc.get_object_mut(dict_id) {
            let dict = match obj {
                Object::Dictionary(d) => Some(d),
                Object::Stream(s) => Some(&mut s.dict),
                _ => None,
            };
            if let Some(d) = dict {
                strip_inline_nested_metadata(d);
            }
        }
    }

    if let Err(e) = prune_unreachable_objects(&mut doc, cancel_flag) {
        return e;
    }

    save_document(&mut doc, output_path, cancel_flag)
}

/// Extracts the PDF outline / TOC tree with 0-based page indices, matching `PdfOutlineEngine.kt`.
pub fn read_outlines(
    input_path: &str,
    max_depth: usize,
    max_nodes: usize,
    max_visited: usize,
) -> Result<Vec<PdfOutlineEntry>, MetaOutlineOutcome> {
    let doc = load_unencrypted_document(input_path, false)?;
    let pages = doc.get_pages();
    let total_pages = pages.len();
    if total_pages == 0 {
        return Ok(Vec::new());
    }

    let safe_max_depth = max_depth.min(MAX_OUTLINE_DEPTH_CAP);
    let safe_max_nodes = max_nodes.clamp(1, MAX_OUTLINE_NODES_CAP);
    let safe_max_visited = max_visited.clamp(1, MAX_VISITED_NODES_CAP);

    let catalog = doc
        .catalog()
        .map_err(|_| MetaOutlineOutcome::FallbackUnsupported)?;
    let Ok(outlines_val) = catalog.get(b"Outlines") else {
        return Ok(Vec::new());
    };
    let Ok((_, Object::Dictionary(outlines_dict))) = doc.dereference(outlines_val) else {
        return Ok(Vec::new());
    };
    let Ok(first_ref) = outlines_dict.get(b"First").and_then(Object::as_reference) else {
        return Ok(Vec::new());
    };

    let mut page_index_by_id: HashMap<ObjectId, i32> = HashMap::with_capacity(total_pages);
    for (idx, page_id) in pages.into_values().enumerate() {
        if let Ok(i) = i32::try_from(idx) {
            page_index_by_id.insert(page_id, i);
        }
    }

    let mut named_dests: Option<HashMap<Vec<u8>, Object>> = None;
    let mut result: Vec<PdfOutlineEntry> = Vec::new();
    let mut visited_ids: HashSet<ObjectId> = HashSet::new();
    let mut stack: Vec<(ObjectId, usize)> = vec![(first_ref, 0)];
    let mut visited_count = 0usize;

    while let Some((item_id, depth)) = stack.pop() {
        if result.len() >= safe_max_nodes || visited_count >= safe_max_visited {
            break;
        }
        visited_count = visited_count.saturating_add(1);
        if !visited_ids.insert(item_id) {
            continue;
        }
        let Ok(Object::Dictionary(item_dict)) = doc.get_object(item_id) else {
            continue;
        };

        let title = read_dict_text(&doc, item_dict, b"Title");
        let page_index = match resolve_outline_page_index(
            &doc,
            item_dict,
            &page_index_by_id,
            &mut named_dests,
        ) {
            Ok(idx) => idx,
            Err(MetaOutlineOutcome::FallbackUnsupported) => {
                return Err(MetaOutlineOutcome::FallbackUnsupported);
            }
            Err(_) => -1,
        };

        if !title.is_empty() && page_index >= 0 && (page_index as usize) < total_pages {
            result.push(PdfOutlineEntry {
                title,
                page_index,
                depth: i32::try_from(depth.min(safe_max_depth)).unwrap_or(0),
            });
        }

        // Push next sibling first so first child is popped next (pre-order DFS).
        if stack.len() < safe_max_visited {
            if let Ok(sibling_id) = item_dict.get(b"Next").and_then(Object::as_reference) {
                stack.push((sibling_id, depth));
            }
        }
        if depth < safe_max_depth && stack.len() < safe_max_visited {
            if let Ok(child_id) = item_dict.get(b"First").and_then(Object::as_reference) {
                stack.push((child_id, depth.saturating_add(1)));
            }
        }
    }

    Ok(result)
}

/// Encodes `read_metadata` result into compact big-endian binary bytes (no JSON/serde deps).
pub fn encode_metadata_response(res: Result<PdfMetadataData, MetaOutlineOutcome>) -> Vec<u8> {
    match res {
        Ok(data) => {
            let mut buf = Vec::with_capacity(256);
            buf.push(STATUS_OK);
            write_lp_str(&mut buf, &data.pdf_version);
            buf.extend_from_slice(&data.page_count.to_be_bytes());
            buf.push(if data.has_xmp_metadata { 1 } else { 0 });
            write_lp_str(&mut buf, &data.title);
            write_lp_str(&mut buf, &data.author);
            write_lp_str(&mut buf, &data.subject);
            write_lp_str(&mut buf, &data.keywords);
            write_lp_str(&mut buf, &data.creator);
            write_lp_str(&mut buf, &data.producer);
            write_lp_str(&mut buf, &data.creation_date_raw);
            write_lp_str(&mut buf, &data.modification_date_raw);
            write_lp_str(&mut buf, &data.trapped);
            let count = u32::try_from(data.custom_fields.len()).unwrap_or(0);
            buf.extend_from_slice(&count.to_be_bytes());
            for (k, v) in data.custom_fields.iter().take(count as usize) {
                write_lp_str(&mut buf, k);
                write_lp_str(&mut buf, v);
            }
            buf
        }
        Err(outcome) => encode_status_error(outcome),
    }
}

/// Encodes `read_outlines` result into compact big-endian binary bytes (no JSON/serde deps).
pub fn encode_outlines_response(res: Result<Vec<PdfOutlineEntry>, MetaOutlineOutcome>) -> Vec<u8> {
    match res {
        Ok(entries) => {
            let mut buf = Vec::with_capacity(5 + entries.len().saturating_mul(24));
            buf.push(STATUS_OK);
            let count = u32::try_from(entries.len()).unwrap_or(0);
            buf.extend_from_slice(&count.to_be_bytes());
            for entry in entries.iter().take(count as usize) {
                write_lp_str(&mut buf, &entry.title);
                buf.extend_from_slice(&entry.page_index.to_be_bytes());
                buf.extend_from_slice(&entry.depth.to_be_bytes());
            }
            buf
        }
        Err(outcome) => encode_status_error(outcome),
    }
}

fn encode_status_error(outcome: MetaOutlineOutcome) -> Vec<u8> {
    match outcome {
        MetaOutlineOutcome::Ok => vec![STATUS_OK],
        MetaOutlineOutcome::Cancelled => vec![STATUS_CANCELLED],
        MetaOutlineOutcome::FallbackUnsupported => vec![STATUS_FALLBACK],
        MetaOutlineOutcome::Error(msg) => {
            let mut buf = Vec::with_capacity(5 + msg.len());
            buf.push(STATUS_ERROR);
            write_lp_str(&mut buf, &msg);
            buf
        }
    }
}

fn write_lp_str(buf: &mut Vec<u8>, s: &str) {
    let bytes = s.as_bytes();
    let len = u32::try_from(bytes.len()).unwrap_or(0);
    buf.extend_from_slice(&len.to_be_bytes());
    buf.extend_from_slice(&bytes[..len as usize]);
}

fn load_unencrypted_document(
    path: &str,
    reject_forms_and_sigs: bool,
) -> Result<Document, MetaOutlineOutcome> {
    if path.is_empty() {
        return Err(MetaOutlineOutcome::Error("Input PDF path is empty.".to_string()));
    }
    let meta = fs::metadata(path)
        .map_err(|e| MetaOutlineOutcome::Error(format!("Failed to stat input PDF: {e}")))?;
    if !meta.is_file() || meta.len() == 0 {
        return Err(MetaOutlineOutcome::Error(
            "The selected file is empty or corrupted.".to_string(),
        ));
    }

    let doc = Document::load(path)
        .map_err(|e| MetaOutlineOutcome::Error(format!("Failed to parse PDF: {e}")))?;

    if doc.is_encrypted() || doc.trailer.has(b"Encrypt") {
        return Err(MetaOutlineOutcome::FallbackUnsupported);
    }
    if doc.objects.len() > MAX_OBJECTS_LIMIT {
        return Err(MetaOutlineOutcome::Error(
            "PDF exceeds the maximum supported object count.".to_string(),
        ));
    }
    if reject_forms_and_sigs {
        if let Ok(catalog) = doc.catalog() {
            if catalog.has(b"AcroForm") {
                return Err(MetaOutlineOutcome::FallbackUnsupported);
            }
        } else {
            return Err(MetaOutlineOutcome::FallbackUnsupported);
        }
        if has_signature_object(&doc) {
            return Err(MetaOutlineOutcome::FallbackUnsupported);
        }
    }
    Ok(doc)
}

fn has_signature_object(doc: &Document) -> bool {
    for obj in doc.objects.values() {
        if let Object::Dictionary(dict) = obj {
            if is_name_eq(dict, b"Type", b"Sig") || is_name_eq(dict, b"FT", b"Sig") {
                return true;
            }
        }
    }
    false
}

fn resolve_info_dict(doc: &Document) -> Option<&Dictionary> {
    let info_obj = doc.trailer.get(b"Info").ok()?;
    match doc.dereference(info_obj).ok()?.1 {
        Object::Dictionary(d) => Some(d),
        _ => None,
    }
}

fn read_dict_text(doc: &Document, dict: &Dictionary, key: &[u8]) -> String {
    let Ok(raw) = dict.get(key) else {
        return String::new();
    };
    let Ok((_, resolved)) = doc.dereference(raw) else {
        return String::new();
    };
    let text = match resolved {
        Object::String(bytes, _) => decode_pdf_string(bytes),
        Object::Name(name) => decode_pdf_string(name),
        _ => String::new(),
    };
    text.trim().to_string()
}

fn resolve_outline_page_index(
    doc: &Document,
    item_dict: &Dictionary,
    page_index_by_id: &HashMap<ObjectId, i32>,
    named_dests_cache: &mut Option<HashMap<Vec<u8>, Object>>,
) -> Result<i32, MetaOutlineOutcome> {
    // 1. Direct /Dest entry on the outline item.
    if let Ok(dest_obj) = item_dict.get(b"Dest") {
        return resolve_dest_object(doc, dest_obj, page_index_by_id, named_dests_cache);
    }
    // 2. /A action dictionary with /S /GoTo and /D destination.
    if let Ok(action_obj) = item_dict.get(b"A") {
        if let Ok((_, Object::Dictionary(action_dict))) = doc.dereference(action_obj) {
            if is_name_eq(action_dict, b"S", b"GoTo") {
                if let Ok(d_obj) = action_dict.get(b"D") {
                    return resolve_dest_object(doc, d_obj, page_index_by_id, named_dests_cache);
                }
            }
        }
    }
    Ok(-1)
}

fn resolve_dest_object(
    doc: &Document,
    dest_obj: &Object,
    page_index_by_id: &HashMap<ObjectId, i32>,
    named_dests_cache: &mut Option<HashMap<Vec<u8>, Object>>,
) -> Result<i32, MetaOutlineOutcome> {
    let Ok((_, resolved)) = doc.dereference(dest_obj) else {
        return Ok(-1);
    };
    match resolved {
        Object::Array(arr) => Ok(page_index_from_dest_array(arr, page_index_by_id)),
        Object::Dictionary(d) => {
            if let Ok(Object::Array(arr)) = d.get(b"D").and_then(|o| doc.dereference(o).map(|(_, v)| v)) {
                Ok(page_index_from_dest_array(arr, page_index_by_id))
            } else {
                Ok(-1)
            }
        }
        Object::String(name_bytes, _) | Object::Name(name_bytes) => {
            let table = named_dests_cache.get_or_insert_with(|| build_named_dests_map(doc));
            let Some(target) = table.get(name_bytes) else {
                return Err(MetaOutlineOutcome::FallbackUnsupported);
            };
            let Ok((_, target_resolved)) = doc.dereference(target) else {
                return Err(MetaOutlineOutcome::FallbackUnsupported);
            };
            match target_resolved {
                Object::Array(arr) => Ok(page_index_from_dest_array(arr, page_index_by_id)),
                Object::Dictionary(d) => {
                    if let Ok(Object::Array(arr)) =
                        d.get(b"D").and_then(|o| doc.dereference(o).map(|(_, v)| v))
                    {
                        Ok(page_index_from_dest_array(arr, page_index_by_id))
                    } else {
                        Err(MetaOutlineOutcome::FallbackUnsupported)
                    }
                }
                _ => Err(MetaOutlineOutcome::FallbackUnsupported),
            }
        }
        _ => Ok(-1),
    }
}

fn page_index_from_dest_array(arr: &[Object], page_index_by_id: &HashMap<ObjectId, i32>) -> i32 {
    match arr.first() {
        Some(Object::Reference(page_id)) => page_index_by_id.get(page_id).copied().unwrap_or(-1),
        _ => -1,
    }
}

fn build_named_dests_map(doc: &Document) -> HashMap<Vec<u8>, Object> {
    let mut map = HashMap::new();
    let Ok(catalog) = doc.catalog() else {
        return map;
    };

    // Legacy PDF 1.1 Catalog /Dests dictionary.
    if let Ok(dests_obj) = catalog.get(b"Dests") {
        if let Ok((_, Object::Dictionary(dests_dict))) = doc.dereference(dests_obj) {
            for (k, v) in dests_dict.iter() {
                map.insert(k.clone(), v.clone());
            }
        }
    }

    // Modern Catalog /Names -> /Dests name tree.
    if let Ok(names_obj) = catalog.get(b"Names") {
        if let Ok((_, Object::Dictionary(names_dict))) = doc.dereference(names_obj) {
            if let Ok(dests_tree) = names_dict.get(b"Dests") {
                let mut visited = HashSet::new();
                collect_name_tree(doc, dests_tree, &mut map, &mut visited, 0);
            }
        }
    }

    map
}

fn collect_name_tree(
    doc: &Document,
    node_obj: &Object,
    out: &mut HashMap<Vec<u8>, Object>,
    visited: &mut HashSet<ObjectId>,
    depth: usize,
) {
    if depth >= MAX_NAME_TREE_DEPTH {
        return;
    }
    let Ok((obj_id_opt, Object::Dictionary(dict))) = doc.dereference(node_obj) else {
        return;
    };
    if let Some(id) = obj_id_opt {
        if !visited.insert(id) {
            return;
        }
    }
    if let Ok(names_val) = dict.get(b"Names") {
        if let Ok((_, Object::Array(arr))) = doc.dereference(names_val) {
            let mut pairs = arr.chunks_exact(2);
            for pair in pairs.by_ref() {
                let key = match &pair[0] {
                    Object::String(b, _) | Object::Name(b) => Some(b.clone()),
                    _ => None,
                };
                if let Some(k) = key {
                    out.insert(k, pair[1].clone());
                }
            }
        }
    }
    if let Ok(kids_val) = dict.get(b"Kids") {
        if let Ok((_, Object::Array(kids))) = doc.dereference(kids_val) {
            for kid in kids {
                collect_name_tree(doc, kid, out, visited, depth.saturating_add(1));
            }
        }
    }
}

fn extract_scrub_children(dict: &Dictionary) -> Vec<Object> {
    let mut children = Vec::new();
    for key in [b"Resources".as_slice(), b"FontDescriptor".as_slice(), b"XObject".as_slice(),
                b"Font".as_slice(), b"Pattern".as_slice(), b"AP".as_slice(),
                b"DescendantFonts".as_slice()]
    {
        if let Ok(v) = dict.get(key) {
            children.push(v.clone());
        }
    }
    // If `dict` itself is a container (Values of XObject/Font/Pattern/AP), also descend into its entries.
    if is_resource_or_ap_container(dict) {
        for (k, v) in dict.iter() {
            if k != b"Type" && k != b"Subtype" {
                children.push(v.clone());
            }
        }
    }
    children
}

fn is_resource_or_ap_container(dict: &Dictionary) -> bool {
    !dict.has(b"Type") && !dict.has(b"Subtype") && !dict.has(b"Resources") && !dict.has(b"FontDescriptor")
}

fn strip_inline_or_enqueue(
    doc: &Document,
    val: &Object,
    visited: &mut HashSet<ObjectId>,
    queue: &mut Vec<ObjectId>,
) {
    match val {
        Object::Reference(id) => {
            if visited.insert(*id) && doc.has_object(*id) {
                queue.push(*id);
            }
        }
        Object::Array(arr) => {
            for item in arr {
                strip_inline_or_enqueue(doc, item, visited, queue);
            }
        }
        Object::Dictionary(d) => {
            for (_, v) in d.iter() {
                strip_inline_or_enqueue(doc, v, visited, queue);
            }
        }
        _ => {}
    }
}

fn collect_array_refs(
    doc: &Document,
    val: &Object,
    visited: &mut HashSet<ObjectId>,
    queue: &mut Vec<ObjectId>,
) {
    match val {
        Object::Reference(id) => {
            if visited.insert(*id) {
                if let Ok(Object::Array(arr)) = doc.get_object(*id) {
                    for item in arr {
                        strip_inline_or_enqueue(doc, item, visited, queue);
                    }
                }
            }
        }
        Object::Array(arr) => {
            for item in arr {
                strip_inline_or_enqueue(doc, item, visited, queue);
            }
        }
        _ => {}
    }
}

fn scrub_inline_dict_in_page(
    doc: &mut Document,
    page_id: ObjectId,
    key: &[u8],
    _visited: &mut HashSet<ObjectId>,
    _queue: &mut Vec<ObjectId>,
) {
    if let Ok(Object::Dictionary(page_dict)) = doc.get_object_mut(page_id) {
        if let Ok(Object::Dictionary(res)) = page_dict.get_mut(key) {
            strip_inline_nested_metadata(res);
        }
    }
}

fn scrub_inline_annots_in_page(doc: &mut Document, page_id: ObjectId) {
    if let Ok(Object::Dictionary(page_dict)) = doc.get_object_mut(page_id) {
        if let Ok(Object::Array(annots)) = page_dict.get_mut(b"Annots") {
            for item in annots.iter_mut() {
                if let Object::Dictionary(d) = item {
                    strip_inline_nested_metadata(d);
                }
            }
        }
    }
}

fn strip_inline_nested_metadata(dict: &mut Dictionary) {
    dict.remove(b"Metadata");
    dict.remove(b"PieceInfo");
    for (_, val) in dict.iter_mut() {
        match val {
            Object::Dictionary(nested) => strip_inline_nested_metadata(nested),
            Object::Array(arr) => {
                for item in arr.iter_mut() {
                    if let Object::Dictionary(nested) = item {
                        strip_inline_nested_metadata(nested);
                    }
                }
            }
            Object::Stream(s) => {
                s.dict.remove(b"Metadata");
                s.dict.remove(b"PieceInfo");
            }
            _ => {}
        }
    }
}

/// Cycle-safe mark-and-sweep removing objects no longer reachable from the trailer
/// so scrubbed `/Info` and XMP `/Metadata` stream bytes are physically erased from output.
fn prune_unreachable_objects(
    doc: &mut Document,
    cancel_flag: Option<&AtomicBool>,
) -> Result<(), MetaOutlineOutcome> {
    let mut reachable: HashSet<ObjectId> = HashSet::new();
    let mut stack: Vec<ObjectId> = Vec::new();
    collect_refs_in_dict(&doc.trailer, &mut reachable, &mut stack);

    let mut steps = 0usize;
    while let Some(id) = stack.pop() {
        steps = steps.saturating_add(1);
        if steps.is_multiple_of(CANCEL_CHECK_INTERVAL) && is_cancelled(cancel_flag) {
            return Err(MetaOutlineOutcome::Cancelled);
        }
        let Some(obj) = doc.objects.get(&id) else {
            continue;
        };
        collect_refs_in_object(obj, &mut reachable, &mut stack);
    }

    doc.objects.retain(|id, _| reachable.contains(id));
    Ok(())
}

fn collect_refs_in_object(obj: &Object, reachable: &mut HashSet<ObjectId>, stack: &mut Vec<ObjectId>) {
    match obj {
        Object::Reference(id) => {
            if reachable.insert(*id) {
                stack.push(*id);
            }
        }
        Object::Array(arr) => {
            for item in arr {
                collect_refs_in_object(item, reachable, stack);
            }
        }
        Object::Dictionary(d) => collect_refs_in_dict(d, reachable, stack),
        Object::Stream(s) => collect_refs_in_dict(&s.dict, reachable, stack),
        _ => {}
    }
}

fn collect_refs_in_dict(dict: &Dictionary, reachable: &mut HashSet<ObjectId>, stack: &mut Vec<ObjectId>) {
    for (_, val) in dict.iter() {
        collect_refs_in_object(val, reachable, stack);
    }
}

fn save_document(
    doc: &mut Document,
    output_path: &str,
    cancel_flag: Option<&AtomicBool>,
) -> MetaOutlineOutcome {
    if is_cancelled(cancel_flag) {
        return MetaOutlineOutcome::Cancelled;
    }
    let file = match File::create(output_path) {
        Ok(f) => f,
        Err(e) => return MetaOutlineOutcome::Error(format!("Failed to create output PDF: {e}")),
    };
    let mut writer = BufWriter::new(file);
    if let Err(e) = doc.save_to(&mut writer) {
        let _ = fs::remove_file(output_path);
        return MetaOutlineOutcome::Error(format!("Failed to write output PDF: {e}"));
    }
    if let Err(e) = writer.flush() {
        let _ = fs::remove_file(output_path);
        return MetaOutlineOutcome::Error(format!("Failed to flush output PDF: {e}"));
    }
    if is_cancelled(cancel_flag) {
        let _ = fs::remove_file(output_path);
        return MetaOutlineOutcome::Cancelled;
    }
    MetaOutlineOutcome::Ok
}

#[inline]
fn is_cancelled(cancel_flag: Option<&AtomicBool>) -> bool {
    cancel_flag
        .map(|f| f.load(Ordering::Acquire))
        .unwrap_or(false)
}

#[inline]
fn is_name_eq(dict: &Dictionary, key: &[u8], expected: &[u8]) -> bool {
    matches!(dict.get(key), Ok(Object::Name(name)) if name.as_slice() == expected)
}

#[cfg(test)]
mod tests {
    use super::*;
    use lopdf::content::{Content, Operation};
    use lopdf::{dictionary, Stream};
    use std::time::{SystemTime, UNIX_EPOCH};

    fn temp_path(name: &str) -> String {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = std::env::temp_dir().join(format!("omnipdf_meta_{nanos}_{name}"));
        let _ = fs::create_dir_all(&dir);
        dir.join(name).to_string_lossy().into_owned()
    }

    fn build_rich_pdf(path: &str) {
        let mut doc = Document::with_version("1.5");
        let pages_id = doc.new_object_id();
        let font_id = doc.add_object(dictionary! {
            "Type" => "Font",
            "Subtype" => "Type1",
            "BaseFont" => "Helvetica",
        });

        let xmp = b"<x:xmpmeta xmlns:x=\"adobe:ns:meta/\">SECRET_XMP</x:xmpmeta>".to_vec();
        let cat_xmp_id = doc.add_object(Stream::new(
            dictionary! { "Type" => "Metadata", "Subtype" => "XML" },
            xmp.clone(),
        ));
        let form_xmp_id = doc.add_object(Stream::new(
            dictionary! { "Type" => "Metadata", "Subtype" => "XML" },
            xmp,
        ));
        let form_id = doc.add_object(Stream::new(
            dictionary! {
                "Type" => "XObject",
                "Subtype" => "Form",
                "BBox" => vec![0.into(), 0.into(), 10.into(), 10.into()],
                "Metadata" => form_xmp_id,
            },
            b"q Q".to_vec(),
        ));

        let mut page_ids = Vec::new();
        for i in 0..4 {
            let content = Content {
                operations: vec![
                    Operation::new("BT", vec![]),
                    Operation::new("Tf", vec!["F1".into(), 12.into()]),
                    Operation::new("Td", vec![24.into(), 700.into()]),
                    Operation::new("Tj", vec![Object::string_literal(format!("KeepPage {i}"))]),
                    Operation::new("ET", vec![]),
                ],
            };
            let content_id = doc.add_object(Stream::new(dictionary! {}, content.encode().unwrap()));
            let pid = doc.add_object(dictionary! {
                "Type" => "Page",
                "Parent" => pages_id,
                "MediaBox" => vec![0.into(), 0.into(), 595.into(), 842.into()],
                "Contents" => content_id,
                "Resources" => dictionary! {
                    "Font" => dictionary! { "F1" => font_id },
                    "XObject" => dictionary! { "Fm1" => form_id },
                },
            });
            page_ids.push(pid);
        }

        doc.objects.insert(
            pages_id,
            Object::Dictionary(dictionary! {
                "Type" => "Pages",
                "Kids" => page_ids.iter().map(|&id| Object::Reference(id)).collect::<Vec<_>>(),
                "Count" => page_ids.len() as i64,
            }),
        );

        // 3-level nested outlines mixing direct /Dest and /A /GoTo actions + Unicode title.
        let outlines_id = doc.new_object_id();
        let ch1_id = doc.new_object_id();
        let sec11_id = doc.new_object_id();
        let sub111_id = doc.new_object_id();
        let ch2_id = doc.new_object_id();

        doc.objects.insert(
            sub111_id,
            Object::Dictionary(dictionary! {
                "Title" => encode_pdf_string("उप-अध्याय 1.1.1"),
                "Parent" => sec11_id,
                "A" => dictionary! { "S" => "GoTo", "D" => vec![page_ids[2].into(), Object::Name(b"Fit".to_vec())] },
            }),
        );
        doc.objects.insert(
            sec11_id,
            Object::Dictionary(dictionary! {
                "Title" => encode_pdf_string("Section 1.1"),
                "Parent" => ch1_id,
                "First" => sub111_id,
                "Last" => sub111_id,
                "Dest" => vec![page_ids[1].into(), Object::Name(b"Fit".to_vec())],
            }),
        );
        doc.objects.insert(
            ch1_id,
            Object::Dictionary(dictionary! {
                "Title" => encode_pdf_string("Chapter 1 — नमस्ते"),
                "Parent" => outlines_id,
                "First" => sec11_id,
                "Last" => sec11_id,
                "Next" => ch2_id,
                "Dest" => vec![page_ids[0].into(), Object::Name(b"Fit".to_vec())],
            }),
        );
        doc.objects.insert(
            ch2_id,
            Object::Dictionary(dictionary! {
                "Title" => encode_pdf_string("Chapter 2"),
                "Parent" => outlines_id,
                "Prev" => ch1_id,
                "A" => dictionary! { "S" => "GoTo", "D" => vec![page_ids[3].into(), Object::Name(b"Fit".to_vec())] },
            }),
        );
        doc.objects.insert(
            outlines_id,
            Object::Dictionary(dictionary! {
                "Type" => "Outlines",
                "First" => ch1_id,
                "Last" => ch2_id,
                "Count" => 4,
            }),
        );

        let info_id = doc.add_object(dictionary! {
            "Title" => encode_pdf_string("OmniPDF रिपोर्ट"),
            "Author" => encode_pdf_string("ऋषभ कुमार"),
            "Subject" => "Privacy Audit",
            "Keywords" => "rust, offline",
            "Creator" => "OmniCreator",
            "Producer" => "OmniProducer",
            "CustomKey" => encode_pdf_string("गोपनीय-42"),
        });
        let catalog_id = doc.add_object(dictionary! {
            "Type" => "Catalog",
            "Pages" => pages_id,
            "Metadata" => cat_xmp_id,
            "PieceInfo" => dictionary! { "App" => dictionary! {} },
            "Outlines" => outlines_id,
        });
        doc.trailer.set("Root", catalog_id);
        doc.trailer.set("Info", info_id);
        doc.save(path).unwrap();
    }

    #[test]
    fn read_write_scrub_metadata_ascii_and_hindi_utf16be() {
        let src = temp_path("rich.pdf");
        let updated = temp_path("updated.pdf");
        let scrubbed = temp_path("scrubbed.pdf");
        build_rich_pdf(&src);

        let meta = read_metadata(&src).unwrap();
        assert_eq!(meta.page_count, 4);
        assert!(meta.has_xmp_metadata);
        assert_eq!(meta.title, "OmniPDF रिपोर्ट");
        assert_eq!(meta.author, "ऋषभ कुमार");
        assert_eq!(meta.subject, "Privacy Audit");
        assert_eq!(
            meta.custom_fields,
            vec![("CustomKey".to_string(), "गोपनीय-42".to_string())]
        );

        let updates = vec![
            ("Title".to_string(), "नया शीर्षक 2026".to_string()),
            ("Subject".to_string(), "".to_string()),
            ("CustomKey".to_string(), "Updated-Value".to_string()),
        ];
        assert_eq!(write_metadata(&src, &updated, &updates, None), MetaOutlineOutcome::Ok);
        let after_write = read_metadata(&updated).unwrap();
        assert_eq!(after_write.title, "नया शीर्षक 2026");
        assert_eq!(after_write.subject, "");
        assert_eq!(after_write.author, "ऋषभ कुमार");
        assert!(!after_write.has_xmp_metadata);
        assert_eq!(
            after_write.custom_fields,
            vec![("CustomKey".to_string(), "Updated-Value".to_string())]
        );

        assert_eq!(scrub_metadata(&src, &scrubbed, None), MetaOutlineOutcome::Ok);
        let after_scrub = read_metadata(&scrubbed).unwrap();
        assert_eq!(after_scrub.title, "");
        assert_eq!(after_scrub.author, "");
        assert_eq!(after_scrub.subject, "");
        assert!(after_scrub.custom_fields.is_empty());
        assert!(!after_scrub.has_xmp_metadata);
        assert_eq!(after_scrub.page_count, 4);
        let raw_bytes = fs::read(&scrubbed).unwrap();
        assert!(
            !raw_bytes.windows(10).any(|w| w == b"SECRET_XMP"),
            "expected scrubbed XMP bytes to be physically removed"
        );

        for p in [src, updated, scrubbed] {
            let _ = fs::remove_dir_all(std::path::Path::new(&p).parent().unwrap());
        }
    }

    #[test]
    fn reads_nested_outlines_and_stops_safely_on_cycles() {
        let src = temp_path("toc.pdf");
        let cyc = temp_path("toc_cycle.pdf");
        build_rich_pdf(&src);

        let entries = read_outlines(&src, 6, 2000, 5000).unwrap();
        assert_eq!(
            entries,
            vec![
                PdfOutlineEntry { title: "Chapter 1 — नमस्ते".into(), page_index: 0, depth: 0 },
                PdfOutlineEntry { title: "Section 1.1".into(), page_index: 1, depth: 1 },
                PdfOutlineEntry { title: "उप-अध्याय 1.1.1".into(), page_index: 2, depth: 2 },
                PdfOutlineEntry { title: "Chapter 2".into(), page_index: 3, depth: 0 },
            ]
        );

        // Introduce circular /Next pointer and confirm termination without panic/stack overflow.
        let mut doc = Document::load(&src).unwrap();
        let outlines_id = doc.catalog().unwrap().get(b"Outlines").unwrap().as_reference().unwrap();
        let ch1_id = doc.get_object(outlines_id).unwrap().as_dict().unwrap().get(b"First").unwrap().as_reference().unwrap();
        let ch2_id = doc.get_object(ch1_id).unwrap().as_dict().unwrap().get(b"Next").unwrap().as_reference().unwrap();
        doc.get_object_mut(ch2_id).unwrap().as_dict_mut().unwrap().set("Next", ch1_id);
        doc.save(&cyc).unwrap();

        let cyc_entries = read_outlines(&cyc, 6, 2000, 5000).unwrap();
        assert_eq!(cyc_entries.len(), 4);

        for p in [src, cyc] {
            let _ = fs::remove_dir_all(std::path::Path::new(&p).parent().unwrap());
        }
    }

    #[test]
    fn encrypted_and_corrupt_and_pdf_doc_encoding_behave_safely() {
        assert_eq!(decode_pdf_string(&[0x80, 0x84, 0xA0, 0x93]), "\u{2022}\u{2014}\u{20AC}\u{FB01}");
        assert_eq!(decode_pdf_string(&[0xFE, 0xFF, 0xD8, 0x00]), "\u{FFFD}"); // lone surrogate

        let src = temp_path("plain_enc.pdf");
        let enc = temp_path("enc.pdf");
        let corrupt = temp_path("corrupt.pdf");
        build_rich_pdf(&src);

        let mut doc = Document::load(&src).unwrap();
        let enc_id = doc.add_object(dictionary! { "Filter" => "Standard", "V" => 5 });
        doc.trailer.set("Encrypt", enc_id);
        doc.save(&enc).unwrap();

        assert_eq!(read_metadata(&enc), Err(MetaOutlineOutcome::FallbackUnsupported));
        assert_eq!(read_outlines(&enc, 6, 2000, 5000), Err(MetaOutlineOutcome::FallbackUnsupported));
        assert_eq!(scrub_metadata(&enc, &corrupt, None), MetaOutlineOutcome::FallbackUnsupported);

        fs::write(&corrupt, b"not a pdf").unwrap();
        assert!(matches!(read_metadata(&corrupt), Err(MetaOutlineOutcome::Error(_))));
        assert!(matches!(read_outlines(&corrupt, 6, 2000, 5000), Err(MetaOutlineOutcome::Error(_))));

        for p in [src, enc, corrupt] {
            let _ = fs::remove_dir_all(std::path::Path::new(&p).parent().unwrap());
        }
    }
}
