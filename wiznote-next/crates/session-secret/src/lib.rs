//! Desktop session token storage.
//!
//! The token is kept in the OS keyring (macOS Keychain, Windows Credential
//! Manager, Linux Secret Service). `session.json` must not contain it.

const SERVICE: &str = "wiznote-next";

fn entry(account_id: &str) -> Result<keyring::Entry, String> {
    keyring::Entry::new(SERVICE, account_id).map_err(|err| err.to_string())
}

pub fn store_token(account_id: &str, token: &str) -> Result<(), String> {
    if account_id.is_empty() || token.is_empty() {
        return Err("refusing to store an empty session token".into());
    }
    entry(account_id)?
        .set_password(token)
        .map_err(|err| err.to_string())
}

pub fn load_token(account_id: &str) -> Result<Option<String>, String> {
    if account_id.is_empty() {
        return Ok(None);
    }
    match entry(account_id)?.get_password() {
        Ok(token) if token.is_empty() => Ok(None),
        Ok(token) => Ok(Some(token)),
        Err(keyring::Error::NoEntry) => Ok(None),
        Err(err) => Err(err.to_string()),
    }
}

pub fn delete_token(account_id: &str) -> Result<(), String> {
    if account_id.is_empty() {
        return Ok(());
    }
    match entry(account_id)?.delete_credential() {
        Ok(()) | Err(keyring::Error::NoEntry) => Ok(()),
        Err(err) => Err(err.to_string()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use keyring::credential::{CredentialApi, CredentialBuilderApi, CredentialPersistence};
    use std::collections::HashMap;
    use std::sync::{Mutex, Once};

    /// Process-wide store keyed by (service, user). This matches Keychain,
    /// WinCred, and Secret Service: a new `Entry` for the same account sees
    /// the previous password. The crate's built-in mock does not.
    static STORE: Mutex<Option<HashMap<(String, String), String>>> = Mutex::new(None);

    struct MapCredential {
        service: String,
        user: String,
    }

    impl CredentialApi for MapCredential {
        fn set_secret(&self, secret: &[u8]) -> keyring::Result<()> {
            let text = String::from_utf8(secret.to_vec())
                .map_err(|err| keyring::Error::BadEncoding(err.into_bytes()))?;
            STORE
                .lock()
                .expect("store")
                .get_or_insert_with(HashMap::new)
                .insert((self.service.clone(), self.user.clone()), text);
            Ok(())
        }

        fn get_secret(&self) -> keyring::Result<Vec<u8>> {
            STORE
                .lock()
                .expect("store")
                .as_ref()
                .and_then(|map| map.get(&(self.service.clone(), self.user.clone())).cloned())
                .map(|text| text.into_bytes())
                .ok_or(keyring::Error::NoEntry)
        }

        fn delete_credential(&self) -> keyring::Result<()> {
            match STORE
                .lock()
                .expect("store")
                .get_or_insert_with(HashMap::new)
                .remove(&(self.service.clone(), self.user.clone()))
            {
                Some(_) => Ok(()),
                None => Err(keyring::Error::NoEntry),
            }
        }

        fn as_any(&self) -> &dyn std::any::Any {
            self
        }

        fn debug_fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
            write!(f, "MapCredential({}, {})", self.service, self.user)
        }
    }

    #[derive(Debug)]
    struct MapBuilder;

    impl CredentialBuilderApi for MapBuilder {
        fn build(
            &self,
            _target: Option<&str>,
            service: &str,
            user: &str,
        ) -> keyring::Result<Box<keyring::Credential>> {
            assert_eq!(service, SERVICE);
            Ok(Box::new(MapCredential {
                service: service.to_string(),
                user: user.to_string(),
            }))
        }

        fn as_any(&self) -> &dyn std::any::Any {
            self
        }

        fn persistence(&self) -> CredentialPersistence {
            CredentialPersistence::UntilDelete
        }
    }

    fn install() {
        static ONCE: Once = Once::new();
        ONCE.call_once(|| {
            keyring::set_default_credential_builder(Box::new(MapBuilder));
        });
    }

    #[test]
    fn roundtrip_is_visible_to_a_new_entry() {
        install();
        let account = "https://wiz.local::alice-roundtrip";
        store_token(account, "tok-1").unwrap();
        assert_eq!(load_token(account).unwrap().as_deref(), Some("tok-1"));
        store_token(account, "tok-2").unwrap();
        assert_eq!(load_token(account).unwrap().as_deref(), Some("tok-2"));
        delete_token(account).unwrap();
        assert_eq!(load_token(account).unwrap(), None);
        delete_token(account).unwrap();
    }

    #[test]
    fn accounts_are_isolated_and_empty_inputs_are_refused() {
        install();
        let alice = "https://wiz.local::alice-iso";
        let bob = "https://wiz.local::bob-iso";
        store_token(alice, "alice-token").unwrap();
        assert_eq!(load_token(bob).unwrap(), None);
        assert!(store_token("", "tok").is_err());
        assert!(store_token(alice, "").is_err());
        assert_eq!(load_token("").unwrap(), None);
        assert!(delete_token("").is_ok());
        assert_eq!(load_token(alice).unwrap().as_deref(), Some("alice-token"));
        delete_token(alice).unwrap();
    }
}
