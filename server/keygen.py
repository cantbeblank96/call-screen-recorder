"""Generate an ECDSA P-256 keypair for offline-verifiable CallScreenRecorder license tokens."""

import base64
from pathlib import Path
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec


def main() -> None:
    out_dir = Path("keys")
    out_dir.mkdir(exist_ok=True)

    private_key = ec.generate_private_key(ec.SECP256R1())
    priv_pem = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )
    pub_der = private_key.public_key().public_bytes(
        encoding=serialization.Encoding.DER,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )

    priv_path = out_dir / "ecdsa_private.pem"
    pub_b64 = base64.b64encode(pub_der).decode("ascii")

    priv_path.write_bytes(priv_pem)
    (out_dir / "ecdsa_public_spki.b64").write_text(pub_b64, encoding="utf-8")

    print(f"Private key saved to: {priv_path.resolve()} (KEEP SECRET! Put on server only)")
    print("Public key (Base64 SPKI) — paste into SponsorConfig.PUBLIC_KEY_SPKI_B64 in Android app:")
    print(pub_b64)


if __name__ == "__main__":
    main()
