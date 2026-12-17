"""Build the unpacked AI Studio bridge using the local gateway's settings."""
import argparse
import ast
import json
import os
import re
from tempfile import NamedTemporaryFile
from pathlib import Path

SOURCE = Path(__file__).resolve().parent
SHARED = "  // Shared DOM engine for the extension and the userscript."
DEFAULT_BASE = "http://127.0.0.1:8899"


def default_config():
    override = os.environ.get("AGENT_POCKET_CONFIG")
    if override:
        return Path(override).expanduser()
    return Path.home() / ".agent-pocket/gateway.json"


def loopback_base(value):
    match = isinstance(value, str) and re.fullmatch(
        r"http://(127\.0\.0\.1|localhost|\[::1\])(?::([0-9]{1,5}))?/?", value, re.I)
    if not match or (match[2] and not 1 <= int(match[2]) <= 65535):
        raise ValueError("Gateway base must be an HTTP loopback origin with a valid port")
    return value.lower().rstrip("/")


def configured_settings(path, gateway_base, studio_key):
    config = json.loads(path.read_text(encoding="utf-8-sig"))
    if not isinstance(config, dict):
        raise ValueError("Expected a JSON object in gateway configuration")
    if gateway_base is None:
        host = os.environ.get("AGENT_POCKET_HOST", config.get("host") or "127.0.0.1")
        if not isinstance(host, str):
            raise ValueError("Invalid gateway listen host")
        host = {"::": "[::1]", "::1": "[::1]", "0.0.0.0": "127.0.0.1"}.get(host, host)
        port = os.environ.get("AGENT_POCKET_PORT", config.get("port"))
        port = 8899 if port is None else port
        gateway_base = f"http://{host}:{port}"
    if studio_key is None:
        studio = config.get("aiStudio")
        if studio is None:
            studio = config.get("aiStudioBridge")
        studio_key = studio.get("browserKey") if isinstance(studio, dict) else None
    return gateway_base, studio_key


def installed_settings(directory):
    installed = (directory / "background.js").read_text(encoding="utf-8")
    settings = []
    for name in ("GATEWAY_BASE", "STUDIO_KEY"):
        matches = re.findall(rf"^const {name} = ([^\r\n]+);$", installed, re.MULTILINE)
        if len(matches) != 1:
            raise ValueError(f"Expected a single installed {name} declaration")
        try:
            value = (ast.literal_eval(matches[0]) if matches[0].startswith("'") else json.loads(matches[0]))
        except (ValueError, SyntaxError):
            raise ValueError(f"Invalid installed {name} declaration") from None
        if not isinstance(value, str):
            raise ValueError(f"Invalid installed {name} declaration")
        settings.append(value)

    return settings


def build(directory=None, *, bootstrap=False, upgrade=False, gateway_config=None, gateway_base=None, studio_key=None):
    config_path = Path(gateway_config) if gateway_config is not None else default_config()
    explicit_directory = directory is not None
    directory = Path(directory) if explicit_directory else config_path.parent / "extensions" / "ai-studio-bridge"
    if directory.resolve() == SOURCE:
        raise ValueError("Choose an installation directory separate from the extension sources")
    legacy = upgrade or (explicit_directory and (directory / "background.js").is_file()
                         and gateway_config is None and gateway_base is None and studio_key is None)
    if bootstrap:
        if directory.exists() and any(directory.iterdir()):
            raise ValueError("Bootstrap requires an empty destination")
        if gateway_base is None:
            gateway_base = DEFAULT_BASE
        if studio_key is None:
            studio_key = ""
    elif legacy:
        old_base, old_key = installed_settings(directory)
        gateway_base = old_base if gateway_base is None else gateway_base
        studio_key = old_key if studio_key is None else studio_key
    elif gateway_config is not None or studio_key is None or (gateway_base is None and config_path.is_file()):
        gateway_base, studio_key = configured_settings(config_path, gateway_base, studio_key)
    else:
        gateway_base = DEFAULT_BASE if gateway_base is None else gateway_base

    gateway_base = loopback_base(gateway_base)
    if not isinstance(studio_key, str) or (not (bootstrap or legacy) and len(studio_key) < 32):
        raise ValueError("Configure aiStudio.browserKey with at least 32 characters")
    if studio_key.strip() != studio_key or re.search(r"[^\x20-\x7e\x80-\xff]", studio_key):
        raise ValueError("Studio key must be usable as an HTTP header")
    declarations = [f"const GATEWAY_BASE = {json.dumps(gateway_base)};", f"const STUDIO_KEY = {json.dumps(studio_key)};"]

    userscript = (SOURCE.parent / "ai-studio-browser.user.js").read_text(encoding="utf-8")
    content = (SOURCE / "content-bootstrap.js").read_text(encoding="utf-8")
    if userscript.count(SHARED) != 1 or content.count(SHARED) != 1:
        raise ValueError("Cannot locate the shared DOM engine")
    manifest = json.loads((SOURCE / "manifest.json").read_text(encoding="utf-8"))
    manifest["host_permissions"].insert(0, gateway_base + "/*")
    files = {
        "background.js": "\n".join(declarations) + "\n\n" + (SOURCE / "worker.js").read_text(encoding="utf-8"),
        "content.js": content.split(SHARED)[0] + SHARED + userscript.split(SHARED)[1],
        "page-mirror.js": (SOURCE / "page-mirror.js").read_text(encoding="utf-8"),
        "manifest.json": json.dumps(manifest, ensure_ascii=False, indent=2) + "\n",
    }
    directory.mkdir(parents=True, exist_ok=True)
    for name, content in files.items():
        target = directory / name
        output = NamedTemporaryFile(dir=directory, delete=False)
        temporary = Path(output.name)
        try:
            with output:
                output.write(content.encode("utf-8"))
            temporary.replace(target)
        finally:
            temporary.unlink(missing_ok=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--bootstrap", action="store_true", help="Generate an empty-key first installation")
    modes.add_argument("--upgrade", action="store_true", help="Preserve installed settings")
    modes.add_argument("--from-gateway-config", type=Path, help="Read gateway.json and generate or refresh the installation")
    parser.add_argument("--gateway-base", help="Override the HTTP loopback gateway origin")
    parser.add_argument("--studio-key", help="Override the bridge key locally")
    parser.add_argument("directory", type=Path, nargs="?", help="Default: extensions/ai-studio-bridge next to gateway.json")
    args = parser.parse_args()
    try:
        build(args.directory, bootstrap=args.bootstrap, upgrade=args.upgrade, gateway_config=args.from_gateway_config,
              gateway_base=args.gateway_base, studio_key=args.studio_key)
    except (OSError, ValueError) as error:
        parser.exit(1, f"{error}\n")
