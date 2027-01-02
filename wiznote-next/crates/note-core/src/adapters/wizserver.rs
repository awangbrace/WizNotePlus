use async_trait::async_trait;
use reqwest::{Certificate, Client};
use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::{verify_tls12_signature, verify_tls13_signature, CryptoProvider};
use rustls::{CertificateError, DigitallySignedStruct, Error as RustlsError, OtherError, SignatureScheme};
use rustls_pki_types::{CertificateDer, ServerName, UnixTime};
use sha2::{Digest, Sha256};
use std::collections::BTreeMap;
use std::sync::{Arc, RwLock};

use crate::error::{CoreError, CoreResult};
use crate::models::{
    ChangeBatch, Folder, KbKind, LocalNoteUpload, LoginRequest, NoteFormat, NoteSummary, RemoteKb,
    RemoteNoteBody, RemoteResource, ResourceUpload, RevisionMeta, ServerCapabilities, Session,
    ShareLinkInfo, Tag,
    TagUpsert, UpsertResult,
};
use crate::sync::SyncAdapter;

#[derive(Debug)]
struct PinnedFingerprintVerifier {
    expected_sha256: [u8; 32],
    provider: Arc<CryptoProvider>,
}

impl ServerCertVerifier for PinnedFingerprintVerifier {
    fn verify_server_cert(
        &self,
        end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> Result<ServerCertVerified, RustlsError> {
        let digest = Sha256::digest(end_entity.as_ref());
        if digest.as_slice() == self.expected_sha256.as_slice() {
            Ok(ServerCertVerified::assertion())
        } else {
            let actual_hex: String = digest.iter().map(|b| format!("{b:02x}")).collect();
            let expected_hex: String = self
                .expected_sha256
                .iter()
                .map(|b| format!("{b:02x}"))
                .collect();
            Err(RustlsError::InvalidCertificate(CertificateError::Other(
                OtherError(Arc::new(std::io::Error::new(
                    std::io::ErrorKind::InvalidData,
                    format!(
                        "TLS certificate SHA-256 fingerprint mismatch: got {actual_hex}, expected {expected_hex}"
                    ),
                ))),
            )))
        }
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, RustlsError> {
        verify_tls12_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> Result<HandshakeSignatureValid, RustlsError> {
        verify_tls13_signature(
            message,
            cert,
            dss,
            &self.provider.signature_verification_algorithms,
        )
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider
            .signature_verification_algorithms
            .supported_schemes()
    }
}

/// Phase 1 compatibility adapter for existing Docker `wizserver`.
/// - Auth: `POST /as/user/login`
/// - Personal KB routes to `session.personal_kb_server` / `session.personal_kb_id`.
/// - Group KBs discovered via `GET /as/user/groups?kbType=group`.
/// - Read-only rule matches PC WizNotePlus: `!is_kb_owner && user_group >= 1000`.
/// - Multi-stream cursors: `folder`, `tag`, `note`, `deleted`.
pub struct WizServerAdapter {
    client: RwLock<Client>,
}

impl WizServerAdapter {
    pub fn new(tls_ca_pem: Option<&str>) -> CoreResult<Self> {
        Ok(Self {
            client: RwLock::new(Self::build_client(tls_ca_pem, false, None)?),
        })
    }

    pub fn parse_sha256_fingerprint(raw: &str) -> CoreResult<[u8; 32]> {
        let trimmed = raw.trim();
        let without_prefix = trimmed
            .strip_prefix("sha256:")
            .or_else(|| trimmed.strip_prefix("SHA256:"))
            .or_else(|| trimmed.strip_prefix("sha-256:"))
            .or_else(|| trimmed.strip_prefix("SHA-256:"))
            .unwrap_or(trimmed);
        let hex: String = without_prefix
            .chars()
            .filter(|c| !matches!(c, ':' | '-' | ' ' | '\t' | '\r' | '\n'))
            .collect();
        if hex.len() != 64 {
            return Err(CoreError::Auth(format!(
                "invalid TLS SHA-256 fingerprint length (expected 64 hex chars, got {})",
                hex.len()
            )));
        }
        let mut out = [0u8; 32];
        for i in 0..32 {
            out[i] = u8::from_str_radix(&hex[i * 2..i * 2 + 2], 16).map_err(|_| {
                CoreError::Auth("invalid hex character in TLS SHA-256 fingerprint".to_string())
            })?;
        }
        Ok(out)
    }

    fn build_client(
        tls_ca_pem: Option<&str>,
        trust_self_signed: bool,
        tls_allow_fingerprint: Option<&str>,
    ) -> CoreResult<Client> {
        let fp = tls_allow_fingerprint
            .map(str::trim)
            .filter(|s| !s.is_empty());
        if let Some(raw_fp) = fp {
            let expected_sha256 = Self::parse_sha256_fingerprint(raw_fp)?;
            #[allow(deprecated)]
            let provider = Arc::new(rustls::crypto::ring::default_provider());
            let verifier = Arc::new(PinnedFingerprintVerifier {
                expected_sha256,
                provider: Arc::clone(&provider),
            });
            let tls_config = rustls::ClientConfig::builder_with_provider(provider)
                .with_safe_default_protocol_versions()
                .map_err(|e| CoreError::Auth(format!("TLS config error: {e}")))?
                .dangerous()
                .with_custom_certificate_verifier(verifier)
                .with_no_client_auth();
            return Ok(Client::builder().use_preconfigured_tls(tls_config).build()?);
        }
        let mut builder = Client::builder().use_rustls_tls();
        if let Some(pem) = tls_ca_pem {
            let cert = Certificate::from_pem(pem.as_bytes())?;
            builder = builder.add_root_certificate(cert);
        }
        if trust_self_signed {
            builder = builder.danger_accept_invalid_certs(true);
        }
        Ok(builder.build()?)
    }

    fn current_client(&self) -> Client {
        self.client.read().unwrap_or_else(|e| e.into_inner()).clone()
    }

    pub fn configure_tls(&self, tls_ca_pem: Option<&str>, trust_self_signed: bool) -> CoreResult<()> {
        self.configure_tls_with_fingerprint(tls_ca_pem, trust_self_signed, None)
    }

    pub fn configure_tls_with_fingerprint(
        &self,
        tls_ca_pem: Option<&str>,
        trust_self_signed: bool,
        tls_allow_fingerprint: Option<&str>,
    ) -> CoreResult<()> {
        let ca_pem = tls_ca_pem.map(str::trim).filter(|s| !s.is_empty());
        let fp = tls_allow_fingerprint
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let client = Self::build_client(ca_pem, trust_self_signed, fp)?;
        *self.client.write().unwrap_or_else(|e| e.into_inner()) = client;
        Ok(())
    }

    #[inline]
    pub fn compute_read_only(is_kb_owner: bool, user_group: i32) -> bool {
        !is_kb_owner && user_group >= 1000
    }

    /// Parses `isKbOwner` from wizserver JSON where it may be `"1"`, `"true"`, `"0"`, or boolean.
    pub fn parse_is_kb_owner(value: Option<&serde_json::Value>) -> bool {
        match value {
            Some(serde_json::Value::Bool(b)) => *b,
            Some(serde_json::Value::Number(n)) => n.as_i64() == Some(1),
            Some(serde_json::Value::String(s)) => {
                let lower = s.trim().to_ascii_lowercase();
                lower == "1" || lower == "true"
            }
            _ => false,
        }
    }

    /// Outgoing HTTP category format required by `wizserver` (leading & trailing slash).
    pub fn normalize_category(path: &str) -> String {
        let normalized = Self::normalize_folder_path(path);
        if normalized == "/" {
            "/".to_string()
        } else {
            format!("{normalized}/")
        }
    }

    /// Canonical internal folder path format (leading slash, no trailing slash except root `/`).
    pub fn normalize_folder_path(path: &str) -> String {
        let parts: Vec<&str> = path
            .trim()
            .split('/')
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .collect();
        if parts.is_empty() {
            "/".to_string()
        } else {
            format!("/{}", parts.join("/"))
        }
    }

    /// Returns true when a Markdown note body is wrapped in a WizNote HTML document shell
    /// (`<!doctype html>`, `<html`, `<body`, a `<pre>...</pre>` wrapper, or the classic
    /// per-line `<div>`/`<p>` shell with no outer document).
    pub fn looks_like_wiz_html(raw: &str) -> bool {
        let trimmed = raw.trim_start_matches('\u{feff}').trim_start();
        let lower = trimmed.to_ascii_lowercase();
        lower.starts_with("<!doctype html")
            || lower.starts_with("<html")
            || lower.contains("<body")
            || (lower.starts_with("<pre")
                && matches!(
                    lower.as_bytes().get(4).copied(),
                    Some(b'>' | b' ' | b'\t' | b'\n' | b'\r')
                )
                && lower.contains("</pre>"))
            || Self::looks_like_block_shell(trimmed)
    }

    /// True when the text itself is a Wiz line shell (`<div>line</div><div><br></div>...`)
    /// rather than Markdown that merely mentions a tag later.
    fn looks_like_block_shell(raw: &str) -> bool {
        let trimmed = raw.trim_start();
        let lower = trimmed.to_ascii_lowercase();
        let name_len = if lower.starts_with("<div") {
            4
        } else if lower.starts_with("<p") {
            2
        } else {
            return false;
        };
        let boundary_ok = matches!(
            lower.as_bytes().get(name_len).copied(),
            Some(b'>' | b'/' | b' ' | b'\t' | b'\n' | b'\r')
        );
        boundary_ok && (lower.contains("</div>") || lower.contains("</p>"))
    }

    /// Unwraps WizNote HTML wrappers around Markdown notes into clean Markdown text,
    /// matching `WizHtmlMarkdownConverter.extractMarkdownFromWizHtml`:
    /// - Supports both `<body><pre>...</pre></body>` and WizNote's `<div>`/`<p>`/`<br>` shells
    ///   (including `<head><style id="wiz_custom_css">...</style></head>`).
    /// - Leaves plain Markdown (even if it contains `<prefix>` or inline HTML) untouched.
    pub fn unwrap_md_html(raw_html: &str) -> String {
        if raw_html.trim().is_empty() {
            return String::new();
        }
        let raw_html = raw_html.trim_start_matches('\u{feff}');
        if !Self::looks_like_wiz_html(raw_html) {
            return raw_html.to_string();
        }

        // 1. Extract <body>...</body> if present
        let mut content = Self::extract_body_inner(raw_html).unwrap_or(raw_html).to_string();

        // 2. Strip <script>...</script> and <style>...</style> blocks
        content = Self::strip_tag_block(&content, "script");
        content = Self::strip_tag_block(&content, "style");

        // 3. Fast path: single <pre>...</pre> wrapper
        let trimmed = content.trim();
        let trimmed_lower = trimmed.to_ascii_lowercase();
        if trimmed_lower.starts_with("<pre")
            && matches!(
                trimmed_lower.as_bytes().get(4).copied(),
                Some(b'>' | b' ' | b'\t' | b'\n' | b'\r')
            )
        {
            if let Some(gt) = trimmed.find('>') {
                if let Some(close_rel) = trimmed_lower[gt + 1..].rfind("</pre>") {
                    let close_abs = gt + 1 + close_rel;
                    if trimmed[close_abs + 6..].trim().is_empty() {
                        let inner = Self::unescape_html_entities(&trimmed[gt + 1..close_abs])
                            .replace("\r\n", "\n");
                        if !Self::looks_like_block_shell(&inner) {
                            return inner;
                        }
                        content = inner;
                    }
                }
            }
        }

        // 4. WizNote <div>/<p>/<br> shell conversion
        let lower_now = content.to_ascii_lowercase();
        let has_block_div_or_p = Self::contains_open_tag(&lower_now, "div")
            || Self::contains_open_tag(&lower_now, "p");
        if has_block_div_or_p {
            content = content.replace("\r\n", "").replace('\n', "");
        }

        let mut out = String::with_capacity(content.len());
        let bytes = content.as_bytes();
        let mut i = 0;
        while i < bytes.len() {
            if bytes[i] == b'<' {
                if let Some(rel_gt) = content[i..].find('>') {
                    let tag_raw = &content[i + 1..i + rel_gt];
                    let tag_trimmed = tag_raw.trim();
                    let tag_lower = tag_trimmed.to_ascii_lowercase();
                    let is_closing = tag_lower.starts_with('/');
                    let name = tag_lower
                        .trim_start_matches('/')
                        .split(|c: char| c.is_ascii_whitespace() || c == '/')
                        .next()
                        .unwrap_or("");

                    if !is_closing && name == "br" {
                        out.push('\n');
                    } else if is_closing
                        && matches!(
                            name,
                            "div"
                                | "p"
                                | "li"
                                | "h1"
                                | "h2"
                                | "h3"
                                | "h4"
                                | "h5"
                                | "h6"
                                | "tr"
                                | "blockquote"
                        )
                    {
                        // Avoid doubling newline for empty `<div><br/></div>` or `<p><br/></p>`
                        if !out.ends_with('\n') {
                            out.push('\n');
                        }
                    }
                    i += rel_gt + 1;
                    continue;
                }
            }
            if let Some(ch) = content[i..].chars().next() {
                out.push(ch);
                i += ch.len_utf8();
            } else {
                break;
            }
        }

        let mut md = Self::unescape_html_entities(&out).replace("\r\n", "\n");
        if md.ends_with('\n') {
            md.pop();
        }
        md
    }

    fn extract_body_inner(html: &str) -> Option<&str> {
        let lower = html.to_ascii_lowercase();
        let bytes = lower.as_bytes();
        let mut pos = 0;
        while let Some(rel) = lower[pos..].find("<body") {
            let open = pos + rel;
            let next = bytes.get(open + 5).copied();
            if matches!(next, Some(b'>' | b' ' | b'\t' | b'\n' | b'\r')) {
                let gt = html[open..].find('>')? + open;
                let close = lower[gt + 1..].rfind("</body>").map(|r| gt + 1 + r);
                return Some(match close {
                    Some(c) => &html[gt + 1..c],
                    None => &html[gt + 1..],
                });
            }
            pos = open + 5;
        }
        None
    }

    fn strip_tag_block(input: &str, tag: &str) -> String {
        let open_pat = format!("<{tag}");
        let close_pat = format!("</{tag}>");
        let mut cur = input.to_string();
        loop {
            let lower = cur.to_ascii_lowercase();
            let Some(start) = lower.find(&open_pat) else {
                break;
            };
            let next = lower.as_bytes().get(start + open_pat.len()).copied();
            if !matches!(next, Some(b'>' | b' ' | b'\t' | b'\n' | b'\r')) {
                break;
            }
            if let Some(end_rel) = lower[start..].find(&close_pat) {
                let end = start + end_rel + close_pat.len();
                cur.replace_range(start..end, "");
            } else {
                break;
            }
        }
        cur
    }

    fn contains_open_tag(lower: &str, tag: &str) -> bool {
        let pat = format!("<{tag}");
        let bytes = lower.as_bytes();
        let mut pos = 0;
        while let Some(rel) = lower[pos..].find(&pat) {
            let idx = pos + rel;
            let next = bytes.get(idx + pat.len()).copied();
            if matches!(next, Some(b'>' | b' ' | b'\t' | b'\n' | b'\r')) {
                return true;
            }
            pos = idx + pat.len();
        }
        false
    }

    fn percent_encode_segment(seg: &str) -> String {
        let mut out = String::with_capacity(seg.len());
        for b in seg.bytes() {
            if b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'~') {
                out.push(b as char);
            } else {
                out.push_str(&format!("%{b:02X}"));
            }
        }
        out
    }

    fn unescape_html_entities(s: &str) -> String {
        let mut out = String::with_capacity(s.len());
        let mut rest = s;
        while let Some(amp) = rest.find('&') {
            out.push_str(&rest[..amp]);
            let after_amp = &rest[amp + 1..];
            if let Some(semi) = after_amp.find(';') {
                if semi <= 10 {
                    let entity = &after_amp[..semi];
                    let decoded = match entity {
                        "nbsp" => Some(' '),
                        "lt" => Some('<'),
                        "gt" => Some('>'),
                        "quot" => Some('"'),
                        "apos" => Some('\''),
                        "amp" => Some('&'),
                        e if e.starts_with("#x") || e.starts_with("#X") => {
                            u32::from_str_radix(&e[2..], 16).ok().and_then(char::from_u32)
                        }
                        e if e.starts_with('#') => {
                            e[1..].parse::<u32>().ok().and_then(char::from_u32)
                        }
                        _ => None,
                    };
                    if let Some(ch) = decoded {
                        out.push(ch);
                        rest = &after_amp[semi + 1..];
                        continue;
                    }
                }
            }
            out.push('&');
            rest = after_amp;
        }
        out.push_str(rest);
        out
    }

    /// Extracts bare filenames referenced under `index_files/` for `wizserver` save payloads.
    pub fn extract_index_files_resources(text: &str) -> Vec<String> {
        let mut names = Vec::new();
        let needle = "index_files/";
        let mut rest = text;
        while let Some(idx) = rest.find(needle) {
            let after = &rest[idx + needle.len()..];
            let end = after
                .find(|c: char| matches!(c, ')' | '"' | '\'' | ' ' | '\n' | '\r' | '\t' | '?' | '#' | '>'))
                .unwrap_or(after.len());
            let name = after[..end].trim();
            if !name.is_empty() && !name.contains('/') && !names.iter().any(|n| n == name) {
                names.push(name.to_string());
            }
            rest = &after[end..];
        }
        names
    }

    fn ensure_wiz_ok(resp: &serde_json::Value, context: &str) -> CoreResult<()> {
        let code = resp.get("returnCode").and_then(|v| v.as_i64()).unwrap_or(-1);
        if code != 200 {
            let raw_msg = resp
                .get("returnMessage")
                .and_then(|v| v.as_str())
                .map(str::trim)
                .unwrap_or("");
            let message = if raw_msg.is_empty() {
                context.to_string()
            } else {
                format!("{context}: {raw_msg}")
            };
            return Err(CoreError::Server { code, message });
        }
        Ok(())
    }

    #[inline]
    pub fn group_list_url(server_url: &str) -> String {
        format!(
            "{}/as/user/groups?kbType=group",
            server_url.trim_end_matches('/')
        )
    }

    fn normalize_base(base: &str) -> &str {
        base.trim_end_matches('/')
    }

    fn parse_cursor(cursors: &BTreeMap<String, String>, stream: &str) -> i64 {
        cursors
            .get(stream)
            .and_then(|v| v.parse::<i64>().ok())
            .unwrap_or(0)
    }

    async fn discover_share_base(&self, server_base: &str) -> String {
        let base = Self::normalize_base(server_base);
        let endpoints_url = format!("{base}/?p=wiz&c=endpoints");
        let discovered = match self.current_client().get(&endpoints_url).send().await {
            Ok(resp) if resp.status().is_success() => resp
                .json::<serde_json::Value>()
                .await
                .ok()
                .and_then(|v| {
                    v.get("share_server")
                        .and_then(|s| s.as_str())
                        .map(|s| s.trim().to_string())
                }),
            _ => None,
        };
        Self::resolve_share_base(base, discovered.as_deref())
    }

    /// Resolves WizServer's `share_server` base URL while preserving the user's HTTPS
    /// reverse-proxy origin when self-hosted Docker `wizserver` returns an internal `http://` URL.
    pub fn resolve_share_base(server_base: &str, discovered: Option<&str>) -> String {
        let base = Self::normalize_base(server_base);
        let Some(raw) = discovered.map(str::trim).filter(|s| !s.is_empty()) else {
            return format!("{base}/share");
        };
        if raw.starts_with('/') {
            return format!("{base}{}", raw.trim_end_matches('/'));
        }
        if base.starts_with("https://") && raw.starts_with("http://") {
            let after_scheme = &raw["http://".len()..];
            let path = match after_scheme.find('/') {
                Some(idx) => after_scheme[idx..].trim_end_matches('/'),
                None => "/share",
            };
            let suffix = if path.is_empty() { "/share" } else { path };
            return format!("{base}{suffix}");
        }
        raw.trim_end_matches('/').to_string()
    }

    pub fn normalize_share_url(
        server_base: &str,
        share_base: &str,
        raw_url: Option<&str>,
        share_id: Option<&str>,
    ) -> Option<String> {
        let base = Self::normalize_base(server_base);
        let sbase = Self::normalize_base(share_base);
        if let Some(raw) = raw_url.map(str::trim).filter(|s| !s.is_empty()) {
            if raw.starts_with('/') {
                return Some(format!("{base}{raw}"));
            }
            if base.starts_with("https://") && raw.starts_with("http://") {
                let after_scheme = &raw["http://".len()..];
                if let Some(idx) = after_scheme.find('/') {
                    let path_and_query = &after_scheme[idx..];
                    return Some(format!("{base}{path_and_query}"));
                }
            }
            return Some(raw.to_string());
        }
        share_id
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(|sid| format!("{sbase}/s/{sid}"))
    }

    /// Formats Unix epoch seconds as UTC ISO-8601 (`YYYY-MM-DDTHH:MM:SS.000Z`).
    pub fn format_iso8601_utc(epoch_secs: u64) -> String {
        let days = (epoch_secs / 86_400) as i64;
        let rem = epoch_secs % 86_400;
        let hour = rem / 3_600;
        let min = (rem % 3_600) / 60;
        let sec = rem % 60;
        // Howard Hinnant's civil-from-days algorithm
        let z = days + 719_468;
        let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
        let doe = (z - era * 146_097) as u64;
        let yoe = (doe - doe / 1_460 + doe / 36_524 - doe / 146_096) / 365;
        let y = (yoe as i64) + era * 400;
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        let mp = (5 * doy + 2) / 153;
        let d = doy - (153 * mp + 2) / 5 + 1;
        let m = if mp < 10 { mp + 3 } else { mp - 9 };
        let year = if m <= 2 { y + 1 } else { y };
        format!("{year:04}-{m:02}-{d:02}T{hour:02}:{min:02}:{sec:02}.000Z")
    }
}

#[async_trait]
impl SyncAdapter for WizServerAdapter {
    async fn login(&self, req: LoginRequest) -> CoreResult<Session> {
        let base = Self::normalize_base(&req.server_url);
        let ca_pem = req.tls_ca_pem.as_deref().map(str::trim).filter(|s| !s.is_empty());
        let fp = req
            .tls_allow_fingerprint
            .as_deref()
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let custom_client = if ca_pem.is_some() || req.trust_self_signed || fp.is_some() {
            Some(Self::build_client(ca_pem, req.trust_self_signed, fp)?)
        } else {
            None
        };
        let client = custom_client.clone().unwrap_or_else(|| self.current_client());

        let url = format!("{base}/as/user/login");
        let resp: serde_json::Value = client
            .post(url)
            .json(&serde_json::json!({
                "userId": req.user_id,
                "password": req.password,
            }))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;

        let return_code = resp.get("returnCode").and_then(|v| v.as_i64()).unwrap_or(-1);
        if return_code != 200 {
            let msg = resp
                .get("returnMessage")
                .and_then(|v| v.as_str())
                .unwrap_or("login failed");
            return Err(CoreError::Auth(format!("{return_code}: {msg}")));
        }

        let result = resp
            .get("result")
            .ok_or_else(|| CoreError::Auth("missing result field".to_string()))?;
        let token = result
            .get("token")
            .and_then(|v| v.as_str())
            .ok_or_else(|| CoreError::Auth("missing token".to_string()))?
            .to_string();
        let personal_kb_id = result
            .get("kbGuid")
            .and_then(|v| v.as_str())
            .ok_or_else(|| CoreError::Auth("missing kbGuid".to_string()))?
            .to_string();
        // Always prefer the user-configured server_url for self-hosted Docker wizserver,
        // because wizserver frequently returns an internal or plain http:// kbServer.
        let personal_kb_server = base.to_string();

        if let Some(c) = custom_client {
            *self.client.write().unwrap_or_else(|e| e.into_inner()) = c;
        }

        let account_id = format!("{}::{}", base.to_lowercase(), req.user_id.to_lowercase());
        Ok(Session {
            account_id,
            user_id: req.user_id,
            server_url: base.to_string(),
            personal_kb_id,
            personal_kb_server,
            token,
        })
    }

    fn capabilities(&self) -> ServerCapabilities {
        ServerCapabilities {
            unified_change_cursor: false,
            native_markdown: false,
            optimistic_locking: false,
            idempotency_keys: false,
            content_addressed_resources: false,
        }
    }

    async fn list_kbs(&self, session: &Session) -> CoreResult<Vec<RemoteKb>> {
        let mut kbs = vec![RemoteKb {
            kb_id: session.personal_kb_id.clone(),
            kind: KbKind::Personal,
            name: "个人笔记".to_string(),
            server_url: session.personal_kb_server.clone(),
            role_level: 0,
            is_read_only: false,
        }];
        let url = Self::group_list_url(&session.server_url);
        let resp: serde_json::Value = self
            .current_client()
            .get(url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;

        if let Some(items) = resp.get("result").and_then(|v| v.as_array()) {
            for item in items {
                let Some(kb_id) = item.get("kbGuid").and_then(|v| v.as_str()) else {
                    continue;
                };
                let user_group = item
                    .get("userGroup")
                    .and_then(|v| v.as_i64())
                    .unwrap_or(1000) as i32;
                let is_owner = Self::parse_is_kb_owner(item.get("isKbOwner"));
                kbs.push(RemoteKb {
                    kb_id: kb_id.to_string(),
                    kind: KbKind::Group,
                    name: item
                        .get("name")
                        .and_then(|v| v.as_str())
                        .unwrap_or("共享群组")
                        .to_string(),
                    server_url: session.personal_kb_server.clone(),
                    role_level: user_group,
                    is_read_only: Self::compute_read_only(is_owner, user_group),
                });
            }
        }
        Ok(kbs)
    }

    async fn pull_changes(
        &self,
        session: &Session,
        kb: &RemoteKb,
        cursors: &BTreeMap<String, String>,
    ) -> CoreResult<ChangeBatch> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let note_cursor = Self::parse_cursor(cursors, "note");
        let deleted_cursor = Self::parse_cursor(cursors, "deleted");
        let mut batch = ChangeBatch::default();

        // 1. Folders
        let folders_url = format!("{kb_base}/ks/category/all/{}", kb.kb_id);
        let folders_resp: serde_json::Value = self
            .current_client()
            .get(&folders_url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&folders_resp, "pull_changes folders failed")?;
        if let Some(arr) = folders_resp.get("result").and_then(|v| v.as_array()) {
            for item in arr {
                let Some(path) = item.as_str() else { continue };
                let normalized = Self::normalize_folder_path(path);
                let name = if normalized == "/" {
                    "/".to_string()
                } else {
                    normalized.rsplit('/').next().unwrap_or(&normalized).to_string()
                };
                let parent_path = normalized
                    .rsplit_once('/')
                    .map(|(p, _)| if p.is_empty() { "/" } else { p })
                    .unwrap_or("/")
                    .to_string();
                batch.folders.push(Folder {
                    kb_id: kb.kb_id.clone(),
                    path: normalized,
                    account_id: session.account_id.clone(),
                    name,
                    parent_path,
                    updated_at: 0,
                    is_deleted: false,
                });
            }
        }

        // 2. Tags
        let tags_url = format!("{kb_base}/ks/tag/all/{}", kb.kb_id);
        let tags_resp: serde_json::Value = self
            .current_client()
            .get(&tags_url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&tags_resp, "pull_changes tags failed")?;
        if let Some(arr) = tags_resp.get("result").and_then(|v| v.as_array()) {
            for item in arr {
                let Some(tag_id) = item.get("tagGuid").and_then(|v| v.as_str()) else {
                    continue;
                };
                batch.tags.push(Tag {
                    kb_id: kb.kb_id.clone(),
                    tag_id: tag_id.to_string(),
                    account_id: session.account_id.clone(),
                    name: item.get("name").and_then(|v| v.as_str()).unwrap_or("").to_string(),
                    parent_tag_id: item
                        .get("parentGuid")
                        .and_then(|v| v.as_str())
                        .filter(|s| !s.is_empty())
                        .map(|s| s.to_string()),
                    version: item.get("version").and_then(|v| v.as_i64()).unwrap_or(0),
                    is_deleted: false,
                });
            }
        }

        // 3. Notes: iterate all categories (wizserver `/ks/note/list/category` is non-recursive)
        let page_size: usize = 100;
        let max_pages: usize = 50;
        let mut max_note_ver = note_cursor;
        let mut seen_ids = std::collections::HashSet::new();
        let mut categories: Vec<String> = Vec::new();
        for f in &batch.folders {
            let cat = Self::normalize_category(&f.path);
            if !categories.iter().any(|c| c == &cat) {
                categories.push(cat);
            }
        }
        for category in categories {
            for page in 0..max_pages {
                let start = page * page_size;
                let notes_url = format!("{kb_base}/ks/note/list/category/{}", kb.kb_id);
                let notes_resp: serde_json::Value = self
                    .current_client()
                    .get(&notes_url)
                    .header("X-Wiz-Token", &session.token)
                    .query(&[
                        ("category", category.as_str()),
                        ("withAbstract", "false"),
                        ("start", &start.to_string()),
                        ("count", &page_size.to_string()),
                        ("orderBy", "modified"),
                        ("ascending", "desc"),
                    ])
                    .send()
                    .await?
                    .error_for_status()?
                    .json()
                    .await?;
                let ctx = format!("pull_changes notes ({category}) failed");
                Self::ensure_wiz_ok(&notes_resp, &ctx)?;
                let Some(arr) = notes_resp.get("result").and_then(|v| v.as_array()) else {
                    break;
                };
                for item in arr {
                    let Some(note_id) = item.get("docGuid").and_then(|v| v.as_str()) else {
                        continue;
                    };
                    if !seen_ids.insert(note_id.to_string()) {
                        continue;
                    }
                    let ver = item.get("version").and_then(|v| v.as_i64()).unwrap_or(0);
                    if ver > max_note_ver {
                        max_note_ver = ver;
                    }
                    let title = item.get("title").and_then(|v| v.as_str()).unwrap_or("");
                    let format = if title.to_lowercase().ends_with(".md") {
                        NoteFormat::Md
                    } else {
                        NoteFormat::HtmlLegacy
                    };
                    let tag_ids = item
                        .get("tags")
                        .and_then(|v| v.as_str())
                        .map(|s| {
                            s.split('*')
                                .filter(|t| !t.is_empty())
                                .map(|t| t.to_string())
                                .collect()
                        })
                        .unwrap_or_default();
                    batch.notes.push(NoteSummary {
                        kb_id: kb.kb_id.clone(),
                        note_id: note_id.to_string(),
                        account_id: session.account_id.clone(),
                        folder_path: Self::normalize_folder_path(
                            item.get("category")
                                .and_then(|v| v.as_str())
                                .unwrap_or(&category),
                        ),
                        title: title.to_string(),
                        format,
                        remote_version: ver.max(0) as u64,
                        local_rev: 1,
                        dirty: false,
                        conflict_of: None,
                        is_pinned: false,
                        is_deleted: false,
                        updated_at: item.get("modified").and_then(|v| v.as_i64()).unwrap_or(0),
                        tag_ids,
                    });
                }
                if arr.len() < page_size {
                    break;
                }
            }
        }
        batch
            .next_cursors
            .insert("note".to_string(), max_note_ver.to_string());

        // 4. Deleted notes stream (version-paginated per WizKMServer.cpp `/ks/deleted/list/version/{kbGuid}`)
        let mut max_del_ver = deleted_cursor;
        let mut next_del_cursor = deleted_cursor;
        for _page in 0..max_pages {
            let del_url = format!(
                "{kb_base}/ks/deleted/list/version/{}?version={next_del_cursor}&count={page_size}&pageSize={page_size}",
                kb.kb_id
            );
            let del_resp: serde_json::Value = self
                .current_client()
                .get(&del_url)
                .header("X-Wiz-Token", &session.token)
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            Self::ensure_wiz_ok(&del_resp, "pull_changes deleted failed")?;
            let Some(arr) = del_resp.get("result").and_then(|v| v.as_array()) else {
                break;
            };
            let mut page_max_ver = next_del_cursor;
            for item in arr {
                let ver = item.get("version").and_then(|v| v.as_i64()).unwrap_or(0);
                if ver > page_max_ver {
                    page_max_ver = ver;
                }
                if ver > max_del_ver {
                    max_del_ver = ver;
                }
                if let Some(id) = item.get("deletedGuid").and_then(|v| v.as_str()) {
                    batch.deleted_note_ids.push(id.to_string());
                }
            }
            if arr.len() < page_size || page_max_ver <= next_del_cursor {
                break;
            }
            next_del_cursor = page_max_ver + 1;
        }
        batch
            .next_cursors
            .insert("deleted".to_string(), max_del_ver.to_string());
        Ok(batch)
    }

    async fn create_folder(&self, session: &Session, kb: &RemoteKb, path: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let clean = path.trim_matches('/');
        let (parent, child) = match clean.rsplit_once('/') {
            Some((p, c)) => (Self::normalize_category(p), c.to_string()),
            None => ("/".to_string(), clean.to_string()),
        };
        if child.is_empty() {
            return Ok(());
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/category/create/{}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .post(&url)
            .header("X-Wiz-Token", &session.token)
            .json(&serde_json::json!({ "parent": parent, "child": child }))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "create_folder failed")
    }

    async fn rename_folder(
        &self,
        session: &Session,
        kb: &RemoteKb,
        old_path: &str,
        new_path: &str,
    ) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/category/rename/{}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .put(&url)
            .header("X-Wiz-Token", &session.token)
            .json(&serde_json::json!({
                "oldCategory": Self::normalize_category(old_path),
                "newCategory": Self::normalize_category(new_path),
            }))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "rename_folder failed")
    }

    async fn delete_folder(&self, session: &Session, kb: &RemoteKb, path: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let category = Self::normalize_category(path);
        let url = format!("{kb_base}/ks/category/delete/{}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .delete(&url)
            .header("X-Wiz-Token", &session.token)
            .query(&[("category", category)])
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "delete_folder failed")
    }

    async fn upsert_tag(&self, session: &Session, kb: &RemoteKb, tag: &TagUpsert) -> CoreResult<Tag> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let (resp, fallback_id) = if let Some(ref tid) = tag.tag_id.as_deref().filter(|s| !s.is_empty()) {
            let url = format!("{kb_base}/ks/tag/modify/{}/{tid}", kb.kb_id);
            let r: serde_json::Value = self
                .current_client()
                .put(&url)
                .header("X-Wiz-Token", &session.token)
                .json(&serde_json::json!({
                    "tagGuid": tid,
                    "name": tag.name,
                    "parentGuid": tag.parent_tag_id.as_deref().unwrap_or(""),
                }))
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            (r, (*tid).to_string())
        } else {
            let url = format!("{kb_base}/ks/tag/create/{}", kb.kb_id);
            let r: serde_json::Value = self
                .current_client()
                .post(&url)
                .header("X-Wiz-Token", &session.token)
                .json(&serde_json::json!({
                    "name": tag.name,
                    "parentGuid": tag.parent_tag_id.as_deref().unwrap_or(""),
                }))
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            (r, String::new())
        };
        Self::ensure_wiz_ok(&resp, "upsert_tag failed")?;
        let res = resp.get("result").cloned().unwrap_or(serde_json::Value::Null);
        let tag_id = res
            .get("tagGuid")
            .and_then(|v| v.as_str())
            .filter(|s| !s.is_empty())
            .map(String::from)
            .unwrap_or(fallback_id);
        Ok(Tag {
            kb_id: kb.kb_id.clone(),
            tag_id,
            account_id: session.account_id.clone(),
            name: res
                .get("name")
                .and_then(|v| v.as_str())
                .unwrap_or(&tag.name)
                .to_string(),
            parent_tag_id: res
                .get("parentGuid")
                .and_then(|v| v.as_str())
                .filter(|s| !s.is_empty())
                .map(String::from)
                .or_else(|| tag.parent_tag_id.clone()),
            version: res.get("version").and_then(|v| v.as_i64()).unwrap_or(0),
            is_deleted: false,
        })
    }

    async fn delete_tag(&self, session: &Session, kb: &RemoteKb, tag_id: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/tag/delete/{}/{tag_id}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .delete(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "delete_tag failed")
    }

    async fn fetch_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
    ) -> CoreResult<RemoteNoteBody> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!(
            "{kb_base}/ks/note/download/{}/{note_id}?downloadInfo=1&downloadData=1",
            kb.kb_id
        );
        let http_resp = self
            .current_client()
            .get(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?;
        if http_resp.status() == reqwest::StatusCode::NOT_FOUND {
            return Err(CoreError::NotFound(format!("note {}/{note_id}", kb.kb_id)));
        }
        let resp: serde_json::Value = http_resp.error_for_status()?.json().await?;
        let ret_code = resp.get("returnCode").and_then(|v| v.as_i64()).unwrap_or(-1);
        if ret_code != 200 {
            let extern_code = resp
                .get("externCode")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_lowercase();
            let raw_msg = resp
                .get("returnMessage")
                .and_then(|v| v.as_str())
                .unwrap_or("")
                .to_lowercase();
            if ret_code == 404
                || ret_code == 3001
                || extern_code.contains("notexist")
                || extern_code.contains("notfound")
                || raw_msg.contains("not found")
                || raw_msg.contains("does not exist")
            {
                return Err(CoreError::NotFound(format!("note {}/{note_id}", kb.kb_id)));
            }
            Self::ensure_wiz_ok(&resp, "fetch_note failed")?;
        }
        let info = resp
            .get("info")
            .or_else(|| resp.get("result").and_then(|v| v.get("info")))
            .cloned()
            .unwrap_or(serde_json::Value::Null);
        let title = info
            .get("title")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string();
        let format = if title.to_lowercase().ends_with(".md") {
            NoteFormat::Md
        } else {
            NoteFormat::HtmlLegacy
        };
        let raw_html = resp
            .get("html")
            .or_else(|| resp.get("result").and_then(|v| v.get("html")))
            .and_then(|v| v.as_str())
            .unwrap_or("");
        let body = if format == NoteFormat::Md {
            Self::unwrap_md_html(raw_html)
        } else {
            raw_html.to_string()
        };
        let tag_ids = info
            .get("tags")
            .and_then(|v| v.as_str())
            .map(|s| {
                s.split('*')
                    .filter(|t| !t.is_empty())
                    .map(|t| t.to_string())
                    .collect()
            })
            .unwrap_or_default();
        let remote_version = info
            .get("version")
            .or_else(|| info.get("dataVersion"))
            .and_then(|v| v.as_i64())
            .unwrap_or(0)
            .max(0) as u64;
        Ok(RemoteNoteBody {
            kb_id: kb.kb_id.clone(),
            note_id: note_id.to_string(),
            title,
            folder_path: Self::normalize_folder_path(
                info.get("category").and_then(|v| v.as_str()).unwrap_or("/"),
            ),
            format,
            body,
            remote_version,
            tag_ids,
            updated_at: info.get("modified").and_then(|v| v.as_i64()).unwrap_or(0),
        })
    }

    async fn upsert_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note: &LocalNoteUpload,
        base_version: Option<u64>,
        _idempotency_key: &str,
    ) -> CoreResult<UpsertResult> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        if note.format == NoteFormat::HtmlLegacy {
            return Err(CoreError::LegacyHtmlReadOnly(note.note_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let category = Self::normalize_category(&note.folder_path);
        let resources = Self::extract_index_files_resources(&note.body);
        let title = if note.title.to_lowercase().ends_with(".md") {
            note.title.clone()
        } else {
            format!("{}.md", note.title.trim())
        };
        let html = format!(
            "<!DOCTYPE html><html><head><meta charset=\"utf-8\"><title>{}</title></head><body><pre>{}</pre></body></html>",
            title.replace('<', "&lt;").replace('>', "&gt;"),
            note.body.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
        );
        let mut payload = serde_json::json!({
            "kbGuid": kb.kb_id,
            "docGuid": note.note_id,
            "title": title,
            "category": category,
            "html": html,
            "resources": resources,
        });
        if !note.tag_ids.is_empty() {
            payload["tags"] = serde_json::Value::String(note.tag_ids.join("*"));
        }

        let (resp, doc_id) = if base_version.is_some() {
            let url = format!("{kb_base}/ks/note/save/{}/{}", kb.kb_id, note.note_id);
            let http_resp = self
                .current_client()
                .put(&url)
                .header("X-Wiz-Token", &session.token)
                .json(&payload)
                .send()
                .await?;
            if http_resp.status() == reqwest::StatusCode::CONFLICT {
                let remote_snapshot = self.fetch_note(session, kb, &note.note_id).await?;
                return Ok(UpsertResult::Conflict { remote_snapshot });
            }
            let r: serde_json::Value = http_resp.error_for_status()?.json().await?;
            if r.get("returnCode").and_then(|v| v.as_i64()) == Some(409) {
                let remote_snapshot = self.fetch_note(session, kb, &note.note_id).await?;
                return Ok(UpsertResult::Conflict { remote_snapshot });
            }
            (r, note.note_id.clone())
        } else {
            let url = format!("{kb_base}/ks/note/create/{}", kb.kb_id);
            let r: serde_json::Value = self
                .current_client()
                .post(&url)
                .header("X-Wiz-Token", &session.token)
                .json(&payload)
                .send()
                .await?
                .error_for_status()?
                .json()
                .await?;
            let id = r
                .get("result")
                .and_then(|v| v.get("docGuid"))
                .and_then(|v| v.as_str())
                .unwrap_or(&note.note_id)
                .to_string();
            (r, id)
        };
        Self::ensure_wiz_ok(&resp, "upsert_note failed")?;
        let remote_version = resp
            .get("result")
            .and_then(|v| {
                v.get("version")
                    .or_else(|| v.get("info").and_then(|i| i.get("version")))
                    .or_else(|| v.get("dataVersion"))
            })
            .and_then(|v| v.as_i64())
            .unwrap_or(base_version.unwrap_or(0) as i64 + 1)
            .max(1) as u64;
        Ok(UpsertResult::Ok {
            note_id: doc_id,
            remote_version,
        })
    }

    async fn delete_note(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        _base_version: Option<u64>,
    ) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/note/delete/{}/{note_id}/", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .delete(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "delete_note failed")
    }

    async fn restore_note(&self, session: &Session, kb: &RemoteKb, note_id: &str) -> CoreResult<()> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/deleted/restore/{}/{note_id}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .post(&url)
            .header("X-Wiz-Token", &session.token)
            .json(&serde_json::json!({
                "kbGuid": kb.kb_id,
                "docGuid": note_id,
            }))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "restore_note failed")
    }

    async fn upload_resource(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        res: ResourceUpload,
    ) -> CoreResult<RemoteResource> {
        if kb.is_read_only {
            return Err(CoreError::ReadOnlyKb(kb.kb_id.clone()));
        }
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/resource/upload/{}/{note_id}", kb.kb_id);
        let size = res.bytes.len() as u64;
        let part = reqwest::multipart::Part::bytes(res.bytes)
            .file_name(res.name.clone())
            .mime_str(&res.mime_type)
            .map_err(|e| CoreError::Server { code: -1, message: e.to_string() })?;
        let form = reqwest::multipart::Form::new()
            .text("kbGuid", kb.kb_id.clone())
            .text("docGuid", note_id.to_string())
            .part("data", part);
        let resp: serde_json::Value = self
            .current_client()
            .post(&url)
            .header("X-Wiz-Token", &session.token)
            .multipart(form)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "upload_resource failed")?;
        let name = resp
            .get("result")
            .and_then(|v| v.get("name"))
            .and_then(|v| v.as_str())
            .unwrap_or(&res.name)
            .to_string();
        Ok(RemoteResource {
            kb_id: kb.kb_id.clone(),
            note_id: note_id.to_string(),
            name,
            sha256: res.sha256,
            size,
        })
    }

    async fn download_resource(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        name: &str,
    ) -> CoreResult<Vec<u8>> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let encoded = Self::percent_encode_segment(name);
        let url = format!(
            "{kb_base}/ks/note/view/{}/{note_id}/index_files/{encoded}",
            kb.kb_id
        );
        let bytes = self
            .current_client()
            .get(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .bytes()
            .await?;
        Ok(bytes.to_vec())
    }

    async fn list_revisions(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
    ) -> CoreResult<Vec<RevisionMeta>> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/history/list/{}/{note_id}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .get(&url)
            .header("X-Wiz-Token", &session.token)
            .query(&[("objType", "document"), ("objGuid", note_id)])
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "list_revisions failed")?;
        let mut out = Vec::new();
        if let Some(arr) = resp.get("result").and_then(|v| v.as_array()) {
            for item in arr {
                let Some(rev_id) = item
                    .get("version")
                    .or_else(|| item.get("revId"))
                    .and_then(|v| v.as_str().map(String::from).or_else(|| v.as_i64().map(|n| n.to_string())))
                else {
                    continue;
                };
                let version = item
                    .get("version")
                    .and_then(|v| v.as_u64().or_else(|| v.as_str().and_then(|s| s.parse().ok())))
                    .unwrap_or(0);
                out.push(RevisionMeta {
                    rev_id,
                    version,
                    created_at: item
                        .get("modified")
                        .or_else(|| item.get("created"))
                        .and_then(|v| v.as_i64())
                        .unwrap_or(0),
                    author: item
                        .get("author")
                        .or_else(|| item.get("userId"))
                        .and_then(|v| v.as_str())
                        .map(String::from),
                });
            }
        }
        Ok(out)
    }

    async fn fetch_revision(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        rev_id: &str,
    ) -> CoreResult<RemoteNoteBody> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/note/version/download/{}/{note_id}/{rev_id}", kb.kb_id);
        let resp: serde_json::Value = self
            .current_client()
            .get(&url)
            .header("X-Wiz-Token", &session.token)
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "fetch_revision failed")?;
        let info = resp.get("info").cloned().unwrap_or(serde_json::Value::Null);
        let title = info
            .get("title")
            .and_then(|v| v.as_str())
            .unwrap_or("")
            .to_string();
        let format = if title.to_lowercase().ends_with(".md") {
            NoteFormat::Md
        } else {
            NoteFormat::HtmlLegacy
        };
        let raw_html = resp.get("html").and_then(|v| v.as_str()).unwrap_or("");
        let body = if format == NoteFormat::Md {
            Self::unwrap_md_html(raw_html)
        } else {
            raw_html.to_string()
        };
        Ok(RemoteNoteBody {
            kb_id: kb.kb_id.clone(),
            note_id: note_id.to_string(),
            title,
            folder_path: Self::normalize_folder_path(
                info.get("category").and_then(|v| v.as_str()).unwrap_or("/"),
            ),
            format,
            body,
            remote_version: info
                .get("version")
                .and_then(|v| v.as_i64())
                .unwrap_or(0)
                .max(0) as u64,
            tag_ids: Vec::new(),
            updated_at: info.get("modified").and_then(|v| v.as_i64()).unwrap_or(0),
        })
    }

    async fn create_share_link(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        password: Option<&str>,
        expire_days: Option<u32>,
    ) -> CoreResult<ShareLinkInfo> {
        let kb_base = Self::normalize_base(&kb.server_url);
        let server_base = session.server_url.trim_end_matches('/');
        let fallback_web_url = format!(
            "{server_base}/wapp/pages/view/share/create?kbGuid={}&docGuid={}",
            kb.kb_id, note_id
        );
        let clean_pwd = password.map(str::trim).filter(|s| !s.is_empty());
        let clean_days = expire_days.filter(|d| *d > 0);

        // 1. Official WizNote & Docker WizServer Share API:
        //    Discover `share_server` from `GET /?p=wiz&c=endpoints` (fallback: `{server_base}/share`),
        //    then `POST {share_server}/api/shares` (form-urlencoded, `api_version=4`),
        //    and optional `PUT {share_server}/api/shares/{shareId}` for password / expiry.
        let share_base = self.discover_share_base(server_base).await;
        let shares_url = format!("{share_base}/api/shares");
        let create_form = [
            ("token", session.token.as_str()),
            ("kbGuid", kb.kb_id.as_str()),
            ("documentGuid", note_id),
            ("api_version", "4"),
        ];
        let primary_resp = self
            .current_client()
            .post(&shares_url)
            .header("X-Wiz-Token", &session.token)
            .form(&create_form)
            .send()
            .await?;

        if primary_resp.status() != reqwest::StatusCode::NOT_FOUND
            && primary_resp.status() != reqwest::StatusCode::METHOD_NOT_ALLOWED
        {
            let resp: serde_json::Value = primary_resp.error_for_status()?.json().await?;
            let ret_code = resp
                .get("return_code")
                .or_else(|| resp.get("returnCode"))
                .and_then(|v| v.as_i64())
                .unwrap_or(-1);
            // 200 = created; 3373 = share link already exists (still returns shareId + shareUrl)
            if ret_code != 200 && ret_code != 3373 {
                let msg = resp
                    .get("return_message")
                    .or_else(|| resp.get("returnMessage"))
                    .and_then(|v| v.as_str())
                    .unwrap_or("create_share_link failed");
                return Err(CoreError::Server {
                    code: ret_code,
                    message: format!("create_share_link failed: {msg}"),
                });
            }
            let result = resp.get("result").unwrap_or(&resp);
            let share_id = result
                .get("shareId")
                .or_else(|| result.get("share_id"))
                .or_else(|| result.get("id"))
                .and_then(|v| v.as_str())
                .map(String::from);

            // Apply optional password / expiration via PUT {share_base}/api/shares/{shareId}
            if (clean_pwd.is_some() || clean_days.is_some()) && share_id.is_some() {
                if let Some(ref sid) = share_id {
                    let put_url = format!("{shares_url}/{sid}");
                    let mut update_form: Vec<(&str, String)> = vec![
                        ("token", session.token.clone()),
                        ("api_version", "4".to_string()),
                        ("readCountSet", "100000000".to_string()),
                    ];
                    if let Some(pwd) = clean_pwd {
                        update_form.push(("password", pwd.to_string()));
                    }
                    if let Some(days) = clean_days {
                        let now_secs = std::time::SystemTime::now()
                            .duration_since(std::time::UNIX_EPOCH)
                            .unwrap_or_default()
                            .as_secs();
                        let exp_secs = now_secs.saturating_add(u64::from(days) * 86_400);
                        update_form.push(("expiredAt", Self::format_iso8601_utc(exp_secs)));
                        update_form.push(("expiredDaysSet", days.to_string()));
                    } else {
                        update_form.push(("expiredDaysSet", "100000000".to_string()));
                    }
                    let put_resp: serde_json::Value = self
                        .current_client()
                        .put(&put_url)
                        .header("X-Wiz-Token", &session.token)
                        .form(&update_form)
                        .send()
                        .await?
                        .error_for_status()?
                        .json()
                        .await?;
                    let put_code = put_resp
                        .get("return_code")
                        .or_else(|| put_resp.get("returnCode"))
                        .and_then(|v| v.as_i64())
                        .unwrap_or(200);
                    if put_code != 200 {
                        let msg = put_resp
                            .get("return_message")
                            .or_else(|| put_resp.get("returnMessage"))
                            .and_then(|v| v.as_str())
                            .unwrap_or("update share options failed");
                        return Err(CoreError::Server {
                            code: put_code,
                            message: format!("create_share_link options failed: {msg}"),
                        });
                    }
                }
            }

            let raw_share_url = result
                .get("shareUrl")
                .or_else(|| result.get("shareLink"))
                .or_else(|| result.get("share_url"))
                .or_else(|| result.get("url"))
                .or_else(|| result.get("link"))
                .and_then(|v| v.as_str());
            let share_url =
                Self::normalize_share_url(server_base, &share_base, raw_share_url, share_id.as_deref())
                    .ok_or_else(|| CoreError::Server {
                        code: 500,
                        message: "create_share_link: server response missing shareUrl/shareId".to_string(),
                    })?;

            let effective_pwd = clean_pwd
                .map(String::from)
                .or_else(|| {
                    result
                        .get("password")
                        .and_then(|v| v.as_str())
                        .filter(|s| !s.is_empty())
                        .map(String::from)
                });
            return Ok(ShareLinkInfo {
                kb_id: kb.kb_id.clone(),
                note_id: note_id.to_string(),
                share_id,
                share_url,
                password: effective_pwd,
                expire_days: clean_days,
                fallback_web_url: Some(fallback_web_url),
            });
        }

        // 2. Fallback for custom/extended WizServer exposing `/ks/share/create/{kb}/{doc}`
        let url = format!("{kb_base}/ks/share/create/{}/{}", kb.kb_id, note_id);
        let mut payload = serde_json::Map::new();
        payload.insert("kbGuid".to_string(), serde_json::Value::String(kb.kb_id.clone()));
        payload.insert("docGuid".to_string(), serde_json::Value::String(note_id.to_string()));
        if let Some(pwd) = clean_pwd {
            payload.insert("password".to_string(), serde_json::Value::String(pwd.to_string()));
        }
        if let Some(days) = clean_days {
            payload.insert("expireDays".to_string(), serde_json::Value::from(days));
        }

        let resp: serde_json::Value = self
            .current_client()
            .post(&url)
            .header("X-Wiz-Token", &session.token)
            .json(&serde_json::Value::Object(payload))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "create_share_link failed")?;

        let result = resp.get("result").unwrap_or(&resp);
        let share_id = result
            .get("shareId")
            .or_else(|| result.get("share_id"))
            .or_else(|| result.get("id"))
            .and_then(|v| v.as_str())
            .map(String::from);
        let raw_share_url = result
            .get("shareUrl")
            .or_else(|| result.get("shareLink"))
            .or_else(|| result.get("share_url"))
            .or_else(|| result.get("url"))
            .or_else(|| result.get("link"))
            .and_then(|v| v.as_str());
        let share_url =
            Self::normalize_share_url(server_base, &share_base, raw_share_url, share_id.as_deref())
                .ok_or_else(|| CoreError::Server {
                    code: 500,
                    message: "create_share_link: server response missing shareLink/shareId".to_string(),
                })?;

        Ok(ShareLinkInfo {
            kb_id: kb.kb_id.clone(),
            note_id: note_id.to_string(),
            share_id,
            share_url,
            password: clean_pwd.map(String::from),
            expire_days: clean_days,
            fallback_web_url: Some(fallback_web_url),
        })
    }

    async fn revoke_share_link(
        &self,
        session: &Session,
        kb: &RemoteKb,
        note_id: &str,
        share_id: Option<&str>,
    ) -> CoreResult<()> {
        let server_base = session.server_url.trim_end_matches('/');
        if let Some(sid) = share_id.map(str::trim).filter(|s| !s.is_empty()) {
            let share_base = self.discover_share_base(server_base).await;
            let del_url = format!("{share_base}/api/shares/{sid}");
            let del_resp = self
                .current_client()
                .delete(&del_url)
                .header("X-Wiz-Token", &session.token)
                .query(&[("token", session.token.as_str()), ("api_version", "4")])
                .send()
                .await?;
            if del_resp.status() != reqwest::StatusCode::NOT_FOUND
                && del_resp.status() != reqwest::StatusCode::METHOD_NOT_ALLOWED
            {
                let resp: serde_json::Value = del_resp.error_for_status()?.json().await?;
                let ret_code = resp
                    .get("return_code")
                    .or_else(|| resp.get("returnCode"))
                    .and_then(|v| v.as_i64())
                    .unwrap_or(200);
                if ret_code != 200 {
                    let msg = resp
                        .get("return_message")
                        .or_else(|| resp.get("returnMessage"))
                        .and_then(|v| v.as_str())
                        .unwrap_or("revoke_share_link failed");
                    return Err(CoreError::Server {
                        code: ret_code,
                        message: format!("revoke_share_link failed: {msg}"),
                    });
                }
                return Ok(());
            }
        }

        let kb_base = Self::normalize_base(&kb.server_url);
        let url = format!("{kb_base}/ks/share/delete/{}/{}", kb.kb_id, note_id);
        let mut payload = serde_json::Map::new();
        payload.insert("kbGuid".to_string(), serde_json::Value::String(kb.kb_id.clone()));
        payload.insert("docGuid".to_string(), serde_json::Value::String(note_id.to_string()));
        if let Some(sid) = share_id.map(str::trim).filter(|s| !s.is_empty()) {
            payload.insert("shareId".to_string(), serde_json::Value::String(sid.to_string()));
        }
        let resp: serde_json::Value = self
            .current_client()
            .post(&url)
            .header("X-Wiz-Token", &session.token)
            .json(&serde_json::Value::Object(payload))
            .send()
            .await?
            .error_for_status()?
            .json()
            .await?;
        Self::ensure_wiz_ok(&resp, "revoke_share_link failed")?;
        Ok(())
    }
}
