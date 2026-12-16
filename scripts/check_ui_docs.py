"""Check the project document index, interaction inventory and UI craft references."""
from collections import Counter, defaultdict
from functools import cache
import json
from pathlib import Path
import re
import sys
from urllib.parse import unquote, urlsplit

try:
    from sync_architecture import FENCE, LINK
except ImportError:
    FENCE = re.compile(r"^\s*(`{3,}|~{3,})")
    LINK = re.compile(r"(?P<code>`[^`]+`)|!?\[[^\]]*\]\((?P<url>[^)\s]+)(?:\s+\"[^\"]*\")?\)")

ROOT = Path(__file__).resolve().parents[1]
SKILL = Path("skills/agentpocket-ui-craft")
OSS_SKILL = Path("skills/pocket-cove-ui-craft")
INVENTORY = Path("docs/interaction-inventory.md")
INTERACTION_MAP = Path("docs/interaction-code-map.json")
KOTLIN_ROOT = Path("android-compose")
KOTLIN = Path("android-compose/app/src/main/kotlin/com/lumi/agentpocket")
# The original seven published ranges. New IDs are checked for uniqueness and counted automatically.
BASELINE = {"H": 8, "S": 7, "R": 15, "C": 14, "P": 16, "F": 8, "T": 12}
ROW = re.compile(r"^\|\s*([A-Z]\d{2,})\b")
KT_REF = re.compile(r"(?P<path>[\w./-]+\.kt)(?:[:：#](?P<symbol>[\w.]+))?$")
CODE = re.compile(r"`([^`]+)`")
DECL = re.compile(r"\b(?:class|interface|object|fun|val|var|typealias)\s+(?:<[\w ,:?.]+>\s*)?([\w.]+)")
JS_DECL = re.compile(
    r"(?:^|\n)\s*(?:export\s+)?(?:default\s+)?(?:async\s+)?(?:function|class|const|let|var)\s+([A-Za-z_$][\w$]*)"
)
PY_DECL = re.compile(r"(?:^|\n)\s*(?:async\s+)?(?:def|class)\s+([A-Za-z_]\w*)")
INTENT_MEMBER = re.compile(r"^\s*(?:data\s+)?(?:object|class)\s+([A-Za-z_]\w*)\b")


def markdown_lines(path):
    fence = ""
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        marker = FENCE.match(line)
        if fence:
            if line.strip().startswith(fence) and not line.strip().strip(fence[0]):
                fence = ""
        elif marker:
            fence = marker[1]
        else:
            yield number, line
    if fence:
        raise ValueError(f"{path}: unclosed code fence")


@cache
def anchors(path):
    found = set()
    for _, line in markdown_lines(path):
        found.update(re.findall(r"""<a\s+(?:id|name)=["']([^"']+)["']""", line))
        heading = re.match(r"^#{1,6}\s+(.+?)\s*#*\s*$", line)
        if heading:
            slug = re.sub(r"[^\w -]", "", heading[1].lower()).replace(" ", "-")
            name = slug
            index = 0
            while name in found:
                index += 1
                name = f"{slug}-{index}"
            found.add(name)
    return found


def check_inventory(lines):
    rows = Counter()
    errors = []
    group_counts = []
    group = ""
    total = None
    for number, line in lines:
        if match := re.search(r"当前共\s*\*\*(\d+)\s*项\*\*", line):
            total = int(match[1])
        if match := re.match(r"^## .+（(\d+) 项）", line):
            group_counts.append([number, int(match[1]), 0])
            group = ""
        if match := ROW.match(line):
            key = match[1]
            rows[key] += 1
            if rows[key] > 1:
                errors.append(f"{INVENTORY}:{number}: duplicate ID {key}")
            if group_counts:
                group_counts[-1][2] += 1
                group = group or key[0]
                if group != key[0]:
                    errors.append(f"{INVENTORY}:{number}: {key} in group {group}")
    if total is not None:
        for prefix, count in BASELINE.items():
            for index in range(1, count + 1):
                key = f"{prefix}{index:02}"
                if key not in rows:
                    errors.append(f"{INVENTORY}: missing ID {key}")
        for number, stated, actual in group_counts:
            if stated != actual:
                errors.append(f"{INVENTORY}:{number}: heading says {stated}, found {actual} rows")
        if total != sum(rows.values()):
            errors.append(f"{INVENTORY}: declared total {total}, found {sum(rows.values())} rows")
    elif not rows:
        errors.append(f"{INVENTORY}: no interaction rows found")
    return rows, errors


def source_refs(line):
    """Read named file citations and the adjacent symbol lists in the handbooks."""
    file = None
    end = 0
    for span in CODE.finditer(line):
        value = span[1]
        match = KT_REF.fullmatch(value)
        if match:
            file = match["path"]
            yield file, match["symbol"]
        elif (file and re.fullmatch(r"\s*(?:[:：、,，(（]|等常量、)?\s*", line[end:span.start()])
              and re.fullmatch(r"[A-Za-z_][\w.]*", value)):
            yield file, value
        else:
            file = None
        end = span.end()


@cache
def declarations(path):
    source = path.read_text(encoding="utf-8")
    # Check declarations instead of imports, usage, or symbols mentioned in comments and strings.
    source = re.sub(r'/\*[\s\S]*?\*/|//[^\n]*|"""[\s\S]*?"""|"(?:\\.|[^"\\\n])*"', " ", source)
    names = set(DECL.findall(source))
    return names | {name.rsplit(".", 1)[-1] for name in names}


@cache
def declared_symbols(path):
    suffix = path.suffix.lower()
    if suffix == ".kt":
        return declarations(path)
    source = path.read_text(encoding="utf-8")
    if suffix in {".mjs", ".js", ".ts", ".tsx"}:
        cleaned = re.sub(r'/\*[\s\S]*?\*/|//[^\n]*|"(?:\\.|[^"\\\n])*"|\'(?:\\.|[^\'\\\n])*\'', " ", source)
        return set(JS_DECL.findall(cleaned))
    if suffix == ".py":
        cleaned = re.sub(r"#[^\n]*", " ", source)
        return set(PY_DECL.findall(cleaned))
    return set()


@cache
def declared_intents(path, interface_name="PocketIntent"):
    """Extract member data object / data class / class / object names inside a sealed interface."""
    source = path.read_text(encoding="utf-8")
    lines = source.splitlines()
    header_re = re.compile(rf"\binterface\s+{re.escape(interface_name)}\b")
    in_block = False
    depth = 0
    found = set()
    for raw_line in lines:
        line = re.sub(r"//[^\n]*", "", raw_line)
        if not in_block:
            if header_re.search(line):
                in_block = True
                depth += line.count("{") - line.count("}")
            continue
        if depth == 1:
            match = INTENT_MEMBER.match(line)
            if match:
                found.add(match[1])
        depth += line.count("{") - line.count("}")
        if depth <= 0:
            break
    return found


def check_interaction_code_map(root, inventory_rows):
    map_path = root / INTERACTION_MAP
    if not map_path.is_file():
        return [], 0, 0
    errors = []
    try:
        data = json.loads(map_path.read_text(encoding="utf-8"))
    except (OSError, ValueError) as exc:
        return [f"{INTERACTION_MAP}: invalid JSON ({exc})"], 0, 0
    if not isinstance(data, dict) or data.get("schemaVersion") != 1:
        return [f"{INTERACTION_MAP}: expected schemaVersion == 1"], 0, 0
    items = data.get("items")
    if not isinstance(items, list):
        return [f"{INTERACTION_MAP}: expected 'items' array"], 0, 0

    seen_ids = set()
    bound_intents = set()
    anchor_symbols = 0
    for idx, item in enumerate(items):
        if not isinstance(item, dict) or not isinstance(item.get("id"), str) or not item["id"].strip():
            errors.append(f"{INTERACTION_MAP}: items[{idx}] missing string id")
            continue
        item_id = item["id"].strip()
        if item_id in seen_ids:
            errors.append(f"{INTERACTION_MAP}: duplicate mapped ID {item_id}")
        seen_ids.add(item_id)

        intents = item.get("intents", [])
        if not isinstance(intents, list) or not all(isinstance(i, str) and i.strip() for i in intents):
            errors.append(f"{INTERACTION_MAP}:{item_id}: intents must be an array of non-empty strings")
        else:
            bound_intents.update(i.strip() for i in intents)

        anchors = item.get("anchors")
        if not isinstance(anchors, list) or not anchors:
            errors.append(f"{INTERACTION_MAP}:{item_id}: expected non-empty anchors array")
            continue
        for anchor in anchors:
            if not isinstance(anchor, dict) or not isinstance(anchor.get("file"), str):
                errors.append(f"{INTERACTION_MAP}:{item_id}: invalid anchor entry")
                continue
            rel_file = anchor["file"].replace("\\", "/").lstrip("./")
            target = (root / rel_file).resolve()
            if not target.is_relative_to(root.resolve()) or not target.is_file():
                errors.append(f"{INTERACTION_MAP}:{item_id}: missing anchor file {rel_file}")
                continue
            syms = anchor.get("symbols", [])
            if not isinstance(syms, list):
                errors.append(f"{INTERACTION_MAP}:{item_id}: symbols must be an array for {rel_file}")
                continue
            decls = declared_symbols(target)
            for sym in syms:
                if not isinstance(sym, str) or not sym.strip():
                    errors.append(f"{INTERACTION_MAP}:{item_id}: empty symbol in {rel_file}")
                    continue
                anchor_symbols += 1
                if sym not in decls:
                    errors.append(f"{INTERACTION_MAP}:{item_id}: missing declaration {rel_file}:{sym}")

    inv_ids = set(inventory_rows.keys())
    for missing_id in sorted(inv_ids - seen_ids):
        errors.append(f"{INTERACTION_MAP}: unbound inventory ID {missing_id}")
    for orphan_id in sorted(seen_ids - inv_ids):
        errors.append(f"{INTERACTION_MAP}: orphan mapped ID {orphan_id} not in {INVENTORY}")

    intent_cfg = data.get("intentCoverage")
    if isinstance(intent_cfg, dict) and isinstance(intent_cfg.get("file"), str):
        intent_rel = intent_cfg["file"].replace("\\", "/").lstrip("./")
        intent_path = (root / intent_rel).resolve()
        interface_name = intent_cfg.get("interfaceName") or "PocketIntent"
        ignored = set(intent_cfg.get("ignoredIntents", []))
        if not intent_path.is_relative_to(root.resolve()) or not intent_path.is_file():
            errors.append(f"{INTERACTION_MAP}: missing intentCoverage file {intent_rel}")
        else:
            known_intents = declared_intents(intent_path, interface_name)
            for unknown in sorted(bound_intents - known_intents):
                errors.append(f"{INTERACTION_MAP}: bound intent {unknown} not declared in {intent_rel}")
            for unmapped in sorted(known_intents - bound_intents - ignored):
                errors.append(f"{INTERACTION_MAP}: unmapped intent {unmapped} in {intent_rel}")

    return errors, len(seen_ids), anchor_symbols


def check(root):
    skill = root / SKILL
    if not skill.exists() and (root / OSS_SKILL).exists():
        skill = root / OSS_SKILL
    docs = [root / INVENTORY]
    if (root / "docs/README.md").is_file():
        docs.insert(0, root / "docs/README.md")
    if (skill / "SKILL.md").is_file():
        docs.append(skill / "SKILL.md")
    if (skill / "references").is_dir():
        docs.extend(sorted((skill / "references").glob("*.md")))
    counts, errors = check_inventory(markdown_lines(root / INVENTORY))
    base = root / KOTLIN
    kotlin_root = root / KOTLIN_ROOT
    filenames = defaultdict(list)
    for path in kotlin_root.rglob("*.kt"):
        if "src" in path.parts and "main" in path.parts:
            filenames[path.name].append(path)
    links = files = symbols = 0
    for doc in docs:
        for number, line in markdown_lines(doc):
            location = f"{doc.relative_to(root).as_posix()}:{number}"
            for match in LINK.finditer(line):
                if match["code"]:
                    continue
                url = match["url"].strip("<>")
                parts = urlsplit(url)
                if parts.scheme or parts.netloc:
                    continue
                target = (doc.parent / unquote(parts.path)).resolve() if parts.path else doc
                links += 1
                if not target.is_relative_to(root) or not target.exists():
                    errors.append(f"{location}: broken link {url}")
                elif parts.fragment and target.suffix == ".md" and unquote(parts.fragment) not in anchors(target):
                    errors.append(f"{location}: missing anchor {url}")
                elif parts.fragment and target.suffix == ".kt":
                    fragment = unquote(parts.fragment)
                    line_range = re.fullmatch(r"L(\d+)(?:-L(\d+))?", fragment)
                    if line_range:
                        first = int(line_range[1])
                        last = int(line_range[2] or line_range[1])
                        if not 1 <= first <= last <= len(target.read_bytes().splitlines()):
                            errors.append(f"{location}: missing line range {url}")
                    elif fragment not in declarations(target):
                        errors.append(f"{location}: missing declaration {url}")
                    else:
                        symbols += 1

            directory = base
            for filename, symbol in source_refs(line):
                path = Path(filename)
                if path.is_relative_to(KOTLIN_ROOT):
                    target = root / path
                    directory = target.parent
                elif path.parts[0] in {"core", "feature", "ui"}:
                    target = base / path
                    directory = target.parent
                elif len(path.parts) == 1 and not (directory / path).is_file():
                    matches = filenames[path.name]
                    if len(matches) != 1:
                        errors.append(f"{location}: {'ambiguous' if matches else 'missing'} Kotlin file {filename}")
                        continue
                    target = matches[0]
                else:
                    target = directory / path
                if not target.is_file() or not target.resolve().is_relative_to(kotlin_root):
                    errors.append(f"{location}: missing Kotlin file {filename}")
                    continue
                if symbol:
                    symbols += 1
                    if symbol not in declarations(target):
                        errors.append(f"{location}: missing declaration {filename}:{symbol}")
                else:
                    files += 1
    map_errors, mapped_items, mapped_symbols = check_interaction_code_map(root, counts)
    errors.extend(map_errors)
    summary = f"{len(docs)} documents, {links} links, {len(counts)} inventory IDs, {files} Kotlin references, {symbols} symbols"
    if mapped_items:
        summary += f", {mapped_items} mapped items ({mapped_symbols} code anchors)"
    return errors, summary


if __name__ == "__main__":
    try:
        errors, summary = check(ROOT)
        print(summary)
        if errors:
            sys.exit("\n".join(errors))
    except (OSError, ValueError) as exc:
        sys.exit(str(exc))
