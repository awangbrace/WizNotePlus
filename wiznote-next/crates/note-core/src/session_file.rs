use serde::Deserialize;

use crate::models::Session;

/// On-disk session. The auth token is intentionally absent so `session.json`
/// can stay next to the SQLite file without holding a credential.
#[derive(Debug, Clone)]
pub struct DiskSession {
    pub session: Session,
    pub tls_ca_pem: Option<String>,
    pub trust_self_signed: bool,
    pub tls_allow_fingerprint: Option<String>,
    /// Token found in an older file. Caller should move it to the OS keyring
    /// and rewrite the file with [`encode_disk_session`].
    pub legacy_token: Option<String>,
}

#[derive(serde::Serialize)]
struct DiskBody<'a> {
    account_id: &'a str,
    user_id: &'a str,
    server_url: &'a str,
    personal_kb_id: &'a str,
    personal_kb_server: &'a str,
}

#[derive(serde::Serialize)]
struct DiskFile<'a> {
    session: DiskBody<'a>,
    tls_ca_pem: Option<&'a str>,
    trust_self_signed: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    tls_allow_fingerprint: Option<&'a str>,
}

#[derive(Deserialize)]
struct RawBody {
    account_id: String,
    user_id: String,
    server_url: String,
    personal_kb_id: String,
    personal_kb_server: String,
    #[serde(default)]
    token: String,
}

#[derive(Deserialize)]
struct RawFile {
    session: RawBody,
    #[serde(default)]
    tls_ca_pem: Option<String>,
    #[serde(default)]
    trust_self_signed: bool,
    #[serde(default)]
    tls_allow_fingerprint: Option<String>,
}

pub fn encode_disk_session(
    session: &Session,
    tls_ca_pem: Option<&str>,
    trust_self_signed: bool,
) -> Result<String, serde_json::Error> {
    encode_disk_session_with_tls(session, tls_ca_pem, trust_self_signed, None)
}

pub fn encode_disk_session_with_tls(
    session: &Session,
    tls_ca_pem: Option<&str>,
    trust_self_signed: bool,
    tls_allow_fingerprint: Option<&str>,
) -> Result<String, serde_json::Error> {
    let file = DiskFile {
        session: DiskBody {
            account_id: &session.account_id,
            user_id: &session.user_id,
            server_url: &session.server_url,
            personal_kb_id: &session.personal_kb_id,
            personal_kb_server: &session.personal_kb_server,
        },
        tls_ca_pem,
        trust_self_signed,
        tls_allow_fingerprint: tls_allow_fingerprint.map(str::trim).filter(|s| !s.is_empty()),
    };
    serde_json::to_string_pretty(&file)
}

pub fn decode_disk_session(raw: &str) -> Result<DiskSession, serde_json::Error> {
    let raw_file: RawFile = serde_json::from_str(raw)?;
    let legacy_token = if raw_file.session.token.is_empty() {
        None
    } else {
        Some(raw_file.session.token)
    };
    Ok(DiskSession {
        session: Session {
            account_id: raw_file.session.account_id,
            user_id: raw_file.session.user_id,
            server_url: raw_file.session.server_url,
            personal_kb_id: raw_file.session.personal_kb_id,
            personal_kb_server: raw_file.session.personal_kb_server,
            token: String::new(),
        },
        tls_ca_pem: raw_file.tls_ca_pem,
        trust_self_signed: raw_file.trust_self_signed,
        tls_allow_fingerprint: raw_file
            .tls_allow_fingerprint
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty()),
        legacy_token,
    })
}

/// Saved account metadata. The token stays in the OS keyring, keyed by `account_id`.
#[derive(Debug, Clone, PartialEq, Eq, serde::Serialize, Deserialize)]
pub struct SavedAccount {
    pub account_id: String,
    pub user_id: String,
    pub server_url: String,
    pub personal_kb_id: String,
    pub personal_kb_server: String,
    #[serde(default)]
    pub tls_ca_pem: Option<String>,
    #[serde(default)]
    pub trust_self_signed: bool,
    #[serde(default)]
    pub tls_allow_fingerprint: Option<String>,
}

pub fn encode_account_index(accounts: &[SavedAccount]) -> Result<String, serde_json::Error> {
    serde_json::to_string_pretty(accounts)
}

pub fn decode_account_index(raw: &str) -> Result<Vec<SavedAccount>, serde_json::Error> {
    if raw.trim().is_empty() {
        return Ok(Vec::new());
    }
    serde_json::from_str(raw)
}

pub fn upsert_saved_account(accounts: &mut Vec<SavedAccount>, account: SavedAccount) {
    if let Some(existing) = accounts.iter_mut().find(|a| a.account_id == account.account_id) {
        *existing = account;
    } else {
        accounts.push(account);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> Session {
        Session {
            account_id: "https://wiz.local::alice".into(),
            user_id: "alice".into(),
            server_url: "https://wiz.local".into(),
            personal_kb_id: "kb-1".into(),
            personal_kb_server: "https://wiz.local".into(),
            token: "super-secret-token".into(),
        }
    }

    #[test]
    fn ipc_session_keeps_token() {
        let value = serde_json::to_value(sample()).unwrap();
        assert_eq!(value["token"], "super-secret-token");
    }

    #[test]
    fn disk_json_omits_token_and_roundtrips_metadata() {
        let session = sample();
        let json = encode_disk_session(&session, Some("PEM"), true).unwrap();
        assert!(!json.contains("super-secret-token"));
        assert!(!json.contains("\"token\""));
        let loaded = decode_disk_session(&json).unwrap();
        assert_eq!(loaded.session.account_id, session.account_id);
        assert_eq!(loaded.session.user_id, session.user_id);
        assert_eq!(loaded.session.personal_kb_id, session.personal_kb_id);
        assert_eq!(loaded.tls_ca_pem.as_deref(), Some("PEM"));
        assert!(loaded.trust_self_signed);
        assert!(loaded.session.token.is_empty());
        assert!(loaded.legacy_token.is_none());
    }

    #[test]
    fn legacy_file_with_token_is_extracted_and_missing_token_still_loads() {
        let legacy = r#"{
            "session": {
                "account_id": "acc",
                "user_id": "bob",
                "server_url": "https://wiz.local",
                "personal_kb_id": "kb",
                "personal_kb_server": "https://wiz.local",
                "token": "old-token"
            },
            "tls_ca_pem": null,
            "trust_self_signed": false
        }"#;
        let loaded = decode_disk_session(legacy).unwrap();
        assert_eq!(loaded.legacy_token.as_deref(), Some("old-token"));
        assert!(loaded.session.token.is_empty());
        assert_eq!(loaded.session.user_id, "bob");

        let current = r#"{
            "session": {
                "account_id": "acc",
                "user_id": "bob",
                "server_url": "https://wiz.local",
                "personal_kb_id": "kb",
                "personal_kb_server": "https://wiz.local"
            }
        }"#;
        let loaded = decode_disk_session(current).unwrap();
        assert!(loaded.legacy_token.is_none());
        assert!(!loaded.trust_self_signed);
    }

    #[test]
    fn account_index_roundtrip_upserts_without_token() {
        let mut accounts = Vec::new();
        upsert_saved_account(
            &mut accounts,
            SavedAccount {
                account_id: "https://wiz.local::alice".into(),
                user_id: "alice".into(),
                server_url: "https://wiz.local".into(),
                personal_kb_id: "kb-1".into(),
                personal_kb_server: "https://wiz.local".into(),
                tls_ca_pem: None,
                trust_self_signed: true,
                tls_allow_fingerprint: None,
            },
        );
        upsert_saved_account(
            &mut accounts,
            SavedAccount {
                account_id: "https://wiz.local::alice".into(),
                user_id: "alice".into(),
                server_url: "https://wiz.local".into(),
                personal_kb_id: "kb-2".into(),
                personal_kb_server: "https://wiz.local".into(),
                tls_ca_pem: Some("PEM".into()),
                trust_self_signed: true,
                tls_allow_fingerprint: Some("aa:bb".into()),
            },
        );
        assert_eq!(accounts.len(), 1);
        assert_eq!(accounts[0].personal_kb_id, "kb-2");
        let json = encode_account_index(&accounts).unwrap();
        assert!(!json.contains("token"));
        let decoded = decode_account_index(&json).unwrap();
        assert_eq!(decoded, accounts);
    }
}
