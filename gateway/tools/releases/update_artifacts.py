"""Create signed optional update offers from immutable signed APKs."""
import argparse
from base64 import urlsafe_b64decode, urlsafe_b64encode
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import re
import time
from zipfile import ZipFile

MAX_APK = 200 * 1024 * 1024
PACKAGE = "com.pocketcove.app"
FORMAT = "bsdiff40-v1"

def encoded(data):
    return urlsafe_b64encode(data).rstrip(b"=").decode("ascii")

def decoded(text):
    return urlsafe_b64decode(text + "=" * (-len(text) % 4))

def serialized(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":")).encode("utf-8")

def ecdsa_hash(key):
    from cryptography.hazmat.primitives import hashes
    size = getattr(key, "key_size", 256)
    if size >= 384:
        return hashes.SHA384()
    if size >= 256:
        return hashes.SHA256()
    raise ValueError(f"Unsupported EC key size: {size}")

def signed(private, value):
    from cryptography.hazmat.primitives.asymmetric import ec
    payload = serialized(value)
    return {"payload": encoded(payload), "signature": encoded(private.sign(payload, ec.ECDSA(ecdsa_hash(private))))}

def verify_envelope(public, envelope):
    from cryptography.hazmat.primitives.asymmetric import ec
    payload = decoded(envelope["payload"])
    public.verify(decoded(envelope["signature"]), payload, ec.ECDSA(ecdsa_hash(public)))
    return json.loads(payload)

def root_key_lines(raw_text):
    return [line.strip() for line in raw_text.splitlines() if line.strip()]

def release_directory(base, channel):
    if channel == "stable":
        return base
    if channel == "dev":
        return base / "dev"
    raise ValueError("Unknown release channel")


def load_key(directory, channel="stable"):
    from cryptography.hazmat.primitives import serialization
    leaf = serialization.load_pem_private_key((directory / "publisher.pem").read_bytes(), password=None)
    root = serialization.load_der_public_key(decoded((directory / "root.txt").read_text().strip()))
    envelope = json.loads((directory / "grant.json").read_text(encoding="utf-8"))
    grant = verify_envelope(root, envelope)
    key = encoded(leaf.public_key().public_bytes(serialization.Encoding.DER,
                                                 serialization.PublicFormat.SubjectPublicKeyInfo))
    expires = datetime.fromisoformat(grant["expiresAt"]).timestamp()
    if (grant["schema"], grant["packageName"], grant["channel"], grant["publicKey"]) != (1, PACKAGE, channel, key):
        raise ValueError("Publisher grant does not authorize this key or channel")
    if expires <= time.time():
        raise ValueError("Publisher grant has expired")
    return leaf, envelope, grant

def authorize(root_file, publisher, expires_at, first_version, last_version, channel="stable"):
    from cryptography.hazmat.primitives import serialization
    if channel not in ("stable", "dev"):
        raise ValueError("Unknown publisher channel")
    grant_file = publisher / "grant.json"
    if grant_file.exists():
        existing = json.loads(decoded(json.loads(grant_file.read_bytes())["payload"]))
        if existing.get("channel") != channel:
            raise ValueError("Use a separate publisher directory for each channel")
    root = serialization.load_pem_private_key(root_file.read_bytes(), password=None)
    leaf = serialization.load_pem_private_key((publisher / "publisher.pem").read_bytes(), password=None)
    public = lambda key: encoded(key.public_key().public_bytes(serialization.Encoding.DER,
                                                               serialization.PublicFormat.SubjectPublicKeyInfo))
    grant = signed(root, {"schema": 1, "packageName": PACKAGE, "channel": channel,
                          "publicKey": public(leaf), "firstVersion": first_version,
                          "lastVersion": last_version, "expiresAt": expires_at})
    (publisher / "root.txt").write_text(public(root) + "\n", encoding="ascii")
    (publisher / "grant.json").write_bytes(serialized(grant) + b"\n")

def make_offer(directory, target_path, record, signer_directory, base_count, write_atomic, *, channel="stable"):
    leaf, grant, constraints = load_key(signer_directory, channel)
    suffix = "?channel=dev" if channel == "dev" else ""
    with ZipFile(target_path) as apk:
        path = "assets/agent-pocket-update-root.txt"
        if channel == "dev" and path not in apk.namelist():
            raise ValueError("Dev APK lacks its update trust root")
        if path in apk.namelist():
            apk_roots = set(root_key_lines(apk.read(path).decode("ascii")))
            signer_root = (signer_directory / "root.txt").read_text(encoding="ascii").strip()
            if signer_root not in apk_roots:
                raise ValueError("APK trust root differs from the publisher grant")
    version = record["versionCode"]
    if not constraints["firstVersion"] <= version <= constraints["lastVersion"]:
        raise ValueError("Target version is outside the publisher grant")
    target = target_path.read_bytes()
    if not 0 < len(target) <= MAX_APK:
        raise ValueError("Target APK exceeds the update limit")
    deltas = []
    candidates = sorted((int(p.stem), p) for p in directory.glob("*.json")
                        if re.fullmatch(r"[1-9]\d{0,9}", p.stem) and int(p.stem) < version)
    for base_version, metadata in reversed(candidates[-base_count:]):
        prev = json.loads(metadata.read_text(encoding="utf-8"))
        base_file = directory / f"{base_version}.apk"
        if (prev.get("channel", "stable") != channel or prev.get("packageName") != PACKAGE or prev.get("versionCode") != base_version
                or prev.get("signerSha256") != record["signerSha256"] or not base_file.is_file()
                or not 0 < base_file.stat().st_size <= MAX_APK):
            continue
        base = base_file.read_bytes()
        base_hash = hashlib.sha256(base).hexdigest()
        if base_hash != prev.get("sha256") or len(base) != prev.get("bytes"):
            continue
        import bsdiff4
        patch = bsdiff4.diff(base, target)
        if len(patch) * 10 >= len(target) * 7:
            continue
        if bsdiff4.patch(base, patch) != target:
            raise ValueError("Delta failed to reconstruct the signed APK")
        patch_hash = hashlib.sha256(patch).hexdigest()
        write_atomic(directory / f"{version}.{patch_hash}.bsdiff", patch)
        deltas.append({"format": FORMAT, "baseVersionCode": base_version, "baseSha256": base_hash,
                       "bytes": len(patch), "sha256": patch_hash,
                       "downloadPath": f"/api/app/updates/{version}/delta/{patch_hash}{suffix}"})
    descriptor = {**record, "schema": 1, "channel": channel,
                  "downloadPath": f"/api/app/updates/{version}/apk{suffix}", "deltas": deltas}
    return deltas, {"grant": grant, "release": signed(leaf, descriptor)}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--channel", choices=("stable", "dev"), default="stable")
    parser.add_argument("--root-private", type=Path)
    parser.add_argument("--publisher", type=Path)
    parser.add_argument("--first-version", type=int)
    parser.add_argument("--last-version", type=int)
    parser.add_argument("--expires-at")
    parser.add_argument("--new-key", type=Path, help="Create a private EC key (default P-384) in an existing protected directory")
    parser.add_argument("--curve", choices=("p384", "p256"), default="p384", help="Elliptic curve for --new-key (default: p384)")
    args = parser.parse_args()
    if args.new_key is not None:
        if any(value is not None for value in (args.root_private, args.publisher, args.first_version, args.last_version, args.expires_at)):
            parser.error("Create keys separately from issuing publisher grants")
        from cryptography.hazmat.primitives import serialization
        from cryptography.hazmat.primitives.asymmetric import ec
        curve = ec.SECP384R1() if args.curve == "p384" else ec.SECP256R1()
        key = ec.generate_private_key(curve)
        with args.new_key.open("xb") as file:
            file.write(key.private_bytes(serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
                                         serialization.NoEncryption()))
        return
    if None in (args.root_private, args.publisher, args.first_version, args.last_version, args.expires_at):
        parser.error("Provide all five publisher grant options")
    if not 0 < args.first_version <= args.last_version:
        parser.error("Choose a valid version interval")
    expiry = datetime.fromisoformat(args.expires_at)
    if expiry.tzinfo is None or expiry <= datetime.now(timezone.utc):
        parser.error("Choose a future expiry with explicit time zone")
    authorize(args.root_private, args.publisher, expiry.isoformat(), args.first_version, args.last_version, args.channel)

if __name__ == "__main__":
    main()
