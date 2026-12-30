uniffi::setup_scaffolding!();

pub mod bitmap_ops;
pub mod docx;
pub mod edge_detect;
pub mod jni_bridge;
pub mod pdf_meta_outline;
pub mod pdf_ops;
pub mod tiff;

#[uniffi::export]
pub fn rust_engine_version() -> String {
    format!("omnipdf-core/{}", env!("CARGO_PKG_VERSION"))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rust_engine_version_matches_crate_version() {
        let version = rust_engine_version();
        assert_eq!(version, format!("omnipdf-core/{}", env!("CARGO_PKG_VERSION")));
        assert!(version.starts_with("omnipdf-core/"));
    }
}
