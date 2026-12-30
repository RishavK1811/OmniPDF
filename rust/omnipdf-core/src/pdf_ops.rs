#![forbid(unsafe_code)]

//! Safe pure-Rust structural PDF operations powered by `lopdf` (no C, OpenSSL, or network crates).
//!
//! Handles unencrypted structural operations without decompressing page/image streams:
//! - `merge_pdfs`: combines 2..=50 unencrypted PDFs with collision-free ID remapping and
//!   materialized inherited page attributes (`/MediaBox`, `/CropBox`, `/Resources`, `/Rotate`).
//! - `organize_pages`: reorders, deletes, duplicates, and rotates pages while copying ONLY
//!   reachable objects (dropped pages and their streams are never copied into the output PDF).
//! - `split_pdf_chunks`: parses the source PDF once and writes all requested chunks via the same
//!   reachable-object copier.
//!
//! Encrypted PDFs (`/Encrypt`), AcroForms (`/AcroForm`), and digital signatures (`/Type /Sig` or
//! `/FT /Sig`) return `PdfOpOutcome::FallbackUnsupported` so Kotlin delegates to PDFBox-Android.

use lopdf::xref::XrefType;
use lopdf::{Dictionary, Document, Object, ObjectId};
use std::collections::{HashMap, HashSet};
use std::fs::{self, File};
use std::io::BufWriter;
use std::sync::atomic::{AtomicBool, Ordering};

pub const MAX_PDF_PAGES: usize = 1_000;
pub const MAX_MERGE_FILES: usize = 50;
pub const MAX_OBJECTS_LIMIT: usize = 500_000;
const MAX_PARENT_DEPTH: usize = 64;
const CANCEL_CHECK_INTERVAL: usize = 64;

/// Distinct outcome returned to Kotlin so cancellation never triggers a PDFBox fallback.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PdfOpOutcome {
    Ok,
    Cancelled,
    FallbackUnsupported,
    Error(String),
}

/// Returns page count (`1..=MAX_PDF_PAGES`) if supported, or outcome explaining fallback/error.
pub fn get_page_count(input_path: &str) -> Result<u32, PdfOpOutcome> {
    if input_path.is_empty() {
        return Err(PdfOpOutcome::Error("Input PDF path is empty.".to_string()));
    }
    let doc = match load_checked_document(input_path) {
        Ok(d) => d,
        Err(outcome) => return Err(outcome),
    };
    let pages = doc.get_pages();
    if pages.is_empty() {
        return Err(PdfOpOutcome::Error(
            "The selected PDF contains no pages.".to_string(),
        ));
    }
    u32::try_from(pages.len())
        .map_err(|_| PdfOpOutcome::Error("PDF page count overflow.".to_string()))
}

/// Merges 2..=[MAX_MERGE_FILES] unencrypted PDFs sequentially into `output_path`.
pub fn merge_pdfs(
    input_paths: &[String],
    output_path: &str,
    cancel_flag: Option<&AtomicBool>,
) -> PdfOpOutcome {
    if input_paths.len() < 2 {
        return PdfOpOutcome::Error("Select at least 2 PDF files to merge.".to_string());
    }
    if input_paths.len() > MAX_MERGE_FILES {
        return PdfOpOutcome::Error(format!(
            "You can merge at most {MAX_MERGE_FILES} PDF files at once."
        ));
    }
    if output_path.is_empty() {
        return PdfOpOutcome::Error("Output PDF path is empty.".to_string());
    }
    if is_cancelled(cancel_flag) {
        return PdfOpOutcome::Cancelled;
    }

    let mut dst = Document::with_version("1.5");
    dst.reference_table.cross_reference_type = XrefType::CrossReferenceTable;

    let mut next_id: u32 = 1;
    let catalog_id = match alloc_id(&mut next_id) {
        Ok(id) => id,
        Err(e) => return e,
    };
    let pages_id = match alloc_id(&mut next_id) {
        Ok(id) => id,
        Err(e) => return e,
    };

    let mut merged_kids: Vec<Object> = Vec::new();
    let mut total_pages: usize = 0;
    let mut copied_objects: usize = 0;
    let mut max_version = String::from("1.4");
    let mut info_id_out: Option<ObjectId> = None;

    for (doc_idx, path) in input_paths.iter().enumerate() {
        if is_cancelled(cancel_flag) {
            return PdfOpOutcome::Cancelled;
        }
        let src = match load_checked_document(path) {
            Ok(d) => d,
            Err(outcome) => return outcome,
        };
        if src.version > max_version && is_supported_version(&src.version) {
            max_version = src.version.clone();
        }
        let page_map = src.get_pages();
        if page_map.is_empty() {
            return PdfOpOutcome::Error("The selected PDF contains no pages.".to_string());
        }
        total_pages = match total_pages.checked_add(page_map.len()) {
            Some(v) => v,
            None => return PdfOpOutcome::Error("Combined PDF page count overflow.".to_string()),
        };
        if total_pages > MAX_PDF_PAGES {
            return PdfOpOutcome::Error(format!(
                "Combined PDF exceeds the {MAX_PDF_PAGES}-page safety limit ({total_pages} pages)."
            ));
        }

        let ordered_pages: Vec<(ObjectId, i32)> = page_map.into_values().map(|id| (id, 0)).collect();
        let copy_info = doc_idx == 0;
        let outcome = copy_pages_into(
            &src,
            &mut dst,
            &mut next_id,
            &ordered_pages,
            pages_id,
            &mut merged_kids,
            &mut copied_objects,
            copy_info,
            &mut info_id_out,
            cancel_flag,
        );
        if outcome != PdfOpOutcome::Ok {
            return outcome;
        }
    }

    dst.version = max_version;
    finish_and_save(
        &mut dst,
        catalog_id,
        pages_id,
        merged_kids,
        info_id_out,
        next_id.saturating_sub(1),
        output_path,
        cancel_flag,
    )
}

/// Reorders, deletes, duplicates, and rotates pages (0-based indices) into `output_path`.
/// Only objects reachable from the selected pages are copied into the output PDF.
pub fn organize_pages(
    input_path: &str,
    output_path: &str,
    page_indices: &[usize],
    rotation_deltas: &[i32],
    cancel_flag: Option<&AtomicBool>,
) -> PdfOpOutcome {
    if page_indices.is_empty() {
        return PdfOpOutcome::Error(
            "At least one page must remain in the output PDF.".to_string(),
        );
    }
    if !rotation_deltas.is_empty() && rotation_deltas.len() != page_indices.len() {
        return PdfOpOutcome::Error(
            "Rotation delta count must match page index count.".to_string(),
        );
    }
    if output_path.is_empty() {
        return PdfOpOutcome::Error("Output PDF path is empty.".to_string());
    }
    if is_cancelled(cancel_flag) {
        return PdfOpOutcome::Cancelled;
    }

    let src = match load_checked_document(input_path) {
        Ok(d) => d,
        Err(outcome) => return outcome,
    };
    let page_map = src.get_pages();
    let total_pages = page_map.len();
    if total_pages == 0 {
        return PdfOpOutcome::Error("The selected PDF contains no pages.".to_string());
    }
    if total_pages > MAX_PDF_PAGES {
        return PdfOpOutcome::Error(format!(
            "This PDF exceeds the {MAX_PDF_PAGES}-page safety limit."
        ));
    }
    let page_ids: Vec<ObjectId> = page_map.into_values().collect();
    write_single_chunk(
        &src,
        &page_ids,
        page_indices,
        rotation_deltas,
        output_path,
        cancel_flag,
    )
}

/// Parses `input_path` once and writes multiple split chunk PDFs cleanly.
pub fn split_pdf_chunks(
    input_path: &str,
    output_paths: &[String],
    chunks: &[&[usize]],
    cancel_flag: Option<&AtomicBool>,
) -> PdfOpOutcome {
    if output_paths.is_empty() || output_paths.len() != chunks.len() {
        return PdfOpOutcome::Error("Split output paths and chunk lists do not match.".to_string());
    }
    if is_cancelled(cancel_flag) {
        return PdfOpOutcome::Cancelled;
    }

    let src = match load_checked_document(input_path) {
        Ok(d) => d,
        Err(outcome) => return outcome,
    };
    let page_map = src.get_pages();
    let total_pages = page_map.len();
    if total_pages == 0 {
        return PdfOpOutcome::Error("The selected PDF contains no pages.".to_string());
    }
    if total_pages > MAX_PDF_PAGES {
        return PdfOpOutcome::Error(format!(
            "This PDF exceeds the {MAX_PDF_PAGES}-page safety limit."
        ));
    }
    let page_ids: Vec<ObjectId> = page_map.into_values().collect();

    for (out_path, page_indices) in output_paths.iter().zip(chunks.iter()) {
        if is_cancelled(cancel_flag) {
            remove_files(output_paths);
            return PdfOpOutcome::Cancelled;
        }
        let outcome = write_single_chunk(&src, &page_ids, page_indices, &[], out_path, cancel_flag);
        if outcome != PdfOpOutcome::Ok {
            remove_files(output_paths);
            return outcome;
        }
    }
    PdfOpOutcome::Ok
}

fn write_single_chunk(
    src: &Document,
    page_ids: &[ObjectId],
    page_indices: &[usize],
    rotation_deltas: &[i32],
    output_path: &str,
    cancel_flag: Option<&AtomicBool>,
) -> PdfOpOutcome {
    if page_indices.is_empty() {
        return PdfOpOutcome::Error(
            "At least one page must remain in the output PDF.".to_string(),
        );
    }
    let total_pages = page_ids.len();
    let mut selected: Vec<(ObjectId, i32)> = Vec::with_capacity(page_indices.len());
    for (i, &idx) in page_indices.iter().enumerate() {
        let Some(&pid) = page_ids.get(idx) else {
            return PdfOpOutcome::Error(format!(
                "Page {} is out of bounds for a {total_pages}-page PDF.",
                idx.saturating_add(1)
            ));
        };
        let delta = rotation_deltas.get(i).copied().unwrap_or(0);
        selected.push((pid, delta));
    }

    let mut dst = Document::with_version(if is_supported_version(&src.version) {
        src.version.clone()
    } else {
        "1.5".to_string()
    });
    dst.reference_table.cross_reference_type = XrefType::CrossReferenceTable;

    let mut next_id: u32 = 1;
    let catalog_id = match alloc_id(&mut next_id) {
        Ok(id) => id,
        Err(e) => return e,
    };
    let pages_id = match alloc_id(&mut next_id) {
        Ok(id) => id,
        Err(e) => return e,
    };

    let mut kids: Vec<Object> = Vec::with_capacity(selected.len());
    let mut copied_objects: usize = 0;
    let mut info_id_out: Option<ObjectId> = None;

    let outcome = copy_pages_into(
        src,
        &mut dst,
        &mut next_id,
        &selected,
        pages_id,
        &mut kids,
        &mut copied_objects,
        true,
        &mut info_id_out,
        cancel_flag,
    );
    if outcome != PdfOpOutcome::Ok {
        return outcome;
    }

    finish_and_save(
        &mut dst,
        catalog_id,
        pages_id,
        kids,
        info_id_out,
        next_id.saturating_sub(1),
        output_path,
        cancel_flag,
    )
}

fn load_checked_document(path: &str) -> Result<Document, PdfOpOutcome> {
    let meta = fs::metadata(path)
        .map_err(|e| PdfOpOutcome::Error(format!("Failed to stat input PDF: {e}")))?;
    if !meta.is_file() || meta.len() == 0 {
        return Err(PdfOpOutcome::Error(
            "The selected file is empty or corrupted.".to_string(),
        ));
    }

    let doc = Document::load(path)
        .map_err(|e| PdfOpOutcome::Error(format!("Failed to parse PDF: {e}")))?;

    if doc.is_encrypted() || doc.trailer.has(b"Encrypt") {
        return Err(PdfOpOutcome::FallbackUnsupported);
    }
    if doc.objects.len() > MAX_OBJECTS_LIMIT {
        return Err(PdfOpOutcome::Error(
            "PDF exceeds the maximum supported object count.".to_string(),
        ));
    }
    if let Ok(catalog) = doc.catalog() {
        if catalog.has(b"AcroForm") {
            return Err(PdfOpOutcome::FallbackUnsupported);
        }
    } else {
        return Err(PdfOpOutcome::FallbackUnsupported);
    }
    if has_signature_object(&doc) {
        return Err(PdfOpOutcome::FallbackUnsupported);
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

#[allow(clippy::too_many_arguments)]
fn copy_pages_into(
    src: &Document,
    dst: &mut Document,
    next_id: &mut u32,
    selected_pages: &[(ObjectId, i32)],
    dst_pages_id: ObjectId,
    dst_kids: &mut Vec<Object>,
    copied_objects: &mut usize,
    copy_info: bool,
    info_id_out: &mut Option<ObjectId>,
    cancel_flag: Option<&AtomicBool>,
) -> PdfOpOutcome {
    let mut id_map: HashMap<ObjectId, ObjectId> = HashMap::new();
    let mut worklist: Vec<(ObjectId, ObjectId)> = Vec::new();
    let mut queued: HashSet<ObjectId> = HashSet::new();
    let mut prepared_pages: Vec<(ObjectId, Dictionary)> = Vec::with_capacity(selected_pages.len());
    let mut seen_src_pages: HashSet<ObjectId> = HashSet::new();

    // First assign distinct destination IDs to every output page (handles duplicates safely)
    // and materialize inherited attributes before reparenting to the flat /Pages node.
    for &(src_page_id, rotation_delta) in selected_pages {
        if is_cancelled(cancel_flag) {
            return PdfOpOutcome::Cancelled;
        }
        let mut page_dict = match src.get_object(src_page_id) {
            Ok(Object::Dictionary(d)) => d.clone(),
            _ => return PdfOpOutcome::FallbackUnsupported,
        };
        materialize_inherited_attrs(src, src_page_id, &mut page_dict);
        if !page_dict.has(b"MediaBox") {
            return PdfOpOutcome::FallbackUnsupported;
        }

        if rotation_delta != 0 {
            let base_rot = page_dict
                .get(b"Rotate")
                .ok()
                .and_then(|o| src.dereference(o).ok().map(|(_, v)| v))
                .and_then(|o| o.as_i64().ok())
                .unwrap_or(0);
            let combined = (base_rot.saturating_add(rotation_delta as i64)).rem_euclid(360);
            page_dict.set("Rotate", Object::Integer(combined));
        }

        let dst_page_id = match alloc_id(next_id) {
            Ok(id) => id,
            Err(e) => return e,
        };
        if seen_src_pages.insert(src_page_id) {
            id_map.insert(src_page_id, dst_page_id);
        }
        page_dict.set("Parent", Object::Reference(dst_pages_id));
        dst_kids.push(Object::Reference(dst_page_id));
        prepared_pages.push((dst_page_id, page_dict));
    }

    // Rewrite references inside each prepared page dict and enqueue reachable non-page objects.
    for (dst_page_id, mut page_dict) in prepared_pages {
        *copied_objects = copied_objects.saturating_add(1);
        if (*copied_objects).is_multiple_of(CANCEL_CHECK_INTERVAL) && is_cancelled(cancel_flag) {
            return PdfOpOutcome::Cancelled;
        }
        if *copied_objects > MAX_OBJECTS_LIMIT {
            return PdfOpOutcome::Error(
                "PDF exceeds the maximum supported object count.".to_string(),
            );
        }
        let outcome = remap_dict_except_parent(
            src,
            &mut page_dict,
            next_id,
            &mut id_map,
            &mut worklist,
            &mut queued,
        );
        if outcome != PdfOpOutcome::Ok {
            return outcome;
        }
        dst.objects.insert(dst_page_id, Object::Dictionary(page_dict));
    }

    // Optionally carry over document /Info dictionary (for single-doc ops and first merged PDF).
    if copy_info && info_id_out.is_none() {
        if let Ok(Object::Reference(src_info_id)) = src.trailer.get(b"Info") {
            if src.has_object(*src_info_id) {
                match allocate_and_enqueue(src_info_id, src, next_id, &mut id_map, &mut worklist, &mut queued) {
                    Ok(Some(dst_info_id)) => *info_id_out = Some(dst_info_id),
                    Ok(None) => {}
                    Err(e) => return e,
                }
            }
        }
    }

    // Iterative BFS copying only reachable objects (dropped pages and their streams are skipped).
    while let Some((src_id, dst_id)) = worklist.pop() {
        *copied_objects = copied_objects.saturating_add(1);
        if (*copied_objects).is_multiple_of(CANCEL_CHECK_INTERVAL) && is_cancelled(cancel_flag) {
            return PdfOpOutcome::Cancelled;
        }
        if *copied_objects > MAX_OBJECTS_LIMIT {
            return PdfOpOutcome::Error(
                "PDF exceeds the maximum supported object count.".to_string(),
            );
        }
        let mut obj = match src.get_object(src_id) {
            Ok(o) => o.clone(),
            Err(_) => continue,
        };
        let outcome = remap_object(src, &mut obj, next_id, &mut id_map, &mut worklist, &mut queued);
        if outcome != PdfOpOutcome::Ok {
            return outcome;
        }
        dst.objects.insert(dst_id, obj);
    }

    PdfOpOutcome::Ok
}

fn materialize_inherited_attrs(src: &Document, page_id: ObjectId, page_dict: &mut Dictionary) {
    let inheritable: [&[u8]; 4] = [b"MediaBox", b"CropBox", b"Resources", b"Rotate"];
    let mut visited: HashSet<ObjectId> = HashSet::new();
    visited.insert(page_id);

    let mut parent_opt = page_dict
        .get(b"Parent")
        .ok()
        .and_then(|o| o.as_reference().ok());

    let mut depth = 0usize;
    while let Some(parent_id) = parent_opt {
        if depth >= MAX_PARENT_DEPTH || !visited.insert(parent_id) {
            break;
        }
        depth += 1;
        let Ok(Object::Dictionary(parent_dict)) = src.get_object(parent_id) else {
            break;
        };
        for key in inheritable {
            if !page_dict.has(key) {
                if let Ok(val) = parent_dict.get(key) {
                    page_dict.set(key.to_vec(), val.clone());
                }
            }
        }
        parent_opt = parent_dict
            .get(b"Parent")
            .ok()
            .and_then(|o| o.as_reference().ok());
    }
}

fn remap_dict_except_parent(
    src: &Document,
    dict: &mut Dictionary,
    next_id: &mut u32,
    id_map: &mut HashMap<ObjectId, ObjectId>,
    worklist: &mut Vec<(ObjectId, ObjectId)>,
    queued: &mut HashSet<ObjectId>,
) -> PdfOpOutcome {
    for (key, value) in dict.iter_mut() {
        if key.as_slice() == b"Parent" {
            continue;
        }
        let outcome = remap_object(src, value, next_id, id_map, worklist, queued);
        if outcome != PdfOpOutcome::Ok {
            return outcome;
        }
    }
    PdfOpOutcome::Ok
}

fn remap_object(
    src: &Document,
    obj: &mut Object,
    next_id: &mut u32,
    id_map: &mut HashMap<ObjectId, ObjectId>,
    worklist: &mut Vec<(ObjectId, ObjectId)>,
    queued: &mut HashSet<ObjectId>,
) -> PdfOpOutcome {
    match obj {
        Object::Reference(ref mut id) => {
            let old_id = *id;
            if let Some(&mapped) = id_map.get(&old_id) {
                *id = mapped;
                return PdfOpOutcome::Ok;
            }
            match allocate_and_enqueue(&old_id, src, next_id, id_map, worklist, queued) {
                Ok(Some(new_id)) => {
                    *id = new_id;
                    PdfOpOutcome::Ok
                }
                Ok(None) => {
                    // Unselected /Page or /Pages reference (e.g. a link annotation to a dropped page).
                    *obj = Object::Null;
                    PdfOpOutcome::Ok
                }
                Err(e) => e,
            }
        }
        Object::Array(items) => {
            for item in items.iter_mut() {
                let outcome = remap_object(src, item, next_id, id_map, worklist, queued);
                if outcome != PdfOpOutcome::Ok {
                    return outcome;
                }
            }
            PdfOpOutcome::Ok
        }
        Object::Dictionary(dict) => {
            for (_, val) in dict.iter_mut() {
                let outcome = remap_object(src, val, next_id, id_map, worklist, queued);
                if outcome != PdfOpOutcome::Ok {
                    return outcome;
                }
            }
            PdfOpOutcome::Ok
        }
        Object::Stream(stream) => {
            for (_, val) in stream.dict.iter_mut() {
                let outcome = remap_object(src, val, next_id, id_map, worklist, queued);
                if outcome != PdfOpOutcome::Ok {
                    return outcome;
                }
            }
            PdfOpOutcome::Ok
        }
        _ => PdfOpOutcome::Ok,
    }
}

fn allocate_and_enqueue(
    old_id: &ObjectId,
    src: &Document,
    next_id: &mut u32,
    id_map: &mut HashMap<ObjectId, ObjectId>,
    worklist: &mut Vec<(ObjectId, ObjectId)>,
    queued: &mut HashSet<ObjectId>,
) -> Result<Option<ObjectId>, PdfOpOutcome> {
    if let Some(&mapped) = id_map.get(old_id) {
        return Ok(Some(mapped));
    }
    let Ok(target_obj) = src.get_object(*old_id) else {
        return Ok(None);
    };
    if is_page_or_pages_object(target_obj) {
        return Ok(None);
    }
    let new_id = alloc_id(next_id)?;
    id_map.insert(*old_id, new_id);
    if queued.insert(*old_id) {
        worklist.push((*old_id, new_id));
    }
    Ok(Some(new_id))
}

#[allow(clippy::too_many_arguments)]
fn finish_and_save(
    dst: &mut Document,
    catalog_id: ObjectId,
    pages_id: ObjectId,
    kids: Vec<Object>,
    info_id_out: Option<ObjectId>,
    max_id: u32,
    output_path: &str,
    cancel_flag: Option<&AtomicBool>,
) -> PdfOpOutcome {
    if is_cancelled(cancel_flag) {
        return PdfOpOutcome::Cancelled;
    }

    let mut pages_dict = Dictionary::new();
    pages_dict.set("Type", Object::Name(b"Pages".to_vec()));
    pages_dict.set("Count", Object::Integer(kids.len() as i64));
    pages_dict.set("Kids", Object::Array(kids));
    dst.objects.insert(pages_id, Object::Dictionary(pages_dict));

    let mut catalog_dict = Dictionary::new();
    catalog_dict.set("Type", Object::Name(b"Catalog".to_vec()));
    catalog_dict.set("Pages", Object::Reference(pages_id));
    dst.objects
        .insert(catalog_id, Object::Dictionary(catalog_dict));

    dst.max_id = max_id;
    dst.trailer.set("Root", Object::Reference(catalog_id));
    if let Some(info_id) = info_id_out {
        dst.trailer.set("Info", Object::Reference(info_id));
    }

    let file = match File::create(output_path) {
        Ok(f) => f,
        Err(e) => return PdfOpOutcome::Error(format!("Failed to create output PDF: {e}")),
    };
    let mut writer = BufWriter::new(file);
    if let Err(e) = dst.save_to(&mut writer) {
        let _ = fs::remove_file(output_path);
        return PdfOpOutcome::Error(format!("Failed to write output PDF: {e}"));
    }
    use std::io::Write;
    if let Err(e) = writer.flush() {
        let _ = fs::remove_file(output_path);
        return PdfOpOutcome::Error(format!("Failed to flush output PDF: {e}"));
    }
    if is_cancelled(cancel_flag) {
        let _ = fs::remove_file(output_path);
        return PdfOpOutcome::Cancelled;
    }
    PdfOpOutcome::Ok
}

#[inline]
fn alloc_id(next_id: &mut u32) -> Result<ObjectId, PdfOpOutcome> {
    let id = *next_id;
    *next_id = id
        .checked_add(1)
        .ok_or_else(|| PdfOpOutcome::Error("PDF object ID overflow.".to_string()))?;
    Ok((id, 0))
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

#[inline]
fn is_page_or_pages_object(obj: &Object) -> bool {
    match obj {
        Object::Dictionary(d) => is_name_eq(d, b"Type", b"Page") || is_name_eq(d, b"Type", b"Pages"),
        _ => false,
    }
}

fn is_supported_version(v: &str) -> bool {
    v.len() >= 3 && v.starts_with("1.") || v.starts_with("2.")
}

fn remove_files(paths: &[String]) {
    for p in paths {
        let _ = fs::remove_file(p);
    }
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
        let dir = std::env::temp_dir().join(format!("omnipdf_pdf_ops_{nanos}_{name}"));
        let _ = fs::create_dir_all(&dir);
        dir.join(name).to_string_lossy().into_owned()
    }

    fn make_sample_pdf(path: &str, heights: &[i64], rotations: &[i64], payload_bytes: usize) {
        let mut doc = Document::with_version("1.5");
        let pages_id = doc.new_object_id();
        let font_id = doc.add_object(dictionary! {
            "Type" => "Font",
            "Subtype" => "Type1",
            "BaseFont" => "Helvetica",
        });
        let resources_id = doc.add_object(dictionary! {
            "Font" => dictionary! { "F1" => font_id },
        });
        let mut kids = Vec::new();
        for (i, &h) in heights.iter().enumerate() {
            let mut ops = vec![
                Operation::new("BT", vec![]),
                Operation::new("Tf", vec!["F1".into(), 12.into()]),
                Operation::new("Td", vec![24.into(), (h - 36).into()]),
                Operation::new("Tj", vec![Object::string_literal(format!("Page {}", i + 1))]),
                Operation::new("ET", vec![]),
            ];
            let content = Content { operations: std::mem::take(&mut ops) };
            let content_id = doc.add_object(Stream::new(dictionary! {}, content.encode().unwrap()));

            let mut page_dict = dictionary! {
                "Type" => "Page",
                "Parent" => pages_id,
                "MediaBox" => vec![0.into(), 0.into(), 300.into(), h.into()],
                "Contents" => content_id,
            };
            if payload_bytes > 0 {
                let raw = vec![(i as u8).wrapping_mul(37).wrapping_add(11); payload_bytes];
                let xobj_id = doc.add_object(Stream::new(
                    dictionary! {
                        "Type" => "XObject",
                        "Subtype" => "Form",
                        "BBox" => vec![0.into(), 0.into(), 10.into(), 10.into()],
                    },
                    raw,
                ));
                let res = dictionary! {
                    "Font" => dictionary! { "F1" => font_id },
                    "XObject" => dictionary! { "X1" => xobj_id },
                };
                page_dict.set("Resources", res);
            }
            if let Some(&rot) = rotations.get(i) {
                if rot != 0 {
                    page_dict.set("Rotate", rot);
                }
            }
            kids.push(doc.add_object(page_dict).into());
        }
        // Put inherited Resources on /Pages node when payload_bytes == 0 to verify inheritance.
        let mut pages_dict = dictionary! {
            "Type" => "Pages",
            "Kids" => kids,
            "Count" => heights.len() as i64,
        };
        if payload_bytes == 0 {
            pages_dict.set("Resources", resources_id);
        }
        doc.objects.insert(pages_id, Object::Dictionary(pages_dict));
        let catalog_id = doc.add_object(dictionary! {
            "Type" => "Catalog",
            "Pages" => pages_id,
        });
        doc.trailer.set("Root", catalog_id);
        doc.save(path).unwrap();
    }

    #[test]
    fn merge_split_reorder_rotate_and_prune_work_and_shrink_size() {
        let a = temp_path("a.pdf");
        let b = temp_path("b.pdf");
        let merged = temp_path("merged.pdf");
        let org = temp_path("org.pdf");
        let split1 = temp_path("split1.pdf");
        let split2 = temp_path("split2.pdf");

        make_sample_pdf(&a, &[200, 300], &[90, 0], 0);
        make_sample_pdf(&b, &[400, 500, 600, 700], &[0, 180, 0, 270], 16_384);

        assert_eq!(get_page_count(&a), Ok(2));
        assert_eq!(
            merge_pdfs(&[a.clone(), b.clone()], &merged, None),
            PdfOpOutcome::Ok
        );
        let merged_doc = Document::load(&merged).unwrap();
        let merged_pages: Vec<ObjectId> = merged_doc.get_pages().into_values().collect();
        assert_eq!(merged_pages.len(), 6);
        assert!(merged_doc.get_object(merged_pages[0]).unwrap().as_dict().unwrap().has(b"Resources"));
        assert_eq!(
            merged_doc
                .get_object(merged_pages[0])
                .unwrap()
                .as_dict()
                .unwrap()
                .get(b"Rotate")
                .unwrap()
                .as_i64()
                .unwrap(),
            90
        );

        // Organize: reorder, delete middle, duplicate page 0 with different rotations.
        assert_eq!(
            organize_pages(&b, &org, &[3, 0, 0], &[90, 90, 180], None),
            PdfOpOutcome::Ok
        );
        let org_doc = Document::load(&org).unwrap();
        let org_pages: Vec<ObjectId> = org_doc.get_pages().into_values().collect();
        assert_eq!(org_pages.len(), 3);
        assert_ne!(org_pages[1], org_pages[2], "duplicate page must get distinct ObjectId");
        assert_eq!(
            org_doc.get_object(org_pages[0]).unwrap().as_dict().unwrap().get(b"Rotate").unwrap().as_i64().unwrap(),
            0 // (270 + 90) % 360 == 0
        );
        assert_eq!(
            org_doc.get_object(org_pages[1]).unwrap().as_dict().unwrap().get(b"Rotate").unwrap().as_i64().unwrap(),
            90
        );
        assert_eq!(
            org_doc.get_object(org_pages[2]).unwrap().as_dict().unwrap().get(b"Rotate").unwrap().as_i64().unwrap(),
            180
        );

        // Deleting 3 of 4 heavy pages must strictly reduce output size.
        let single = temp_path("single.pdf");
        assert_eq!(organize_pages(&b, &single, &[0], &[0], None), PdfOpOutcome::Ok);
        let full_len = fs::metadata(&b).unwrap().len();
        let single_len = fs::metadata(&single).unwrap().len();
        assert!(
            single_len < full_len / 2,
            "expected pruned PDF ({single_len}) to be < half of original ({full_len})"
        );

        // Split chunks in one load.
        let chunk_refs: [&[usize]; 2] = [&[0, 1], &[3]];
        assert_eq!(
            split_pdf_chunks(&b, &[split1.clone(), split2.clone()], &chunk_refs, None),
            PdfOpOutcome::Ok
        );
        assert_eq!(get_page_count(&split1), Ok(2));
        assert_eq!(get_page_count(&split2), Ok(1));

        for p in [a, b, merged, org, single, split1, split2] {
            let _ = fs::remove_dir_all(std::path::Path::new(&p).parent().unwrap());
        }
    }

    #[test]
    fn encrypted_corrupt_acroform_and_cancel_return_typed_outcomes() {
        let enc_path = temp_path("enc.pdf");
        let form_path = temp_path("form.pdf");
        let corrupt_path = temp_path("corrupt.pdf");
        let plain_path = temp_path("plain.pdf");
        let out_path = temp_path("out.pdf");

        make_sample_pdf(&plain_path, &[200, 300], &[0, 0], 0);

        // Trailer with /Encrypt -> FallbackUnsupported
        let mut enc_doc = Document::load(&plain_path).unwrap();
        let enc_dict_id = enc_doc.add_object(dictionary! { "Filter" => "Standard", "V" => 5 });
        enc_doc.trailer.set("Encrypt", enc_dict_id);
        enc_doc.save(&enc_path).unwrap();
        assert_eq!(get_page_count(&enc_path), Err(PdfOpOutcome::FallbackUnsupported));
        assert_eq!(
            merge_pdfs(&[plain_path.clone(), enc_path.clone()], &out_path, None),
            PdfOpOutcome::FallbackUnsupported
        );

        // Catalog with /AcroForm -> FallbackUnsupported
        let mut form_doc = Document::load(&plain_path).unwrap();
        let form_id = form_doc.add_object(dictionary! { "Fields" => vec![] });
        form_doc.catalog_mut().unwrap().set("AcroForm", form_id);
        form_doc.save(&form_path).unwrap();
        assert_eq!(get_page_count(&form_path), Err(PdfOpOutcome::FallbackUnsupported));

        // Corrupt bytes -> Error (zero panic)
        fs::write(&corrupt_path, b"not a valid pdf file").unwrap();
        assert!(matches!(get_page_count(&corrupt_path), Err(PdfOpOutcome::Error(_))));
        assert!(matches!(
            organize_pages(&corrupt_path, &out_path, &[0], &[], None),
            PdfOpOutcome::Error(_)
        ));

        // Cancelled flag -> Cancelled and no output left behind
        let flag = AtomicBool::new(true);
        assert_eq!(
            organize_pages(&plain_path, &out_path, &[0], &[], Some(&flag)),
            PdfOpOutcome::Cancelled
        );
        assert!(!std::path::Path::new(&out_path).exists());

        for p in [enc_path, form_path, corrupt_path, plain_path, out_path] {
            let _ = fs::remove_dir_all(std::path::Path::new(&p).parent().unwrap());
        }
    }
}
