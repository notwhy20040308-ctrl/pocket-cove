import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { codexAdapter } from "../../../gateway/adapters/codex/adapter.mjs";
import { codexDatabaseSource } from "../../../gateway/adapters/codex/database-source.mjs";

const threadId = "01940000-0000-7000-8000-000000000099";

function record(timestamp, type, payload) {
  return JSON.stringify({ timestamp, type, payload }) + "\n";
}

function messageRow(timestamp, role, id, text) {
  return record(timestamp, "response_item", {
    type: "message",
    id,
    role,
    content: [{ type: role === "user" ? "input_text" : "output_text", text }],
  });
}

async function setupAdapter(t, rolloutContents) {
  const base = process.env.AGENT_POCKET_EVIDENCE ?? tmpdir();
  await mkdir(base, { recursive: true });
  const home = await mkdtemp(join(base, "codex-retained-partial-"));
  const sessionsDir = join(home, "sessions");
  await mkdir(sessionsDir, { recursive: true });
  const file = join(sessionsDir, "rollout.jsonl");
  await writeFile(file, rolloutContents);

  const db = new DatabaseSync(join(home, "state_5.sqlite"));
  try {
    db.exec("CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,rollout_path TEXT,updated_at INT,preview TEXT,archived INT,cwd TEXT)");
    db.prepare("INSERT INTO threads VALUES(?, 'Test Thread', ?, 1, '', 0, ?)").run(threadId, file, home);
  } finally {
    db.close();
  }

  const config = {
    codexHome: home,
    stateDir: home,
    codexNativeDesktop: {
      sessions: [threadId],
      controlFile: join(home, "control.json"),
      tokenFile: join(home, "token"),
    },
  };
  const source = codexDatabaseSource(config);
  const adapter = codexAdapter(config, undefined, undefined, source);
  adapter.desktop.controls = () => true;

  t.after(async () => {
    adapter.close();
    source.close();
    await rm(home, { recursive: true, force: true });
  });

  return { adapter, file };
}

test("paginated head page excludes retained_partial items older than the page window while preserving in-window and latest partials", async t => {
  const contents = [
    messageRow("2026-12-19T10:00:00.000Z", "user", "m-1", "Turn 1 prompt"),
    messageRow("2026-12-19T10:01:00.000Z", "assistant", "m-2", "Turn 1 reply"),
    messageRow("2026-12-19T10:10:00.000Z", "user", "m-3", "Turn 2 prompt"),
    messageRow("2026-12-19T10:20:00.000Z", "assistant", "m-4", "Turn 2 reply"),
    messageRow("2026-12-19T10:30:00.000Z", "user", "m-5", "Turn 3 prompt"),
    messageRow("2026-12-19T10:40:00.000Z", "assistant", "m-6", "Turn 3 reply"),
  ].join("");

  const { adapter } = await setupAdapter(t, contents);
  adapter.desktop.previousReply = async () => ({
    threadId,
    items: [
      {
        turnId: "01940000-0000-7000-8000-000000000101",
        itemId: "rp-ancient",
        text: "Yesterday truncated fragment",
        at: "2026-12-18T12:52:00.000Z",
      },
      {
        turnId: "01940000-0000-7000-8000-000000000102",
        itemId: "rp-older-page",
        text: "Earlier page fragment",
        at: "2026-12-19T10:05:00.000Z",
      },
      {
        turnId: "01940000-0000-7000-8000-000000000103",
        itemId: "rp-in-window",
        text: "In-window steered fragment",
        at: "2026-12-19T10:25:00.000Z",
      },
      {
        turnId: "01940000-0000-7000-8000-000000000104",
        itemId: "m-6",
        text: "Duplicate of persisted m-6",
        at: "2026-12-19T10:40:00.000Z",
      },
      {
        turnId: "01940000-0000-7000-8000-000000000105",
        itemId: "rp-latest",
        text: "Just-steered live fragment",
        at: "2026-12-19T10:45:00.000Z",
      },
    ],
  });

  // Page 1 covers m-4 (10:20), m-5 (10:30), m-6 (10:40) with nextBefore != null.
  const page1 = await adapter.page(threadId, null, 3);
  assert.ok(page1.nextBefore, "page 1 should have older history cursor");
  assert.equal(Object.getOwnPropertySymbols(page1).length, 0, "no internal symbols leak on page result");
  assert.deepEqual(
    page1.messages.map(m => [m.id, m.kind ?? "persisted"]),
    [
      ["m-4", "persisted"],
      ["rp-in-window", "retained_partial"],
      ["m-5", "persisted"],
      ["m-6", "persisted"],
      ["rp-latest", "retained_partial"],
    ],
  );

  // When a client fetches page 2 and prepends it before page 1, timestamps remain strictly monotonic.
  const page2 = await adapter.page(threadId, page1.nextBefore, 3);
  assert.deepEqual(page2.messages.map(m => m.id), ["m-1", "m-2", "m-3"]);
  const combined = [...page2.messages, ...page1.messages];
  for (let i = 1; i < combined.length; i++) {
    assert.ok(
      combined[i].createdAt >= combined[i - 1].createdAt,
      `timestamp inversion at index ${i}: ${combined[i - 1].createdAt} -> ${combined[i].createdAt}`,
    );
  }
});

test("short single-page session without nextBefore keeps all retained_partial items chronologically", async t => {
  const contents = [
    messageRow("2026-12-19T10:30:00.000Z", "user", "m-1", "Only turn prompt"),
    messageRow("2026-12-19T10:32:00.000Z", "assistant", "m-2", "Only turn reply"),
  ].join("");

  const { adapter } = await setupAdapter(t, contents);
  adapter.desktop.previousReply = async () => ({
    threadId,
    items: [
      {
        turnId: "01940000-0000-7000-8000-000000000201",
        itemId: "rp-early",
        text: "Earlier steered draft",
        at: "2026-12-19T10:29:00.000Z",
      },
      {
        turnId: "01940000-0000-7000-8000-000000000202",
        itemId: "rp-mid",
        text: "Mid-turn steered draft",
        at: "2026-12-19T10:31:00.000Z",
      },
    ],
  });

  const page1 = await adapter.page(threadId, null, 10);
  assert.equal(page1.nextBefore, null);
  assert.deepEqual(page1.messages.map(m => m.id), ["rp-early", "m-1", "rp-mid", "m-2"]);
});

test("empty tool-only head page uses scanned window lower bound across both cold and cached reads", async t => {
  const fillerPayload = "x".repeat(900 * 1024);
  const parts = [messageRow("2026-12-19T08:00:00.000Z", "user", "m-old", "Very old prompt")];
  // 28 x 900 KiB (~25.2 MiB > 24 MiB effectiveSparseBudget) of non-message events at 10:40..10:46
  for (let i = 0; i < 28; i++) {
    const sec = String(i).padStart(2, "0");
    parts.push(record(`2026-12-19T10:40:${sec}.000Z`, "event_msg", { type: "token_count", pad: fillerPayload }));
  }

  const { adapter } = await setupAdapter(t, parts.join(""));
  adapter.desktop.previousReply = async () => ({
    threadId,
    items: [
      {
        turnId: "01940000-0000-7000-8000-000000000301",
        itemId: "rp-yesterday",
        text: "Ancient partial from yesterday",
        at: "2026-12-18T12:00:00.000Z",
      },
      {
        turnId: "01940000-0000-7000-8000-000000000302",
        itemId: "rp-current-window",
        text: "Just-steered partial during tool storm",
        at: "2026-12-19T10:45:00.000Z",
      },
    ],
  });

  // Cold read + cached read must both exclude ancient partial and retain the in-window steered partial.
  for (const label of ["cold", "cached"]) {
    const page1 = await adapter.page(threadId, null, 20);
    assert.ok(page1.nextBefore, `${label}: should have nextBefore`);
    assert.deepEqual(page1.messages.map(m => m.id), ["rp-current-window"], `${label}: only in-window partial`);
  }
});

test("ISS-472 changes() suppresses stale liveReply items already retained or older than latest persisted message", async t => {
  const activeTurn = "01940000-0000-7000-8000-000000000401";
  const contents = [
    record("2026-12-20T08:30:00.000Z", "event_msg", { type: "task_started", turn_id: activeTurn }),
    messageRow("2026-12-20T09:27:12.000Z", "user", "m-latest-user", "Latest user message"),
  ].join("");

  const { adapter } = await setupAdapter(t, contents);
  adapter.desktop.observeTurn = async () => ({ turn: activeTurn, status: "active" });
  adapter.desktop.previousReply = async () => ({
    threadId,
    items: [
      {
        turnId: activeTurn,
        itemId: "zombie-retained",
        text: "Steered 54 minutes ago",
        at: "2026-12-20T08:33:21.000Z",
      },
    ],
  });
  adapter.desktop.liveReply = async () => [
    {
      itemId: "zombie-retained",
      text: "Steered 54 minutes ago",
      at: "2026-12-20T08:33:21.000Z",
      phase: "commentary",
    },
    {
      itemId: "zombie-unretained-old",
      text: "Abandoned 33 minutes ago without retain",
      at: "2026-12-20T08:54:58.000Z",
      phase: "commentary",
    },
    {
      itemId: "fresh-live-reply",
      text: "Genuine active reply streaming now",
      at: "2026-12-20T09:27:18.000Z",
      phase: "commentary",
    },
  ];

  const page = await adapter.page(threadId, null, 20);
  const delta = await adapter.changes(threadId, page.latestEventId);
  assert.deepEqual(
    delta.liveMessages.map(m => [m.id, m.status, m.text]),
    [["fresh-live-reply", "streaming", "Genuine active reply streaming now"]],
  );
});
