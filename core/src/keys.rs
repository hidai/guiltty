//! The app's own SSH key pair.
//!
//! The private key leaves this module as OpenSSH PEM text. The Android side encrypts it
//! with a key from Android Keystore before it is written to storage.

use anyhow::Context;
use russh::keys::ssh_key::LineEnding;
use russh::keys::{Algorithm, HashAlg, PrivateKey, PublicKey};
use zeroize::Zeroizing;

/// Makes a new Ed25519 key pair. Returns the private key in OpenSSH format, without
/// a passphrase.
pub fn generate_ed25519(comment: &str) -> anyhow::Result<Zeroizing<String>> {
    let mut key = PrivateKey::random(&mut rand::rng(), Algorithm::Ed25519).context("key generation failed")?;
    key.set_comment(comment);
    key.to_openssh(LineEnding::LF).context("key encoding failed")
}

/// The public key line for `authorized_keys`, for example "ssh-ed25519 AAAA... comment".
pub fn public_key_line(private_pem: &str) -> anyhow::Result<String> {
    let key = PrivateKey::from_openssh(private_pem).context("invalid private key")?;
    key.public_key().to_openssh().context("key encoding failed")
}

/// For example "ED25519 SHA256:abc...", the same form as OpenSSH shows.
pub fn fingerprint(public_line: &str) -> anyhow::Result<String> {
    let key = PublicKey::from_openssh(public_line).context("invalid public key")?;
    Ok(format!("{} {}", key_type_label(&key.algorithm()), key.fingerprint(HashAlg::Sha256)))
}

/// Key type as OpenSSH shows it, for example "ED25519".
pub fn key_type_label(alg: &Algorithm) -> String {
    match alg {
        Algorithm::Ed25519 => "ED25519".into(),
        Algorithm::Rsa { .. } => "RSA".into(),
        Algorithm::Ecdsa { .. } => "ECDSA".into(),
        other => other.as_str().to_uppercase(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn generate_and_read_back() {
        let pem = generate_ed25519("test@device").unwrap();
        assert!(pem.starts_with("-----BEGIN OPENSSH PRIVATE KEY-----"));
        let public = public_key_line(&pem).unwrap();
        assert!(public.starts_with("ssh-ed25519 AAAA"), "{public}");
        assert!(public.ends_with(" test@device"), "{public}");
        assert!(fingerprint(&public).unwrap().starts_with("ED25519 SHA256:"));
        // Two keys are never the same.
        assert_ne!(*pem, *generate_ed25519("test@device").unwrap());
    }
}
