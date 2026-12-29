#![forbid(unsafe_code)]

use quick_xml::events::{BytesStart, Event};
use quick_xml::Reader;
use std::collections::{HashMap, HashSet};
use std::fmt;
use std::fs::{self, File};
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use zip::read::ZipArchive;

const DOCUMENT_XML_PATH: &str = "word/document.xml";
const DOCUMENT_RELS_PATH: &str = "word/_rels/document.xml.rels";
const STYLES_XML_PATH: &str = "word/styles.xml";
const NUMBERING_XML_PATH: &str = "word/numbering.xml";
const MEDIA_PREFIX: &str = "word/media/";

const EMU_PER_POINT: f64 = 12_700.0;
const MAX_IMAGE_EMU: f64 = 100_000_000.0;
const MAX_SPACING_PT: f32 = 200.0;
const MAX_PARAGRAPH_CHARS: usize = 50_000;
const RATIO_CHECK_MIN_BYTES: u64 = 64 * 1024;
const COPY_BUFFER_SIZE: usize = 16 * 1024;
const MAGIC_HEADER_READ_BYTES: usize = 8;

const UNSAFE_XML_DECLARATION_MESSAGE: &str =
    "This document contains unsupported XML declarations and was blocked for safety.";
const LEGACY_OR_ENCRYPTED_MESSAGE: &str =
    "Legacy .doc and password-protected Word files aren't supported. Please save as an unprotected .docx and try again.";
const ENCRYPTED_DOCX_MESSAGE: &str =
    "Password-protected .docx files aren't supported. Please remove the password in Word and try again.";

#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error)]
#[uniffi(flat_error)]
pub enum DocxError {
    InvalidArchive { message: String },
    UnsafeXml { message: String },
    LimitExceeded { message: String },
    Cancelled,
    IoError { message: String },
    ParseError { message: String },
}

impl fmt::Display for DocxError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            DocxError::InvalidArchive { message }
            | DocxError::UnsafeXml { message }
            | DocxError::LimitExceeded { message }
            | DocxError::IoError { message }
            | DocxError::ParseError { message } => write!(f, "{message}"),
            DocxError::Cancelled => write!(f, "Operation cancelled."),
        }
    }
}

impl std::error::Error for DocxError {}

#[derive(uniffi::Object)]
pub struct DocxCancelFlag {
    flag: AtomicBool,
}

#[uniffi::export]
impl DocxCancelFlag {
    #[uniffi::constructor]
    pub fn new() -> Self {
        Self {
            flag: AtomicBool::new(false),
        }
    }

    pub fn cancel(&self) {
        self.flag.store(true, Ordering::Release);
    }

    pub fn is_cancelled(&self) -> bool {
        self.flag.load(Ordering::Acquire)
    }
}

#[derive(Debug, Clone, Copy, uniffi::Record)]
pub struct DocxParseLimits {
    pub max_total_uncompressed_bytes: u64,
    pub max_single_xml_bytes: u64,
    pub max_single_media_bytes: u64,
    pub max_total_media_bytes: u64,
    pub max_entry_count: u32,
    pub max_compression_ratio: f64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum NativeDocxAlignment {
    Left,
    Center,
    Right,
    Justify,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NativeDocxInlineRun {
    pub text: String,
    pub bold: bool,
    pub italic: bool,
    pub underline: bool,
    pub strikethrough: bool,
    pub font_size_sp: Option<f32>,
    pub color_argb: Option<i32>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct NativeDocxListInfo {
    pub is_ordered: bool,
    pub ordinal: i32,
    pub level: i32,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NativeDocxParagraph {
    pub runs: Vec<NativeDocxInlineRun>,
    pub heading_level: Option<i32>,
    pub is_title: bool,
    pub is_subtitle: bool,
    pub alignment: NativeDocxAlignment,
    pub list_info: Option<NativeDocxListInfo>,
    pub spacing_before_pt: Option<f32>,
    pub spacing_after_pt: Option<f32>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NativeDocxTableCell {
    pub paragraphs: Vec<NativeDocxParagraph>,
    pub grid_span: i32,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NativeDocxTableRow {
    pub cells: Vec<NativeDocxTableCell>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Enum)]
pub enum NativeDocxBlock {
    Paragraph { data: NativeDocxParagraph },
    Table { rows: Vec<NativeDocxTableRow> },
    Image {
        media_path: String,
        extracted_path: Option<String>,
        alt_text: Option<String>,
        width_pt: Option<f32>,
        height_pt: Option<f32>,
    },
    PageBreak,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct NativeDocxDocument {
    pub blocks: Vec<NativeDocxBlock>,
}

#[derive(Debug, Clone)]
struct StyleDefinition {
    based_on: Option<String>,
    heading_level: Option<i32>,
    is_title: bool,
    is_subtitle: bool,
    bold: Option<bool>,
    italic: Option<bool>,
    font_size_pt: Option<f32>,
    color_argb: Option<i32>,
    alignment: Option<NativeDocxAlignment>,
}

#[derive(Debug, Clone, Default)]
struct RunStyle {
    bold: bool,
    italic: bool,
    underline: bool,
    strikethrough: bool,
    font_size_sp: Option<f32>,
    color_argb: Option<i32>,
}

impl RunStyle {
    fn to_run(&self, text: String) -> NativeDocxInlineRun {
        NativeDocxInlineRun {
            text,
            bold: self.bold,
            italic: self.italic,
            underline: self.underline,
            strikethrough: self.strikethrough,
            font_size_sp: self.font_size_sp,
            color_argb: self.color_argb,
        }
    }
}

struct ExtractedMedia {
    path: PathBuf,
}

struct MediaCleanupGuard {
    files: Vec<PathBuf>,
    keep: HashSet<PathBuf>,
    armed: bool,
}

impl MediaCleanupGuard {
    fn new() -> Self {
        Self {
            files: Vec::new(),
            keep: HashSet::new(),
            armed: true,
        }
    }

    fn record(&mut self, path: PathBuf) {
        self.files.push(path);
    }

    fn retain(&mut self, path: PathBuf) {
        self.keep.insert(path);
    }

    fn disarm_unreferenced(mut self) {
        for path in self.files.drain(..) {
            if !self.keep.contains(&path) {
                let _ = fs::remove_file(path);
            }
        }
        self.armed = false;
    }
}

impl Drop for MediaCleanupGuard {
    fn drop(&mut self) {
        if self.armed {
            for path in &self.files {
                let _ = fs::remove_file(path);
            }
        }
    }
}

fn check_cancelled(flag: Option<&DocxCancelFlag>) -> Result<(), DocxError> {
    if let Some(f) = flag {
        if f.is_cancelled() {
            return Err(DocxError::Cancelled);
        }
    }
    Ok(())
}

fn io_err(err: std::io::Error) -> DocxError {
    DocxError::IoError {
        message: err.to_string(),
    }
}

fn invalid_archive(msg: impl Into<String>) -> DocxError {
    DocxError::InvalidArchive {
        message: msg.into(),
    }
}

fn unsafe_xml(msg: impl Into<String>) -> DocxError {
    DocxError::UnsafeXml {
        message: msg.into(),
    }
}

fn limit_exceeded(msg: impl Into<String>) -> DocxError {
    DocxError::LimitExceeded {
        message: msg.into(),
    }
}

fn parse_err(msg: impl Into<String>) -> DocxError {
    DocxError::ParseError {
        message: msg.into(),
    }
}

fn verify_magic_bytes(file: &mut File) -> Result<(), DocxError> {
    let mut header = [0u8; MAGIC_HEADER_READ_BYTES];
    let mut read = 0usize;
    while read < MAGIC_HEADER_READ_BYTES {
        let slice = header
            .get_mut(read..MAGIC_HEADER_READ_BYTES)
            .ok_or_else(|| invalid_archive("Header buffer error."))?;
        let n = file.read(slice).map_err(io_err)?;
        if n == 0 {
            break;
        }
        read = read.saturating_add(n);
    }
    if read < 4 {
        return Err(invalid_archive(
            "The selected file is empty or too short to be a valid .docx document.",
        ));
    }

    let b0 = header.first().copied().unwrap_or(0);
    let b1 = header.get(1).copied().unwrap_or(0);
    let b2 = header.get(2).copied().unwrap_or(0);
    let b3 = header.get(3).copied().unwrap_or(0);

    if b0 == 0xD0 && b1 == 0xCF && b2 == 0x11 && b3 == 0xE0 {
        return Err(invalid_archive(LEGACY_OR_ENCRYPTED_MESSAGE));
    }
    let is_zip = b0 == 0x50
        && b1 == 0x4B
        && ((b2 == 0x03 && b3 == 0x04) || (b2 == 0x05 && b3 == 0x06) || (b2 == 0x07 && b3 == 0x08));
    if !is_zip {
        return Err(invalid_archive("This file isn't a valid .docx Word document."));
    }

    file.seek(SeekFrom::Start(0)).map_err(io_err)?;
    Ok(())
}

fn validate_and_normalize_zip_path(entry_name: &str) -> Result<String, DocxError> {
    if entry_name.trim().is_empty() || entry_name.contains('\0') {
        return Err(invalid_archive(
            "This document contains an invalid archive entry name.",
        ));
    }
    if entry_name.contains('\\') {
        return Err(invalid_archive(
            "This document contains an unsafe backslash path entry.",
        ));
    }
    if entry_name.starts_with('/') || starts_with_windows_drive(entry_name) {
        return Err(invalid_archive(
            "This document contains an unsafe absolute path entry.",
        ));
    }
    let mut parts = Vec::new();
    for seg in entry_name.split('/') {
        if seg == ".." {
            return Err(invalid_archive(
                "This document contains an unsafe path traversal entry.",
            ));
        }
        if !seg.is_empty() && seg != "." {
            parts.push(seg);
        }
    }
    Ok(parts.join("/"))
}

fn starts_with_windows_drive(s: &str) -> bool {
    let mut chars = s.chars();
    matches!((chars.next(), chars.next()), (Some(c), Some(':')) if c.is_ascii_alphabetic())
}

fn is_encrypted_package_entry(normalized_lower: &str) -> bool {
    normalized_lower == "encryptioninfo"
        || normalized_lower == "encryptedpackage"
        || normalized_lower.ends_with("/encryptioninfo")
        || normalized_lower.ends_with("/encryptedpackage")
}

fn safe_media_extension(lower_path: &str) -> Option<&'static str> {
    if lower_path.ends_with(".png") {
        Some("png")
    } else if lower_path.ends_with(".jpg") {
        Some("jpg")
    } else if lower_path.ends_with(".jpeg") {
        Some("jpeg")
    } else if lower_path.ends_with(".webp") {
        Some("webp")
    } else if lower_path.ends_with(".bmp") {
        Some("bmp")
    } else if lower_path.ends_with(".gif") {
        Some("gif")
    } else {
        None
    }
}

fn check_compression_ratio(
    uncompressed_bytes: u64,
    compressed_size: u64,
    max_ratio: f64,
) -> Result<(), DocxError> {
    if compressed_size > 0 && uncompressed_bytes > RATIO_CHECK_MIN_BYTES && max_ratio.is_finite() {
        let ratio = (uncompressed_bytes as f64) / (compressed_size as f64);
        if ratio > max_ratio {
            return Err(limit_exceeded(
                "This archive has an unsafe compression ratio and was blocked for safety.",
            ));
        }
    }
    Ok(())
}

fn read_entry_to_vec<R: Read>(
    reader: R,
    compressed_size: u64,
    max_entry_bytes: u64,
    current_total: u64,
    limits: &DocxParseLimits,
    cancel_flag: Option<&DocxCancelFlag>,
) -> Result<Vec<u8>, DocxError> {
    let take_cap = max_entry_bytes.saturating_add(1);
    let mut limited = reader.take(take_cap);
    let mut buf = [0u8; COPY_BUFFER_SIZE];
    let mut out = Vec::new();
    let mut entry_bytes = 0u64;

    loop {
        check_cancelled(cancel_flag)?;
        let n = limited.read(&mut buf).map_err(io_err)?;
        if n == 0 {
            break;
        }
        entry_bytes = entry_bytes
            .checked_add(n as u64)
            .ok_or_else(|| limit_exceeded("Embedded file size overflow."))?;
        if entry_bytes > max_entry_bytes {
            return Err(limit_exceeded(
                "This document exceeds the safe embedded file size limit.",
            ));
        }
        let next_total = current_total
            .checked_add(entry_bytes)
            .ok_or_else(|| limit_exceeded("Archive uncompressed size overflow."))?;
        if next_total > limits.max_total_uncompressed_bytes {
            return Err(limit_exceeded(
                "This document is too large to convert safely on this device.",
            ));
        }
        check_compression_ratio(entry_bytes, compressed_size, limits.max_compression_ratio)?;
        let slice = buf
            .get(..n)
            .ok_or_else(|| parse_err("Internal read buffer slice error."))?;
        out.extend_from_slice(slice);
    }
    Ok(out)
}

fn drain_entry_bounded<R: Read>(
    reader: R,
    compressed_size: u64,
    max_entry_bytes: Option<u64>,
    current_total: u64,
    limits: &DocxParseLimits,
    cancel_flag: Option<&DocxCancelFlag>,
) -> Result<u64, DocxError> {
    let remaining_total = limits
        .max_total_uncompressed_bytes
        .saturating_sub(current_total);
    let cap = match max_entry_bytes {
        Some(m) => m.min(remaining_total).saturating_add(1),
        None => remaining_total.saturating_add(1),
    };
    let mut limited = reader.take(cap);
    let mut buf = [0u8; COPY_BUFFER_SIZE];
    let mut entry_bytes = 0u64;

    loop {
        check_cancelled(cancel_flag)?;
        let n = limited.read(&mut buf).map_err(io_err)?;
        if n == 0 {
            break;
        }
        entry_bytes = entry_bytes
            .checked_add(n as u64)
            .ok_or_else(|| limit_exceeded("Embedded file size overflow."))?;
        if let Some(max_e) = max_entry_bytes {
            if entry_bytes > max_e {
                return Err(limit_exceeded(
                    "This document exceeds the safe embedded file size limit.",
                ));
            }
        }
        let next_total = current_total
            .checked_add(entry_bytes)
            .ok_or_else(|| limit_exceeded("Archive uncompressed size overflow."))?;
        if next_total > limits.max_total_uncompressed_bytes {
            return Err(limit_exceeded(
                "This document is too large to convert safely on this device.",
            ));
        }
        check_compression_ratio(entry_bytes, compressed_size, limits.max_compression_ratio)?;
    }
    Ok(entry_bytes)
}

fn extract_media_entry_to_file<R: Read>(
    reader: R,
    compressed_size: u64,
    current_total: u64,
    current_media_total: u64,
    media_out_dir: &Path,
    file_name: &str,
    limits: &DocxParseLimits,
    cancel_flag: Option<&DocxCancelFlag>,
    cleanup: &mut MediaCleanupGuard,
) -> Result<(u64, Option<PathBuf>), DocxError> {
    let take_cap = limits.max_single_media_bytes.saturating_add(1);
    let mut limited = reader.take(take_cap);
    let mut buf = [0u8; COPY_BUFFER_SIZE];
    let mut entry_bytes = 0u64;
    let mut out_file: Option<File> = None;
    let mut out_path: Option<PathBuf> = None;
    let mut skipped_for_media_cap = false;

    loop {
        check_cancelled(cancel_flag)?;
        let n = limited.read(&mut buf).map_err(io_err)?;
        if n == 0 {
            break;
        }
        entry_bytes = entry_bytes
            .checked_add(n as u64)
            .ok_or_else(|| limit_exceeded("Media entry size overflow."))?;
        if entry_bytes > limits.max_single_media_bytes {
            return Err(limit_exceeded(
                "This document exceeds the safe embedded file size limit.",
            ));
        }
        let next_total = current_total
            .checked_add(entry_bytes)
            .ok_or_else(|| limit_exceeded("Archive uncompressed size overflow."))?;
        if next_total > limits.max_total_uncompressed_bytes {
            return Err(limit_exceeded(
                "This document is too large to convert safely on this device.",
            ));
        }
        check_compression_ratio(entry_bytes, compressed_size, limits.max_compression_ratio)?;

        let next_media_total = current_media_total.saturating_add(entry_bytes);
        if next_media_total > limits.max_total_media_bytes {
            if !skipped_for_media_cap {
                skipped_for_media_cap = true;
                out_file = None;
                if let Some(p) = out_path.take() {
                    let _ = fs::remove_file(p);
                }
            }
            continue;
        }

        if out_file.is_none() && !skipped_for_media_cap {
            fs::create_dir_all(media_out_dir).map_err(io_err)?;
            let target = media_out_dir.join(file_name);
            let f = File::create(&target).map_err(io_err)?;
            cleanup.record(target.clone());
            out_path = Some(target);
            out_file = Some(f);
        }

        if let Some(f) = out_file.as_mut() {
            let slice = buf
                .get(..n)
                .ok_or_else(|| parse_err("Internal read buffer slice error."))?;
            f.write_all(slice).map_err(io_err)?;
        }
    }

    if let Some(mut f) = out_file {
        f.flush().map_err(io_err)?;
    }

    if skipped_for_media_cap {
        Ok((entry_bytes, None))
    } else {
        Ok((entry_bytes, out_path))
    }
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum DecodedEncoding {
    Utf8,
    Utf16,
}

fn decode_utf16_bytes(bytes: &[u8], little_endian: bool, max_output_bytes: usize) -> Result<String, DocxError> {
    if bytes.len() % 2 != 0 {
        return Err(parse_err("XML UTF-16 byte stream has an odd length."));
    }
    let iter = bytes.chunks_exact(2).map(|pair| {
        if let [b0, b1] = *pair {
            if little_endian {
                u16::from_le_bytes([b0, b1])
            } else {
                u16::from_be_bytes([b0, b1])
            }
        } else {
            0
        }
    });
    let mut out = String::with_capacity(bytes.len().min(max_output_bytes));
    for decoded in char::decode_utf16(iter) {
        let ch = decoded.map_err(|_| parse_err("XML contains invalid UTF-16 surrogate data."))?;
        let next_len = out
            .len()
            .checked_add(ch.len_utf8())
            .ok_or_else(|| limit_exceeded("Decoded XML size overflow."))?;
        if next_len > max_output_bytes {
            return Err(limit_exceeded(
                "This document exceeds the safe embedded file size limit.",
            ));
        }
        out.push(ch);
    }
    Ok(out)
}

fn decode_xml_bytes_to_utf8(bytes: &[u8], max_output_bytes: usize) -> Result<(String, DecodedEncoding), DocxError> {
    if let Some(rest) = bytes.strip_prefix(&[0xEF, 0xBB, 0xBF]) {
        let s = std::str::from_utf8(rest)
            .map_err(|_| parse_err("XML contains invalid UTF-8 bytes."))?;
        return Ok((s.to_owned(), DecodedEncoding::Utf8));
    }
    if let Some(rest) = bytes.strip_prefix(&[0xFF, 0xFE]) {
        return Ok((
            decode_utf16_bytes(rest, true, max_output_bytes)?,
            DecodedEncoding::Utf16,
        ));
    }
    if let Some(rest) = bytes.strip_prefix(&[0xFE, 0xFF]) {
        return Ok((
            decode_utf16_bytes(rest, false, max_output_bytes)?,
            DecodedEncoding::Utf16,
        ));
    }
    // Handle BOM-less UTF-16 XML prologs beginning with '<'
    if bytes.starts_with(&[0x3C, 0x00]) {
        return Ok((
            decode_utf16_bytes(bytes, true, max_output_bytes)?,
            DecodedEncoding::Utf16,
        ));
    }
    if bytes.starts_with(&[0x00, 0x3C]) {
        return Ok((
            decode_utf16_bytes(bytes, false, max_output_bytes)?,
            DecodedEncoding::Utf16,
        ));
    }

    let s = std::str::from_utf8(bytes)
        .map_err(|_| parse_err("XML contains unsupported encoding or invalid UTF-8 bytes."))?;
    Ok((s.to_owned(), DecodedEncoding::Utf8))
}

fn validate_declared_encoding(raw_enc: &str, decoded_as: DecodedEncoding) -> Result<(), DocxError> {
    let lower = raw_enc.trim().to_ascii_lowercase();
    let allowed = match decoded_as {
        DecodedEncoding::Utf8 => matches!(lower.as_str(), "utf-8" | "utf8" | "us-ascii" | "ascii"),
        DecodedEncoding::Utf16 => matches!(
            lower.as_str(),
            "utf-16" | "utf16" | "utf-16le" | "utf16le" | "utf-16be" | "utf16be"
        ),
    };
    if !allowed {
        return Err(parse_err(format!(
            "Unsupported XML character encoding: {raw_enc}"
        )));
    }
    Ok(())
}

fn new_safe_reader(xml: &str) -> Reader<&[u8]> {
    let mut reader = Reader::from_str(xml);
    let cfg = reader.config_mut();
    cfg.expand_empty_elements = true;
    cfg.check_end_names = true;
    cfg.check_comments = true;
    cfg.allow_dangling_amp = false;
    reader
}

fn resolve_general_ref(ref_ev: &quick_xml::events::BytesRef<'_>) -> Result<String, DocxError> {
    if ref_ev.is_char_ref() {
        let ch = ref_ev
            .resolve_char_ref()
            .map_err(|_| unsafe_xml(UNSAFE_XML_DECLARATION_MESSAGE))?
            .ok_or_else(|| unsafe_xml(UNSAFE_XML_DECLARATION_MESSAGE))?;
        return Ok(ch.to_string());
    }
    match ref_ev.as_ref() {
        "amp" => Ok("&".to_owned()),
        "lt" => Ok("<".to_owned()),
        "gt" => Ok(">".to_owned()),
        "quot" => Ok("\"".to_owned()),
        "apos" => Ok("'".to_owned()),
        _ => Err(unsafe_xml(UNSAFE_XML_DECLARATION_MESSAGE)),
    }
}

fn local_name(raw: &str) -> &[u8] {
    let bytes = raw.as_bytes();
    match bytes.iter().position(|&b| b == b':') {
        Some(idx) => bytes.get(idx.saturating_add(1)..).unwrap_or(bytes),
        None => bytes,
    }
}

fn attr_value(start: &BytesStart<'_>, local_attr: &str) -> Result<Option<String>, DocxError> {
    let target = local_attr.as_bytes();
    for attr_res in start.attributes() {
        let attr = attr_res.map_err(|_| parse_err("Malformed XML attribute."))?;
        if local_name(attr.key.as_ref()) == target {
            let val = attr
                .normalized_value(quick_xml::XmlVersion::Implicit1_0)
                .map_err(|_| unsafe_xml(UNSAFE_XML_DECLARATION_MESSAGE))?;
            return Ok(Some(val.into_owned()));
        }
    }
    Ok(None)
}

fn next_safe_event<'a>(
    reader: &mut Reader<&'a [u8]>,
    decoded_as: DecodedEncoding,
    event_counter: &mut u64,
    cancel_flag: Option<&DocxCancelFlag>,
) -> Result<Event<'a>, DocxError> {
    loop {
        *event_counter = event_counter.saturating_add(1);
        if *event_counter == 1 || (*event_counter & 0xFF) == 0 {
            check_cancelled(cancel_flag)?;
        }
        let event = reader
            .read_event()
            .map_err(|e| parse_err(format!("The Word document contains malformed XML content: {e}")))?;
        match event {
            Event::DocType(_) => return Err(unsafe_xml(UNSAFE_XML_DECLARATION_MESSAGE)),
            Event::Decl(decl) => {
                if let Some(enc_res) = decl.encoding() {
                    let enc = enc_res.map_err(|_| parse_err("Invalid XML encoding declaration."))?;
                    validate_declared_encoding(enc.as_ref(), decoded_as)?;
                }
            }
            Event::Comment(_) | Event::PI(_) => continue,
            other => return Ok(other),
        }
    }
}

fn resolve_and_validate_rel_target(raw_target: &str) -> Result<Option<String>, DocxError> {
    let trimmed = raw_target.trim();
    if trimmed.contains("://")
        || trimmed
            .to_ascii_lowercase()
            .starts_with("mailto:")
    {
        return Ok(None);
    }
    if trimmed.contains('\0') {
        return Err(invalid_archive(
            "This document contains an invalid internal link path.",
        ));
    }
    if trimmed.contains('\\') {
        return Err(invalid_archive(
            "This document contains an unsafe backslash reference path.",
        ));
    }
    if trimmed.starts_with('/') || starts_with_windows_drive(trimmed) {
        return Err(invalid_archive(
            "This document contains an unsafe absolute reference path.",
        ));
    }
    let mut parts = Vec::new();
    for seg in trimmed.split('/') {
        if seg == ".." {
            return Err(invalid_archive(
                "This document contains an unsafe path traversal reference.",
            ));
        }
        if !seg.is_empty() && seg != "." {
            parts.push(seg);
        }
    }
    if parts.is_empty() {
        return Ok(None);
    }
    let clean = parts.join("/");
    if clean.to_ascii_lowercase().starts_with("word/") {
        Ok(Some(clean))
    } else {
        Ok(Some(format!("word/{clean}")))
    }
}

fn parse_relationships(
    xml_bytes: &[u8],
    max_xml_bytes: usize,
    cancel_flag: Option<&DocxCancelFlag>,
) -> Result<HashMap<String, String>, DocxError> {
    let (xml, enc) = match decode_xml_bytes_to_utf8(xml_bytes, max_xml_bytes) {
        Ok(v) => v,
        Err(e @ DocxError::UnsafeXml { .. }) | Err(e @ DocxError::LimitExceeded { .. }) => {
            return Err(e);
        }
        Err(_) => return Ok(HashMap::new()),
    };

    let mut reader = new_safe_reader(&xml);
    let mut counter = 0u64;
    let mut result = HashMap::new();

    loop {
        let ev = match next_safe_event(&mut reader, enc, &mut counter, cancel_flag) {
            Ok(ev) => ev,
            Err(e @ DocxError::Cancelled) | Err(e @ DocxError::UnsafeXml { .. }) => return Err(e),
            Err(e @ DocxError::InvalidArchive { .. }) => return Err(e),
            Err(_) => return Ok(HashMap::new()),
        };
        match ev {
            Event::Eof => break,
            Event::Start(ref s) if local_name(s.name().as_ref()) == b"Relationship" => {
                let id = attr_value(s, "Id")?;
                let target = attr_value(s, "Target")?;
                let mode = attr_value(s, "TargetMode")?;
                let is_external = mode
                    .as_deref()
                    .map(|m| m.eq_ignore_ascii_case("External"))
                    .unwrap_or(false);
                if let (Some(id), Some(target)) = (id, target) {
                    if !id.trim().is_empty() && !target.trim().is_empty() && !is_external {
                        if let Some(resolved) = resolve_and_validate_rel_target(&target)? {
                            result.insert(id, resolved);
                        }
                    }
                }
            }
            _ => {}
        }
    }
    Ok(result)
}

fn parse_toggle_val(raw: Option<&str>) -> bool {
    match raw {
        None => true,
        Some(v) => !v.eq_ignore_ascii_case("false") && v != "0",
    }
}

fn parse_alignment(raw: Option<&str>) -> NativeDocxAlignment {
    match raw.map(|s| s.to_ascii_lowercase()).as_deref() {
        Some("center") => NativeDocxAlignment::Center,
        Some("right") | Some("end") => NativeDocxAlignment::Right,
        Some("both") | Some("distribute") | Some("justify") => NativeDocxAlignment::Justify,
        _ => NativeDocxAlignment::Left,
    }
}

fn parse_hex_color(raw: Option<&str>) -> Option<i32> {
    let raw = raw?.trim();
    if raw.is_empty() || raw.eq_ignore_ascii_case("auto") {
        return None;
    }
    let clean = raw.strip_prefix('#').unwrap_or(raw).trim();
    if clean.len() != 6 || !clean.bytes().all(|b| b.is_ascii_hexdigit()) {
        return None;
    }
    let rgb = u32::from_str_radix(clean, 16).ok()?;
    Some((0xFF00_0000u32 | rgb) as i32)
}

fn classify_style(style_id: Option<&str>, style_name: Option<&str>) -> (Option<i32>, bool, bool) {
    for raw in [style_id, style_name].into_iter().flatten() {
        let compact: String = raw
            .chars()
            .filter(|&c| c != ' ')
            .flat_map(|c| c.to_lowercase())
            .collect();
        if compact == "title" {
            return (None, true, false);
        }
        if compact == "subtitle" {
            return (None, false, true);
        }
        if let Some(rest) = compact.strip_prefix("heading") {
            if let Ok(level) = rest.parse::<i32>() {
                if (1..=6).contains(&level) {
                    return (Some(level), false, false);
                }
            }
        }
    }
    (None, false, false)
}

fn parse_styles(
    xml_bytes: &[u8],
    max_xml_bytes: usize,
    cancel_flag: Option<&DocxCancelFlag>,
) -> Result<HashMap<String, StyleDefinition>, DocxError> {
    let (xml, enc) = match decode_xml_bytes_to_utf8(xml_bytes, max_xml_bytes) {
        Ok(v) => v,
        Err(e @ DocxError::UnsafeXml { .. }) | Err(e @ DocxError::LimitExceeded { .. }) => {
            return Err(e);
        }
        Err(_) => return Ok(HashMap::new()),
    };

    let mut reader = new_safe_reader(&xml);
    let mut counter = 0u64;
    let mut styles = HashMap::new();

    let mut current_id: Option<String> = None;
    let mut style_name: Option<String> = None;
    let mut based_on: Option<String> = None;
    let mut bold: Option<bool> = None;
    let mut italic: Option<bool> = None;
    let mut font_size_pt: Option<f32> = None;
    let mut color_argb: Option<i32> = None;
    let mut alignment: Option<NativeDocxAlignment> = None;
    let mut in_style = false;
    let mut in_p_pr = false;
    let mut in_r_pr = false;

    loop {
        let ev = match next_safe_event(&mut reader, enc, &mut counter, cancel_flag) {
            Ok(ev) => ev,
            Err(e @ DocxError::Cancelled) | Err(e @ DocxError::UnsafeXml { .. }) => return Err(e),
            Err(_) => return Ok(HashMap::new()),
        };
        match ev {
            Event::Eof => break,
            Event::Start(ref s) => match local_name(s.name().as_ref()) {
                b"style" => {
                    let s_type = attr_value(s, "type")?;
                    let is_paragraph = s_type
                        .as_deref()
                        .map(|t| t.eq_ignore_ascii_case("paragraph"))
                        .unwrap_or(true);
                    if is_paragraph {
                        in_style = true;
                        current_id = attr_value(s, "styleId")?;
                        style_name = None;
                        based_on = None;
                        bold = None;
                        italic = None;
                        font_size_pt = None;
                        color_argb = None;
                        alignment = None;
                    }
                }
                b"name" if in_style && !in_p_pr && !in_r_pr => {
                    style_name = attr_value(s, "val")?;
                }
                b"basedOn" if in_style && !in_p_pr && !in_r_pr => {
                    based_on = attr_value(s, "val")?;
                }
                b"pPr" if in_style => in_p_pr = true,
                b"rPr" if in_style => in_r_pr = true,
                b"jc" if in_style && in_p_pr => {
                    let v = attr_value(s, "val")?;
                    alignment = Some(parse_alignment(v.as_deref()));
                }
                b"b" if in_style && in_r_pr => {
                    let v = attr_value(s, "val")?;
                    bold = Some(parse_toggle_val(v.as_deref()));
                }
                b"i" if in_style && in_r_pr => {
                    let v = attr_value(s, "val")?;
                    italic = Some(parse_toggle_val(v.as_deref()));
                }
                b"sz" if in_style && in_r_pr => {
                    if let Some(v) = attr_value(s, "val")? {
                        font_size_pt = v.parse::<f32>().ok().filter(|n| n.is_finite()).map(|n| n / 2.0);
                    }
                }
                b"color" if in_style && in_r_pr => {
                    let v = attr_value(s, "val")?;
                    color_argb = parse_hex_color(v.as_deref());
                }
                _ => {}
            },
            Event::End(ref e) => match local_name(e.name().as_ref()) {
                b"pPr" => in_p_pr = false,
                b"rPr" => in_r_pr = false,
                b"style" => {
                    if in_style {
                        if let Some(id) = current_id.take() {
                            if !id.trim().is_empty() {
                                let (heading_level, is_title, is_subtitle) =
                                    classify_style(Some(&id), style_name.as_deref());
                                styles.insert(
                                    id,
                                    StyleDefinition {
                                        based_on: based_on.take(),
                                        heading_level,
                                        is_title,
                                        is_subtitle,
                                        bold,
                                        italic,
                                        font_size_pt,
                                        color_argb,
                                        alignment,
                                    },
                                );
                            }
                        }
                    }
                    in_style = false;
                    in_p_pr = false;
                    in_r_pr = false;
                    current_id = None;
                }
                _ => {}
            },
            _ => {}
        }
    }
    Ok(styles)
}

fn parse_numbering(
    xml_bytes: &[u8],
    max_xml_bytes: usize,
    cancel_flag: Option<&DocxCancelFlag>,
) -> Result<HashMap<String, bool>, DocxError> {
    let (xml, enc) = match decode_xml_bytes_to_utf8(xml_bytes, max_xml_bytes) {
        Ok(v) => v,
        Err(e @ DocxError::UnsafeXml { .. }) | Err(e @ DocxError::LimitExceeded { .. }) => {
            return Err(e);
        }
        Err(_) => return Ok(HashMap::new()),
    };

    let mut reader = new_safe_reader(&xml);
    let mut counter = 0u64;
    let mut abstract_is_ordered = HashMap::new();
    let mut num_to_abstract = HashMap::new();

    let mut current_abstract_id: Option<String> = None;
    let mut current_num_id: Option<String> = None;
    let mut current_level: Option<String> = None;

    loop {
        let ev = match next_safe_event(&mut reader, enc, &mut counter, cancel_flag) {
            Ok(ev) => ev,
            Err(e @ DocxError::Cancelled) | Err(e @ DocxError::UnsafeXml { .. }) => return Err(e),
            Err(_) => return Ok(HashMap::new()),
        };
        match ev {
            Event::Eof => break,
            Event::Start(ref s) => match local_name(s.name().as_ref()) {
                b"abstractNum" => current_abstract_id = attr_value(s, "abstractNumId")?,
                b"lvl" if current_abstract_id.is_some() => {
                    current_level = attr_value(s, "ilvl")?;
                }
                b"numFmt" => {
                    if let Some(ref abs_id) = current_abstract_id {
                        if current_level.is_none() || current_level.as_deref() == Some("0") {
                            let fmt = attr_value(s, "val")?.map(|v| v.to_ascii_lowercase());
                            let is_ordered = matches!(
                                fmt.as_deref(),
                                Some(v) if v != "bullet" && v != "none"
                            );
                            abstract_is_ordered.insert(abs_id.clone(), is_ordered);
                        }
                    }
                }
                b"num" => current_num_id = attr_value(s, "numId")?,
                b"abstractNumId" => {
                    if let Some(ref num_id) = current_num_id {
                        if let Some(ref_id) = attr_value(s, "val")? {
                            if !ref_id.trim().is_empty() {
                                num_to_abstract.insert(num_id.clone(), ref_id);
                            }
                        }
                    }
                }
                _ => {}
            },
            Event::End(ref e) => match local_name(e.name().as_ref()) {
                b"lvl" => current_level = None,
                b"abstractNum" => current_abstract_id = None,
                b"num" => current_num_id = None,
                _ => {}
            },
            _ => {}
        }
    }

    let mut resolved = HashMap::new();
    for (num_id, abs_id) in num_to_abstract {
        let ordered = abstract_is_ordered.get(&abs_id).copied().unwrap_or(false);
        resolved.insert(num_id, ordered);
    }
    Ok(resolved)
}

fn resolve_style_chain(
    style_id: Option<&str>,
    styles_map: &HashMap<String, StyleDefinition>,
) -> Option<StyleDefinition> {
    let id = style_id?.trim();
    if id.is_empty() {
        return None;
    }
    let current = styles_map.get(id)?;
    let mut heading_level = current.heading_level;
    let mut is_title = current.is_title;
    let mut is_subtitle = current.is_subtitle;
    let mut bold = current.bold;
    let mut italic = current.italic;
    let mut font_size_pt = current.font_size_pt;
    let mut color_argb = current.color_argb;
    let mut alignment = current.alignment;

    let mut visited = HashSet::new();
    let mut next_id = current.based_on.clone();
    while let Some(ref nid) = next_id {
        if nid.trim().is_empty() || !visited.insert(nid.clone()) {
            break;
        }
        let parent = match styles_map.get(nid) {
            Some(p) => p,
            None => break,
        };
        if heading_level.is_none() {
            heading_level = parent.heading_level;
        }
        if !is_title {
            is_title = parent.is_title;
        }
        if !is_subtitle {
            is_subtitle = parent.is_subtitle;
        }
        if bold.is_none() {
            bold = parent.bold;
        }
        if italic.is_none() {
            italic = parent.italic;
        }
        if font_size_pt.is_none() {
            font_size_pt = parent.font_size_pt;
        }
        if color_argb.is_none() {
            color_argb = parent.color_argb;
        }
        if alignment.is_none() {
            alignment = parent.alignment;
        }
        next_id = parent.based_on.clone();
    }

    Some(StyleDefinition {
        based_on: current.based_on.clone(),
        heading_level,
        is_title,
        is_subtitle,
        bold,
        italic,
        font_size_pt,
        color_argb,
        alignment,
    })
}

struct BodyContext<'a> {
    rels_map: &'a HashMap<String, String>,
    styles_map: &'a HashMap<String, StyleDefinition>,
    numbering_map: &'a HashMap<String, bool>,
    media_exact: &'a HashMap<String, ExtractedMedia>,
    media_lower: &'a HashMap<String, PathBuf>,
    list_counters: HashMap<String, i32>,
    event_counter: u64,
    depth: usize,
    decoded_as: DecodedEncoding,
    cancel_flag: Option<&'a DocxCancelFlag>,
}

impl<'a> BodyContext<'a> {
    fn resolve_extracted_path(&self, media_path: &str) -> Option<String> {
        self.media_exact
            .get(media_path)
            .map(|m| m.path.clone())
            .or_else(|| self.media_lower.get(&media_path.to_ascii_lowercase()).cloned())
            .map(|p| p.to_string_lossy().into_owned())
    }
}

fn parse_document_body(
    xml_bytes: &[u8],
    max_xml_bytes: usize,
    rels_map: &HashMap<String, String>,
    styles_map: &HashMap<String, StyleDefinition>,
    numbering_map: &HashMap<String, bool>,
    media_exact: &HashMap<String, ExtractedMedia>,
    media_lower: &HashMap<String, PathBuf>,
    cancel_flag: Option<&DocxCancelFlag>,
) -> Result<(Vec<NativeDocxBlock>, HashSet<PathBuf>), DocxError> {
    let (xml, enc) = decode_xml_bytes_to_utf8(xml_bytes, max_xml_bytes)?;
    let mut reader = new_safe_reader(&xml);
    let mut ctx = BodyContext {
        rels_map,
        styles_map,
        numbering_map,
        media_exact,
        media_lower,
        list_counters: HashMap::new(),
        event_counter: 0,
        depth: 0,
        decoded_as: enc,
        cancel_flag,
    };

    let mut blocks = Vec::new();
    let mut referenced_paths = HashSet::new();

    loop {
        let ev = next_safe_event(&mut reader, ctx.decoded_as, &mut ctx.event_counter, ctx.cancel_flag)?;
        match ev {
            Event::Eof => break,
            Event::Start(ref s) => {
                ctx.depth = ctx.depth.saturating_add(1);
                let cur_depth = ctx.depth;
                match local_name(s.name().as_ref()) {
                    b"p" => parse_paragraph_element(
                        &mut reader,
                        &mut ctx,
                        cur_depth,
                        &mut blocks,
                        &mut referenced_paths,
                    )?,
                    b"tbl" => {
                        let rows = parse_table_element(&mut reader, &mut ctx, cur_depth)?;
                        if !rows.is_empty() {
                            blocks.push(NativeDocxBlock::Table { rows });
                        }
                    }
                    _ => {}
                }
            }
            Event::End(_) => {
                ctx.depth = ctx.depth.saturating_sub(1);
            }
            _ => {}
        }
    }
    Ok((blocks, referenced_paths))
}

fn flush_paragraph(
    runs: &mut Vec<NativeDocxInlineRun>,
    paragraph_char_count: &mut usize,
    style_id: Option<&str>,
    alignment: Option<NativeDocxAlignment>,
    num_id: Option<&str>,
    num_level: i32,
    spacing_before_pt: Option<f32>,
    spacing_after_pt: Option<f32>,
    include_list_info: bool,
    ctx: &mut BodyContext<'_>,
    out_blocks: &mut Vec<NativeDocxBlock>,
) {
    let resolved_style = resolve_style_chain(style_id, ctx.styles_map);
    let fallback_cls = style_id.map(|id| classify_style(Some(id), None));
    let heading_level = resolved_style
        .as_ref()
        .and_then(|s| s.heading_level)
        .or_else(|| fallback_cls.and_then(|c| c.0));
    let is_title = resolved_style.as_ref().is_some_and(|s| s.is_title)
        || fallback_cls.is_some_and(|c| c.1);
    let is_subtitle = resolved_style.as_ref().is_some_and(|s| s.is_subtitle)
        || fallback_cls.is_some_and(|c| c.2);

    let list_info = if include_list_info {
        if let Some(nid) = num_id.filter(|n| !n.trim().is_empty()) {
            let is_ordered = ctx.numbering_map.get(nid).copied().unwrap_or(false);
            let key = format!("{nid}:{num_level}");
            let next_ord = ctx.list_counters.get(&key).copied().unwrap_or(0).saturating_add(1);
            ctx.list_counters.insert(key, next_ord);
            Some(NativeDocxListInfo {
                is_ordered,
                ordinal: next_ord,
                level: num_level,
            })
        } else {
            None
        }
    } else {
        None
    };

    if !runs.is_empty() || list_info.is_some() {
        let style_bold = resolved_style.as_ref().and_then(|s| s.bold).unwrap_or(false);
        let style_italic = resolved_style.as_ref().and_then(|s| s.italic).unwrap_or(false);
        let style_size = resolved_style.as_ref().and_then(|s| s.font_size_pt);
        let style_color = resolved_style.as_ref().and_then(|s| s.color_argb);
        let final_runs = runs
            .drain(..)
            .map(|r| NativeDocxInlineRun {
                text: r.text,
                bold: r.bold || style_bold,
                italic: r.italic || style_italic,
                underline: r.underline,
                strikethrough: r.strikethrough,
                font_size_sp: r.font_size_sp.or(style_size),
                color_argb: r.color_argb.or(style_color),
            })
            .collect();

        out_blocks.push(NativeDocxBlock::Paragraph {
            data: NativeDocxParagraph {
                runs: final_runs,
                heading_level,
                is_title,
                is_subtitle,
                alignment: alignment
                    .or_else(|| resolved_style.as_ref().and_then(|s| s.alignment))
                    .unwrap_or(NativeDocxAlignment::Left),
                list_info,
                spacing_before_pt,
                spacing_after_pt,
            },
        });
        *paragraph_char_count = 0;
    }
}

fn append_bounded_text(
    raw_text: &str,
    current_run_style: &RunStyle,
    runs: &mut Vec<NativeDocxInlineRun>,
    paragraph_char_count: &mut usize,
    pending_page_break_before_flush: &mut bool,
    style_id: Option<&str>,
    alignment: Option<NativeDocxAlignment>,
    num_id: Option<&str>,
    num_level: i32,
    spacing_before_pt: Option<f32>,
    spacing_after_pt: Option<f32>,
    ctx: &mut BodyContext<'_>,
    out_blocks: &mut Vec<NativeDocxBlock>,
) {
    let mut slice_start = 0usize;
    let mut chunk_utf16 = 0usize;
    let mut iter = raw_text.char_indices().peekable();

    while let Some((byte_idx, ch)) = iter.next() {
        let ch_utf16 = ch.len_utf16();
        let remaining = MAX_PARAGRAPH_CHARS.saturating_sub(*paragraph_char_count);

        if chunk_utf16.saturating_add(ch_utf16) > remaining {
            if chunk_utf16 > 0 {
                if let Some(piece) = raw_text.get(slice_start..byte_idx) {
                    runs.push(current_run_style.to_run(piece.to_owned()));
                    *paragraph_char_count = paragraph_char_count.saturating_add(chunk_utf16);
                }
                slice_start = byte_idx;
                chunk_utf16 = 0;
            }
            let include_list = !*pending_page_break_before_flush;
            flush_paragraph(
                runs,
                paragraph_char_count,
                style_id,
                alignment,
                num_id,
                num_level,
                spacing_before_pt,
                spacing_after_pt,
                include_list,
                ctx,
                out_blocks,
            );
            *pending_page_break_before_flush = true;
        }

        chunk_utf16 = chunk_utf16.saturating_add(ch_utf16);

        let next_pos = iter.peek().map(|&(i, _)| i).unwrap_or(raw_text.len());
        if paragraph_char_count.saturating_add(chunk_utf16) >= MAX_PARAGRAPH_CHARS && next_pos < raw_text.len() {
            if let Some(piece) = raw_text.get(slice_start..next_pos) {
                runs.push(current_run_style.to_run(piece.to_owned()));
                *paragraph_char_count = paragraph_char_count.saturating_add(chunk_utf16);
            }
            slice_start = next_pos;
            chunk_utf16 = 0;
            let include_list = !*pending_page_break_before_flush;
            flush_paragraph(
                runs,
                paragraph_char_count,
                style_id,
                alignment,
                num_id,
                num_level,
                spacing_before_pt,
                spacing_after_pt,
                include_list,
                ctx,
                out_blocks,
            );
            *pending_page_break_before_flush = true;
        }
    }

    if slice_start < raw_text.len() && chunk_utf16 > 0 {
        if let Some(piece) = raw_text.get(slice_start..) {
            runs.push(current_run_style.to_run(piece.to_owned()));
            *paragraph_char_count = paragraph_char_count.saturating_add(chunk_utf16);
        }
    }
}

fn parse_paragraph_element(
    reader: &mut Reader<&[u8]>,
    ctx: &mut BodyContext<'_>,
    start_depth: usize,
    out_blocks: &mut Vec<NativeDocxBlock>,
    referenced_media_paths: &mut HashSet<PathBuf>,
) -> Result<(), DocxError> {
    let mut runs: Vec<NativeDocxInlineRun> = Vec::new();
    let mut pending_images: Vec<NativeDocxBlock> = Vec::new();
    let mut style_id: Option<String> = None;
    let mut alignment: Option<NativeDocxAlignment> = None;
    let mut num_id: Option<String> = None;
    let mut num_level: i32 = 0;
    let mut spacing_before_pt: Option<f32> = None;
    let mut spacing_after_pt: Option<f32> = None;
    let mut paragraph_char_count: usize = 0;

    let mut in_p_pr = false;
    let mut in_num_pr = false;
    let mut in_run = false;
    let mut in_run_pr = false;
    let mut in_text = false;
    let mut in_drawing = false;
    let mut in_fallback = false;
    let mut current_run_style = RunStyle::default();
    let mut current_image_width_pt: Option<f32> = None;
    let mut current_image_height_pt: Option<f32> = None;
    let mut current_image_alt: Option<String> = None;
    let mut current_image_rel_id: Option<String> = None;
    let mut pending_page_break_before_flush = false;

    loop {
        let ev = next_safe_event(reader, ctx.decoded_as, &mut ctx.event_counter, ctx.cancel_flag)?;
        match ev {
            Event::Eof => break,
            Event::Start(ref s) => {
                ctx.depth = ctx.depth.saturating_add(1);
                let qname = s.name();
                let tag = local_name(qname.as_ref());
                if tag == b"Fallback" {
                    in_fallback = true;
                    continue;
                }
                if in_fallback {
                    continue;
                }

                match tag {
                    b"pPr" if !in_run => in_p_pr = true,
                    b"pStyle" if in_p_pr => {
                        style_id = attr_value(s, "val")?;
                    }
                    b"jc" if in_p_pr => {
                        let v = attr_value(s, "val")?;
                        alignment = Some(parse_alignment(v.as_deref()));
                    }
                    b"spacing" if in_p_pr => {
                        spacing_before_pt = attr_value(s, "before")?
                            .and_then(|v| v.parse::<f32>().ok())
                            .filter(|v| v.is_finite())
                            .map(|v| (v / 20.0).clamp(0.0, MAX_SPACING_PT));
                        spacing_after_pt = attr_value(s, "after")?
                            .and_then(|v| v.parse::<f32>().ok())
                            .filter(|v| v.is_finite())
                            .map(|v| (v / 20.0).clamp(0.0, MAX_SPACING_PT));
                    }
                    b"numPr" if in_p_pr => in_num_pr = true,
                    b"ilvl" if in_num_pr => {
                        num_level = attr_value(s, "val")?
                            .and_then(|v| v.parse::<i32>().ok())
                            .unwrap_or(0)
                            .clamp(0, 6);
                    }
                    b"numId" if in_num_pr => {
                        if let Some(v) = attr_value(s, "val")? {
                            if v != "0" {
                                num_id = Some(v);
                            }
                        }
                    }
                    b"r" if !in_p_pr => {
                        in_run = true;
                        current_run_style = RunStyle::default();
                    }
                    b"rPr" if in_run => in_run_pr = true,
                    b"b" if in_run_pr => {
                        let v = attr_value(s, "val")?;
                        current_run_style.bold = parse_toggle_val(v.as_deref());
                    }
                    b"i" if in_run_pr => {
                        let v = attr_value(s, "val")?;
                        current_run_style.italic = parse_toggle_val(v.as_deref());
                    }
                    b"u" if in_run_pr => {
                        let v = attr_value(s, "val")?;
                        current_run_style.underline = !v
                            .as_deref()
                            .map(|u| u.eq_ignore_ascii_case("none"))
                            .unwrap_or(false);
                    }
                    b"strike" | b"dstrike" if in_run_pr => {
                        let v = attr_value(s, "val")?;
                        current_run_style.strikethrough = parse_toggle_val(v.as_deref());
                    }
                    b"sz" if in_run_pr => {
                        if let Some(pt) = attr_value(s, "val")?
                            .and_then(|v| v.parse::<f32>().ok())
                            .filter(|v| v.is_finite())
                            .map(|v| v / 2.0)
                        {
                            if pt > 0.0 {
                                current_run_style.font_size_sp = Some(pt);
                            }
                        }
                    }
                    b"color" if in_run_pr => {
                        let v = attr_value(s, "val")?;
                        if let Some(c) = parse_hex_color(v.as_deref()) {
                            current_run_style.color_argb = Some(c);
                        }
                    }
                    b"t" if in_run && !in_run_pr && !in_drawing => in_text = true,
                    b"tab" if in_run && !in_run_pr && !in_drawing => {
                        runs.push(current_run_style.to_run("\t".to_owned()));
                    }
                    b"br" if in_run && !in_run_pr && !in_drawing => {
                        let br_type = attr_value(s, "type")?;
                        if br_type
                            .as_deref()
                            .map(|t| t.eq_ignore_ascii_case("page"))
                            .unwrap_or(false)
                        {
                            if !runs.is_empty() {
                                flush_paragraph(
                                    &mut runs,
                                    &mut paragraph_char_count,
                                    style_id.as_deref(),
                                    alignment,
                                    num_id.as_deref(),
                                    num_level,
                                    spacing_before_pt,
                                    spacing_after_pt,
                                    !pending_page_break_before_flush,
                                    ctx,
                                    out_blocks,
                                );
                            }
                            out_blocks.push(NativeDocxBlock::PageBreak);
                            pending_page_break_before_flush = true;
                        } else {
                            runs.push(current_run_style.to_run("\n".to_owned()));
                        }
                    }
                    b"lastRenderedPageBreak" if !in_p_pr && !in_drawing => {
                        if !runs.is_empty() {
                            flush_paragraph(
                                &mut runs,
                                &mut paragraph_char_count,
                                style_id.as_deref(),
                                alignment,
                                num_id.as_deref(),
                                num_level,
                                spacing_before_pt,
                                spacing_after_pt,
                                !pending_page_break_before_flush,
                                ctx,
                                out_blocks,
                            );
                        }
                        out_blocks.push(NativeDocxBlock::PageBreak);
                        pending_page_break_before_flush = true;
                    }
                    b"drawing" if in_run => {
                        in_drawing = true;
                        current_image_width_pt = None;
                        current_image_height_pt = None;
                        current_image_alt = None;
                        current_image_rel_id = None;
                    }
                    b"extent" if in_drawing => {
                        if let Some(cx) = attr_value(s, "cx")?.and_then(|v| v.parse::<f64>().ok()) {
                            if cx.is_finite() && cx > 0.0 {
                                current_image_width_pt =
                                    Some((cx.min(MAX_IMAGE_EMU) / EMU_PER_POINT) as f32);
                            }
                        }
                        if let Some(cy) = attr_value(s, "cy")?.and_then(|v| v.parse::<f64>().ok()) {
                            if cy.is_finite() && cy > 0.0 {
                                current_image_height_pt =
                                    Some((cy.min(MAX_IMAGE_EMU) / EMU_PER_POINT) as f32);
                            }
                        }
                    }
                    b"docPr" if in_drawing => {
                        let descr = attr_value(s, "descr")?;
                        current_image_alt = descr.or(attr_value(s, "name")?);
                    }
                    b"blip" if in_drawing => {
                        if let Some(embed_id) = attr_value(s, "embed")? {
                            if !embed_id.trim().is_empty() {
                                current_image_rel_id = Some(embed_id);
                            }
                        }
                    }
                    b"imagedata" if in_run && !in_drawing => {
                        if let Some(rel_id) = attr_value(s, "id")? {
                            if let Some(media_path) = ctx.rels_map.get(&rel_id) {
                                let extracted = ctx.resolve_extracted_path(media_path);
                                if let Some(ref ep) = extracted {
                                    referenced_media_paths.insert(PathBuf::from(ep));
                                }
                                pending_images.push(NativeDocxBlock::Image {
                                    media_path: media_path.clone(),
                                    extracted_path: extracted,
                                    alt_text: None,
                                    width_pt: None,
                                    height_pt: None,
                                });
                            }
                        }
                    }
                    _ => {}
                }
            }
            Event::Text(t) if in_text && !in_fallback => {
                let txt = t.xml10_content();
                if !txt.is_empty() {
                    append_bounded_text(
                        txt.as_ref(),
                        &current_run_style,
                        &mut runs,
                        &mut paragraph_char_count,
                        &mut pending_page_break_before_flush,
                        style_id.as_deref(),
                        alignment,
                        num_id.as_deref(),
                        num_level,
                        spacing_before_pt,
                        spacing_after_pt,
                        ctx,
                        out_blocks,
                    );
                }
            }
            Event::CData(c) if in_text && !in_fallback => {
                let txt = c.xml10_content();
                if !txt.is_empty() {
                    append_bounded_text(
                        txt.as_ref(),
                        &current_run_style,
                        &mut runs,
                        &mut paragraph_char_count,
                        &mut pending_page_break_before_flush,
                        style_id.as_deref(),
                        alignment,
                        num_id.as_deref(),
                        num_level,
                        spacing_before_pt,
                        spacing_after_pt,
                        ctx,
                        out_blocks,
                    );
                }
            }
            Event::GeneralRef(ref_ev) => {
                // Always validate entity references even outside <w:t> to fail closed on custom entities.
                let resolved = resolve_general_ref(&ref_ev)?;
                if in_text && !in_fallback && !resolved.is_empty() {
                    append_bounded_text(
                        &resolved,
                        &current_run_style,
                        &mut runs,
                        &mut paragraph_char_count,
                        &mut pending_page_break_before_flush,
                        style_id.as_deref(),
                        alignment,
                        num_id.as_deref(),
                        num_level,
                        spacing_before_pt,
                        spacing_after_pt,
                        ctx,
                        out_blocks,
                    );
                }
            }
            Event::End(ref e) => {
                let end_depth = ctx.depth;
                ctx.depth = ctx.depth.saturating_sub(1);
                let qname = e.name();
                let tag = local_name(qname.as_ref());
                if tag == b"Fallback" {
                    in_fallback = false;
                    continue;
                }
                if in_fallback {
                    continue;
                }

                match tag {
                    b"t" => in_text = false,
                    b"rPr" => in_run_pr = false,
                    b"numPr" => in_num_pr = false,
                    b"pPr" => in_p_pr = false,
                    b"drawing" => {
                        if let Some(rel_id) = current_image_rel_id.take() {
                            if let Some(media_path) = ctx.rels_map.get(&rel_id) {
                                let extracted = ctx.resolve_extracted_path(media_path);
                                if let Some(ref ep) = extracted {
                                    referenced_media_paths.insert(PathBuf::from(ep));
                                }
                                pending_images.push(NativeDocxBlock::Image {
                                    media_path: media_path.clone(),
                                    extracted_path: extracted,
                                    alt_text: current_image_alt.take(),
                                    width_pt: current_image_width_pt.take(),
                                    height_pt: current_image_height_pt.take(),
                                });
                            }
                        }
                        in_drawing = false;
                    }
                    b"r" => in_run = false,
                    b"p" if end_depth == start_depth => {
                        flush_paragraph(
                            &mut runs,
                            &mut paragraph_char_count,
                            style_id.as_deref(),
                            alignment,
                            num_id.as_deref(),
                            num_level,
                            spacing_before_pt,
                            spacing_after_pt,
                            !pending_page_break_before_flush,
                            ctx,
                            out_blocks,
                        );
                        if !pending_images.is_empty() {
                            out_blocks.append(&mut pending_images);
                        }
                        return Ok(());
                    }
                    _ => {}
                }
            }
            _ => {}
        }
    }
    Ok(())
}

fn parse_table_element(
    reader: &mut Reader<&[u8]>,
    ctx: &mut BodyContext<'_>,
    start_depth: usize,
) -> Result<Vec<NativeDocxTableRow>, DocxError> {
    let mut rows = Vec::new();
    loop {
        let ev = next_safe_event(reader, ctx.decoded_as, &mut ctx.event_counter, ctx.cancel_flag)?;
        match ev {
            Event::Eof => break,
            Event::Start(ref s) => {
                ctx.depth = ctx.depth.saturating_add(1);
                let cur_depth = ctx.depth;
                if local_name(s.name().as_ref()) == b"tr" {
                    let cells = parse_table_row_element(reader, ctx, cur_depth)?;
                    if !cells.is_empty() {
                        rows.push(NativeDocxTableRow { cells });
                    }
                }
            }
            Event::End(ref e) => {
                let end_depth = ctx.depth;
                ctx.depth = ctx.depth.saturating_sub(1);
                if local_name(e.name().as_ref()) == b"tbl" && end_depth == start_depth {
                    break;
                }
            }
            _ => {}
        }
    }
    Ok(rows)
}

fn parse_table_row_element(
    reader: &mut Reader<&[u8]>,
    ctx: &mut BodyContext<'_>,
    start_depth: usize,
) -> Result<Vec<NativeDocxTableCell>, DocxError> {
    let mut cells = Vec::new();
    loop {
        let ev = next_safe_event(reader, ctx.decoded_as, &mut ctx.event_counter, ctx.cancel_flag)?;
        match ev {
            Event::Eof => break,
            Event::Start(ref s) => {
                ctx.depth = ctx.depth.saturating_add(1);
                let cur_depth = ctx.depth;
                if local_name(s.name().as_ref()) == b"tc" {
                    let cell = parse_table_cell_element(reader, ctx, cur_depth)?;
                    cells.push(cell);
                }
            }
            Event::End(ref e) => {
                let end_depth = ctx.depth;
                ctx.depth = ctx.depth.saturating_sub(1);
                if local_name(e.name().as_ref()) == b"tr" && end_depth == start_depth {
                    break;
                }
            }
            _ => {}
        }
    }
    Ok(cells)
}

fn parse_table_cell_element(
    reader: &mut Reader<&[u8]>,
    ctx: &mut BodyContext<'_>,
    start_depth: usize,
) -> Result<NativeDocxTableCell, DocxError> {
    let mut cell_blocks = Vec::new();
    let mut ignored_refs = HashSet::new();
    let mut grid_span: i32 = 1;

    loop {
        let ev = next_safe_event(reader, ctx.decoded_as, &mut ctx.event_counter, ctx.cancel_flag)?;
        match ev {
            Event::Eof => break,
            Event::Start(ref s) => {
                ctx.depth = ctx.depth.saturating_add(1);
                let cur_depth = ctx.depth;
                match local_name(s.name().as_ref()) {
                    b"gridSpan" => {
                        grid_span = attr_value(s, "val")?
                            .and_then(|v| v.parse::<i32>().ok())
                            .unwrap_or(1)
                            .clamp(1, 32);
                    }
                    b"p" => parse_paragraph_element(
                        reader,
                        ctx,
                        cur_depth,
                        &mut cell_blocks,
                        &mut ignored_refs,
                    )?,
                    _ => {}
                }
            }
            Event::End(ref e) => {
                let end_depth = ctx.depth;
                ctx.depth = ctx.depth.saturating_sub(1);
                if local_name(e.name().as_ref()) == b"tc" && end_depth == start_depth {
                    break;
                }
            }
            _ => {}
        }
    }

    let paragraphs = cell_blocks
        .into_iter()
        .filter_map(|b| match b {
            NativeDocxBlock::Paragraph { data } => Some(data),
            _ => None,
        })
        .collect();

    Ok(NativeDocxTableCell {
        paragraphs,
        grid_span,
    })
}

#[uniffi::export]
pub fn parse_docx_file(
    docx_path: String,
    media_out_dir: String,
    limits: DocxParseLimits,
    cancel_flag: Option<Arc<DocxCancelFlag>>,
) -> Result<NativeDocxDocument, DocxError> {
    let flag_ref = cancel_flag.as_deref();
    check_cancelled(flag_ref)?;

    let mut file = File::open(&docx_path).map_err(io_err)?;
    verify_magic_bytes(&mut file)?;

    let mut archive = ZipArchive::new(file).map_err(|_| {
        invalid_archive("This file appears to be corrupted or is not a valid .docx archive.")
    })?;

    if archive.len() > usize::try_from(limits.max_entry_count).unwrap_or(usize::MAX) {
        return Err(limit_exceeded(
            "This document contains too many embedded entries and was blocked for safety.",
        ));
    }

    let media_dir = PathBuf::from(&media_out_dir);
    let mut cleanup = MediaCleanupGuard::new();

    let mut document_xml: Option<Vec<u8>> = None;
    let mut rels_xml: Option<Vec<u8>> = None;
    let mut styles_xml: Option<Vec<u8>> = None;
    let mut numbering_xml: Option<Vec<u8>> = None;
    let mut media_exact: HashMap<String, ExtractedMedia> = HashMap::new();
    let mut media_lower: HashMap<String, PathBuf> = HashMap::new();
    let mut seen_paths: HashSet<String> = HashSet::new();

    let mut total_uncompressed_bytes = 0u64;
    let mut total_media_bytes = 0u64;
    let mut media_idx = 0usize;

    for idx in 0..archive.len() {
        check_cancelled(flag_ref)?;
        let entry = archive.by_index(idx).map_err(|_| {
            invalid_archive("This file appears to be corrupted or is not a valid .docx archive.")
        })?;
        if entry.encrypted() {
            return Err(invalid_archive(ENCRYPTED_DOCX_MESSAGE));
        }
        let raw_name = entry
            .name()
            .map_err(|_| invalid_archive("This document contains an invalid archive entry name."))?
            .into_owned();
        let compressed_size = entry.compressed_size();
        let is_dir = entry.is_dir();

        let normalized_name = validate_and_normalize_zip_path(&raw_name)?;
        let lower = normalized_name.to_ascii_lowercase();
        if is_encrypted_package_entry(&lower) {
            return Err(invalid_archive(ENCRYPTED_DOCX_MESSAGE));
        }
        if is_dir {
            continue;
        }
        if !seen_paths.insert(lower.clone()) {
            return Err(invalid_archive(
                "This document contains duplicate archive entries and was blocked for safety.",
            ));
        }

        let is_xml_part = matches!(
            lower.as_str(),
            DOCUMENT_XML_PATH | DOCUMENT_RELS_PATH | STYLES_XML_PATH | NUMBERING_XML_PATH
        );

        if is_xml_part {
            let bytes = read_entry_to_vec(
                entry,
                compressed_size,
                limits.max_single_xml_bytes,
                total_uncompressed_bytes,
                &limits,
                flag_ref,
            )?;
            total_uncompressed_bytes = total_uncompressed_bytes.saturating_add(bytes.len() as u64);
            match lower.as_str() {
                DOCUMENT_XML_PATH => document_xml = Some(bytes),
                DOCUMENT_RELS_PATH => rels_xml = Some(bytes),
                STYLES_XML_PATH => styles_xml = Some(bytes),
                NUMBERING_XML_PATH => numbering_xml = Some(bytes),
                _ => {}
            }
        } else if lower.starts_with(MEDIA_PREFIX) {
            if let Some(ext) = safe_media_extension(&lower) {
                let file_name = format!("media_{media_idx}.{ext}");
                media_idx = media_idx.saturating_add(1);
                let (entry_bytes, extracted_opt) = extract_media_entry_to_file(
                    entry,
                    compressed_size,
                    total_uncompressed_bytes,
                    total_media_bytes,
                    &media_dir,
                    &file_name,
                    &limits,
                    flag_ref,
                    &mut cleanup,
                )?;
                total_uncompressed_bytes = total_uncompressed_bytes.saturating_add(entry_bytes);
                if let Some(path) = extracted_opt {
                    total_media_bytes = total_media_bytes.saturating_add(entry_bytes);
                    media_lower.insert(lower, path.clone());
                    media_exact.insert(normalized_name, ExtractedMedia { path });
                }
            } else {
                let skipped = drain_entry_bounded(
                    entry,
                    compressed_size,
                    None,
                    total_uncompressed_bytes,
                    &limits,
                    flag_ref,
                )?;
                total_uncompressed_bytes = total_uncompressed_bytes.saturating_add(skipped);
            }
        } else {
            let skipped = drain_entry_bounded(
                entry,
                compressed_size,
                None,
                total_uncompressed_bytes,
                &limits,
                flag_ref,
            )?;
            total_uncompressed_bytes = total_uncompressed_bytes.saturating_add(skipped);
        }
    }

    let doc_bytes = document_xml
        .ok_or_else(|| invalid_archive("This file does not contain readable Word document content."))?;
    let max_xml_usize = usize::try_from(limits.max_single_xml_bytes).unwrap_or(usize::MAX);

    let rels_map = match rels_xml.as_deref() {
        Some(bytes) => parse_relationships(bytes, max_xml_usize, flag_ref)?,
        None => HashMap::new(),
    };
    let styles_map = match styles_xml.as_deref() {
        Some(bytes) => parse_styles(bytes, max_xml_usize, flag_ref)?,
        None => HashMap::new(),
    };
    let numbering_map = match numbering_xml.as_deref() {
        Some(bytes) => parse_numbering(bytes, max_xml_usize, flag_ref)?,
        None => HashMap::new(),
    };

    let (blocks, referenced_paths) = parse_document_body(
        &doc_bytes,
        max_xml_usize,
        &rels_map,
        &styles_map,
        &numbering_map,
        &media_exact,
        &media_lower,
        flag_ref,
    )?;

    for path in referenced_paths {
        cleanup.retain(path);
    }
    cleanup.disarm_unreferenced();

    Ok(NativeDocxDocument { blocks })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicU64;
    use zip::write::SimpleFileOptions;
    use zip::{CompressionMethod, ZipWriter};

    static TEST_COUNTER: AtomicU64 = AtomicU64::new(0);

    fn default_limits() -> DocxParseLimits {
        DocxParseLimits {
            max_total_uncompressed_bytes: 50 * 1024 * 1024,
            max_single_xml_bytes: 10 * 1024 * 1024,
            max_single_media_bytes: 12 * 1024 * 1024,
            max_total_media_bytes: 30 * 1024 * 1024,
            max_entry_count: 500,
            max_compression_ratio: 100.0,
        }
    }

    fn write_test_zip(label: &str, entries: &[(&str, &[u8])]) -> (PathBuf, PathBuf) {
        let id = TEST_COUNTER.fetch_add(1, Ordering::Relaxed);
        let pid = std::process::id();
        let dir = std::env::temp_dir().join(format!("omnipdf_docx_test_{label}_{pid}_{id}"));
        fs::create_dir_all(&dir).unwrap();
        let zip_path = dir.join("input.docx");
        let media_dir = dir.join("media");
        {
            let file = File::create(&zip_path).unwrap();
            let mut writer = ZipWriter::new(file);
            let opts = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
            for (name, data) in entries {
                writer.start_file(*name, opts).unwrap();
                writer.write_all(data).unwrap();
            }
            writer.finish().unwrap();
        }
        (zip_path, media_dir)
    }

    #[test]
    fn rejects_utf16le_bom_doctype_and_padded_doctype_and_custom_entity() {
        // 1. UTF-16LE with BOM containing <!DOCTYPE
        let xml = "<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n<!DOCTYPE foo [<!ENTITY xxe SYSTEM \"file:///etc/passwd\">]>\n<w:document><w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>";
        let mut utf16_bytes = vec![0xFFu8, 0xFEu8];
        for unit in xml.encode_utf16() {
            utf16_bytes.extend_from_slice(&unit.to_le_bytes());
        }
        let (zip_path, media_dir) = write_test_zip("utf16_dtd", &[("word/document.xml", &utf16_bytes)]);
        let res = parse_docx_file(
            zip_path.to_string_lossy().into_owned(),
            media_dir.to_string_lossy().into_owned(),
            default_limits(),
            None,
        );
        let _ = fs::remove_dir_all(zip_path.parent().unwrap());
        assert!(matches!(res, Err(DocxError::UnsafeXml { .. })), "got {res:?}");

        // 2. >4 KB comment-padded <!DOCTYPE
        let padded = format!(
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<!-- {} -->\n<!DOCTYPE foo [<!ENTITY xxe \"boom\">]>\n<w:document><w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>",
            "x".repeat(5000)
        );
        let (zip_path, media_dir) = write_test_zip("padded_dtd", &[("word/document.xml", padded.as_bytes())]);
        let res = parse_docx_file(
            zip_path.to_string_lossy().into_owned(),
            media_dir.to_string_lossy().into_owned(),
            default_limits(),
            None,
        );
        let _ = fs::remove_dir_all(zip_path.parent().unwrap());
        assert!(matches!(res, Err(DocxError::UnsafeXml { .. })), "got {res:?}");

        // 3. Standalone custom entity &xxe; without DOCTYPE
        let custom_ent = "<w:document><w:body><w:p><w:r><w:t>&xxe;</w:t></w:r></w:p></w:body></w:document>";
        let (zip_path, media_dir) = write_test_zip("custom_ent", &[("word/document.xml", custom_ent.as_bytes())]);
        let res = parse_docx_file(
            zip_path.to_string_lossy().into_owned(),
            media_dir.to_string_lossy().into_owned(),
            default_limits(),
            None,
        );
        let _ = fs::remove_dir_all(zip_path.parent().unwrap());
        assert!(matches!(res, Err(DocxError::UnsafeXml { .. })), "got {res:?}");
    }

    #[test]
    fn preserves_literal_doctype_text_and_standard_and_numeric_entities() {
        let xml = r#"<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>
    <w:p><w:r><w:t>Example: &lt;!DOCTYPE html&gt; &amp; &quot;ok&quot; &apos;yes&apos; &#x20B9;10</w:t></w:r></w:p>
    <w:p><w:r><w:t><![CDATA[Raw <!DOCTYPE note>]]></w:t></w:r></w:p>
  </w:body>
</w:document>"#;
        let (zip_path, media_dir) = write_test_zip("literal_dtd", &[("word/document.xml", xml.as_bytes())]);
        let doc = parse_docx_file(
            zip_path.to_string_lossy().into_owned(),
            media_dir.to_string_lossy().into_owned(),
            default_limits(),
            None,
        )
        .unwrap();
        let _ = fs::remove_dir_all(zip_path.parent().unwrap());

        let text_of = |b: &NativeDocxBlock| match b {
            NativeDocxBlock::Paragraph { data } => {
                data.runs.iter().map(|r| r.text.as_str()).collect::<String>()
            }
            other => panic!("expected paragraph, got {other:?}"),
        };
        assert_eq!(text_of(&doc.blocks[0]), "Example: <!DOCTYPE html> & \"ok\" 'yes' ₹10");
        assert_eq!(text_of(&doc.blocks[1]), "Raw <!DOCTYPE note>");
    }

    #[test]
    fn clamps_infinite_emu_and_negative_spacing_and_splits_50k_paragraph() {
        let rels = r#"<?xml version="1.0" encoding="UTF-8"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="image" Target="media/img.png"/>
</Relationships>"#;
        let huge_text = "A".repeat(MAX_PARAGRAPH_CHARS + 250);
        let xml = format!(
            r#"<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
            xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing"
            xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <w:body>
    <w:p>
      <w:pPr><w:spacing w:before="-500" w:after="999999"/></w:pPr>
      <w:r>
        <w:drawing>
          <wp:inline>
            <wp:extent cx="1e309" cy="-42"/>
            <a:graphic><a:graphicData><pic:pic xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture">
              <pic:blipFill><a:blip r:embed="rId1"/></pic:blipFill>
            </pic:pic></a:graphicData></a:graphic>
          </wp:inline>
        </w:drawing>
      </w:r>
      <w:r><w:t>{huge_text}</w:t></w:r>
    </w:p>
  </w:body>
</w:document>"#
        );
        let png_bytes = [0x89u8, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A];
        let (zip_path, media_dir) = write_test_zip(
            "bounds",
            &[
                ("word/_rels/document.xml.rels", rels.as_bytes()),
                ("word/document.xml", xml.as_bytes()),
                ("word/media/img.png", &png_bytes),
            ],
        );
        let doc = parse_docx_file(
            zip_path.to_string_lossy().into_owned(),
            media_dir.to_string_lossy().into_owned(),
            default_limits(),
            None,
        )
        .unwrap();

        let paragraphs: Vec<_> = doc
            .blocks
            .iter()
            .filter_map(|b| match b {
                NativeDocxBlock::Paragraph { data } => Some(data),
                _ => None,
            })
            .collect();
        assert_eq!(paragraphs.len(), 2);
        assert_eq!(
            paragraphs[0].runs.iter().map(|r| r.text.encode_utf16().count()).sum::<usize>(),
            MAX_PARAGRAPH_CHARS
        );
        assert_eq!(
            paragraphs[1].runs.iter().map(|r| r.text.encode_utf16().count()).sum::<usize>(),
            250
        );
        assert_eq!(paragraphs[0].spacing_before_pt, Some(0.0));
        assert_eq!(paragraphs[0].spacing_after_pt, Some(MAX_SPACING_PT));

        let img = doc
            .blocks
            .iter()
            .find_map(|b| match b {
                NativeDocxBlock::Image {
                    media_path,
                    extracted_path,
                    width_pt,
                    height_pt,
                    ..
                } => Some((media_path, extracted_path, width_pt, height_pt)),
                _ => None,
            })
            .unwrap();
        assert_eq!(img.0, "word/media/img.png");
        assert!(img.2.is_none());
        assert!(img.3.is_none());
        let extracted_bytes = fs::read(img.1.as_ref().unwrap()).unwrap();
        assert_eq!(extracted_bytes, png_bytes);

        let _ = fs::remove_dir_all(zip_path.parent().unwrap());
    }

    #[test]
    fn rejects_zip_bomb_path_traversal_and_honors_cancel_flag() {
        // 1. Oversized XML limit
        let big_xml = format!("<w:document><w:body>{}</w:body></w:document>", "A".repeat(4096));
        let (zip_path, media_dir) = write_test_zip("oversize", &[("word/document.xml", big_xml.as_bytes())]);
        let mut strict = default_limits();
        strict.max_single_xml_bytes = 1024;
        let res = parse_docx_file(
            zip_path.to_string_lossy().into_owned(),
            media_dir.to_string_lossy().into_owned(),
            strict,
            None,
        );
        let _ = fs::remove_dir_all(zip_path.parent().unwrap());
        assert!(matches!(res, Err(DocxError::LimitExceeded { .. })), "got {res:?}");

        // 2. Path traversal entry
        let (zip_path, media_dir) = write_test_zip(
            "traversal",
            &[
                ("../../evil.xml", b"<evil/>"),
                ("word/document.xml", b"<w:document/>"),
            ],
        );
        let res = parse_docx_file(
            zip_path.to_string_lossy().into_owned(),
            media_dir.to_string_lossy().into_owned(),
            default_limits(),
            None,
        );
        let _ = fs::remove_dir_all(zip_path.parent().unwrap());
        assert!(matches!(res, Err(DocxError::InvalidArchive { .. })), "got {res:?}");

        // 3. Cancel flag abort
        let (zip_path, media_dir) = write_test_zip(
            "cancel",
            &[(
                "word/document.xml",
                b"<w:document><w:body><w:p><w:r><w:t>Hello</w:t></w:r></w:p></w:body></w:document>",
            )],
        );
        let flag = Arc::new(DocxCancelFlag::new());
        flag.cancel();
        let res = parse_docx_file(
            zip_path.to_string_lossy().into_owned(),
            media_dir.to_string_lossy().into_owned(),
            default_limits(),
            Some(flag),
        );
        let _ = fs::remove_dir_all(zip_path.parent().unwrap());
        assert!(matches!(res, Err(DocxError::Cancelled)), "got {res:?}");
    }
}
