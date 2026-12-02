import assert from "node:assert/strict";
import test from "node:test";
import { richNodes, safeDisplay, streamingText } from "../gateway/application/rich-text.mjs";

test("captioned local report keeps its folder and filename in history and streaming", () => {
  const raw = "[完整盘点与日志路径](D:/AI/Tools/UsageAudit/disk-audit-20261202/盘点结果.txt)";
  const expected = "完整盘点与日志路径（disk-audit-20261202/盘点结果.txt）";
  assert.equal(safeDisplay(raw), expected);
  assert.equal(streamingText(raw), expected);
  assert.equal(streamingText(raw.slice(0, -1)), "");
  const nodes = richNodes(raw);
  assert.deepEqual(nodes.filter(n => typeof n === "object"), [{ label: expected }]);
});

test("sensitive locations stay caption-only and existing reader labels stay stable", () => {
  for (const target of ["C:/Users/Alice/reports/note.txt", "D:/repo/keys/note.txt", "D:/repo/private-key.txt", "D:/repo/file.md"]) {
    assert.equal(safeDisplay(`[查看报告](${target})`), "查看报告");
  }
  assert.equal(safeDisplay("[report.txt](D:/reports/report.txt)"), "report.txt");
});
