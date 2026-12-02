"""Exercise the documentation gate against an isolated checkout-sized fixture."""
from pathlib import Path
import json
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPT = Path("scripts/check_ui_docs.py")
KOTLIN = Path("android-compose/app/src/main/kotlin/com/lumi/agentpocket")


class UiDocsGateTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        (self.root / "scripts").mkdir()
        for file in (SCRIPT, Path("scripts/sync_architecture.py")):
            shutil.copy(ROOT / file, self.root / file)
        self.save("docs/README.md", "[清单](interaction-inventory.md#home)\n")
        self.groups = {"H": 8, "S": 7, "R": 15, "C": 14, "P": 16, "F": 8, "T": 12}
        self.inventory = self.make_inventory()
        self.save("docs/interaction-inventory.md", self.inventory)
        self.save("skills/agentpocket-ui-craft/SKILL.md", "[来源](references/sources.md)\n")
        self.ref = "skills/agentpocket-ui-craft/references/sources.md"
        self.sources = (
            "- `feature/Panel.kt`：`Panel`、`Modifier.surface`\n"
            "- `Panel.kt:Panel`\n"
            "- `feature/Panel.kt#surface`\n"
        )
        self.save(self.ref, self.sources)
        self.save(KOTLIN / "feature/Panel.kt", "class Panel\nfun Modifier.surface() {}\n")

    def save(self, file, text):
        path = self.root / file
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def make_inventory(self):
        lines = ['<a id="home"></a>', f"当前共 **{sum(self.groups.values())} 项**。"]
        for prefix, size in self.groups.items():
            lines.append(f"## {prefix}（{size} 项）")
            lines.extend(f"| {prefix}{i:02} | 动作 |" for i in range(1, size + 1))
        return "\n".join(lines)

    def cli(self, *failures):
        result = subprocess.run([sys.executable, "-B", "-X", "utf8", self.root / SCRIPT],
                                cwd=ROOT, capture_output=True, encoding="utf-8")
        if failures:
            self.assertNotEqual(result.returncode, 0)
            for message in failures:
                self.assertIn(message, result.stderr)
        else:
            self.assertEqual(result.returncode, 0, result.stderr)
        return result.stdout

    def test_current_checkout_and_approved_growth(self):
        self.assertIn("80 inventory IDs", self.cli())
        self.groups["H"] = 9
        self.save("docs/interaction-inventory.md", self.make_inventory())
        self.assertIn("81 inventory IDs", self.cli())

    def test_dropped_and_duplicate_ids_with_unchanged_totals(self):
        self.save("docs/interaction-inventory.md", self.inventory.replace("| P08 |", "| P09 |"))
        self.cli("missing ID P08", "duplicate ID P09")

    def test_link_destination_and_anchor(self):
        self.save("docs/README.md", "[清单](interaction-inventory.md#away)\n[ref]: removed.md\n")
        self.cli("missing anchor interaction-inventory.md#away", "broken link removed.md")

    def test_stale_files_and_symbols_even_with_same_name_in_usage(self):
        self.save(self.ref, self.sources + "- `feature/Missing.kt`\n")
        self.save(KOTLIN / "feature/Panel.kt", '// class Panel\nval example = "fun Modifier.surface()"\n')
        self.cli("feature/Missing.kt", "feature/Panel.kt:Panel", "feature/Panel.kt:Modifier.surface",
                 "Panel.kt:Panel", "feature/Panel.kt:surface")

    def test_interaction_code_map_parity_symbols_and_intent_coverage(self):
        self.save(
            KOTLIN / "core/theme/PocketIntent.kt",
            "internal sealed interface PocketIntent {\n"
            "    data object OpenPanel : PocketIntent\n"
            "    data object Dismiss : PocketIntent\n"
            "}\n",
        )
        items = []
        for prefix, size in self.groups.items():
            for i in range(1, size + 1):
                item_id = f"{prefix}{i:02}"
                items.append({
                    "id": item_id,
                    "title": f"Action {item_id}",
                    "intents": ["OpenPanel"] if item_id == "H01" else [],
                    "anchors": [{"file": f"{KOTLIN.as_posix()}/feature/Panel.kt", "symbols": ["Panel"]}],
                })
        code_map = {
            "schemaVersion": 1,
            "docPath": "docs/interaction-inventory.md",
            "intentCoverage": {
                "file": f"{KOTLIN.as_posix()}/core/theme/PocketIntent.kt",
                "interfaceName": "PocketIntent",
                "ignoredIntents": ["Dismiss"],
            },
            "items": items,
        }
        self.save("docs/interaction-code-map.json", json.dumps(code_map, indent=2))
        self.assertIn("80 mapped items", self.cli())

        # Break parity, symbol, and intent coverage
        code_map["items"] = [it for it in items if it["id"] != "H02"]
        code_map["items"].append({
            "id": "Z99",
            "title": "Orphan",
            "intents": [],
            "anchors": [{"file": f"{KOTLIN.as_posix()}/feature/Panel.kt", "symbols": ["MissingSym"]}],
        })
        self.save("docs/interaction-code-map.json", json.dumps(code_map, indent=2))
        self.save(
            KOTLIN / "core/theme/PocketIntent.kt",
            "internal sealed interface PocketIntent {\n"
            "    data object OpenPanel : PocketIntent\n"
            "    data object NewUnboundIntent : PocketIntent\n"
            "    data object Dismiss : PocketIntent\n"
            "}\n",
        )
        self.cli(
            "unbound inventory ID H02",
            "orphan mapped ID Z99",
            "missing declaration",
            "unmapped intent NewUnboundIntent",
        )


if __name__ == "__main__":
    unittest.main()
