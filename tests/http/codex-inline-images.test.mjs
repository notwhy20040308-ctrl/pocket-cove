import assert from "node:assert/strict";
import { execFile } from "node:child_process";
import { appendFile, mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { DatabaseSync } from "node:sqlite";
import test from "node:test";
import { promisify } from "node:util";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { listen } from "../helpers/listen.mjs";

const exec = promisify(execFile);
const python = process.env.AGENT_POCKET_MEDIA_PYTHON || (process.platform === "win32" ? "python" : "python3");

async function createNonAppDataTempRoot(t, prefix) {
  const repoLocalTmp = resolve(import.meta.dirname, "../..", ".tmp");
  const systemTmp = tmpdir();
  const base = process.env.AGENT_POCKET_EVIDENCE?.trim() ||
    (/[\\/]appdata(?:[\\/]|$)/i.test(systemTmp) ? repoLocalTmp : systemTmp);
  await mkdir(base, { recursive: true });
  const root = await mkdtemp(join(base, prefix));
  const closers = [];
  t.after(async () => {
    for (const close of closers.reverse()) {
      try { await close(); } catch { /* ignore cleanup errors */ }
    }
    await rm(root, { recursive: true, force: true, maxRetries: 10, retryDelay: 50 });
  });
  return { root, defer: fn => closers.push(fn) };
}

function noticeRows(callId, text, baseTimeMs, turnId = "turn-1") {
  const t0 = new Date(baseTimeMs).toISOString();
  const t1 = new Date(baseTimeMs + 200).toISOString();
  const t2 = new Date(baseTimeMs + 400).toISOString();
  return [
    JSON.stringify({
      timestamp: t0,
      type: "response_item",
      payload: {
        type: "function_call",
        status: "completed",
        id: "fc_" + callId,
        name: "send_message_to_user_async",
        arguments: JSON.stringify({ message: text }),
        call_id: callId,
      },
    }),
    JSON.stringify({
      timestamp: t1,
      type: "event_msg",
      payload: {
        type: "item_completed",
        thread_id: "01a27aec-590c-7772-90a2-bd83092d2f78",
        turn_id: turnId,
        item: {
          type: "AgentMessage",
          id: callId,
          content: [{ type: "Text", text }],
          phase: "final_answer",
          delivery: "async",
        },
      },
    }),
    JSON.stringify({
      timestamp: t2,
      type: "response_item",
      payload: {
        type: "function_call_output",
        id: "fco_" + callId,
        call_id: callId,
        output: JSON.stringify({ accepted: true }),
      },
    }),
  ].join("\n") + "\n";
}

function commentaryRow(id, text, timeMs, status = "completed") {
  return JSON.stringify({
    timestamp: new Date(timeMs).toISOString(),
    type: "response_item",
    payload: {
      type: "message",
      role: "assistant",
      id,
      status,
      phase: "commentary",
      content: [{ type: "output_text", text }],
    },
  }) + "\n";
}

test(
  "Codex worktree session renders inline local images in async notices & commentary over HTTP and live SSE, and revokes on source edit",
  { skip: process.platform !== "win32", timeout: 30000 },
  async (t) => {
    const { root, defer } = await createNonAppDataTempRoot(t, "codex-inline-img-");
    const projectsRoot = join(root, "projects");
    const projectDir = join(projectsRoot, "dreambubble");
    const worktreeDir = join(projectDir, ".worktrees", "backlund-integration");
    const siblingDir = join(projectsRoot, "other-project");
    const codexHome = join(root, "codex-home");
    const sessionsDir = join(codexHome, "sessions", "2026", "12", "16");

    const imgMoon = join(projectDir, ".evidence", "backlund", "v12", "tour", "filmD101", "F096.png");
    const imgCable = join(projectDir, ".evidence", "backlund", "v12", "tour", "filmL101", "F033.png");
    const imgWorktreeRel = join(worktreeDir, "assets", "wt_preview.png");
    const imgSiblingSecret = join(siblingDir, ".evidence", "secret.png");

    await Promise.all([
      mkdir(dirname(imgMoon), { recursive: true }),
      mkdir(dirname(imgCable), { recursive: true }),
      mkdir(dirname(imgWorktreeRel), { recursive: true }),
      mkdir(dirname(imgSiblingSecret), { recursive: true }),
      mkdir(sessionsDir, { recursive: true }),
    ]);

    await exec(
      python,
      [
        "-I",
        "-B",
        "-c",
        [
          "import sys; from PIL import Image",
          "Image.new('RGB', (320, 180), '#8b1e24').save(sys.argv[1], 'PNG')",
          "Image.new('RGB', (320, 180), '#d97706').save(sys.argv[2], 'PNG')",
          "Image.new('RGB', (200, 200), '#2563eb').save(sys.argv[3], 'PNG')",
          "Image.new('RGB', (120, 120), '#111111').save(sys.argv[4], 'PNG')",
        ].join("\n"),
        imgMoon,
        imgCable,
        imgWorktreeRel,
        imgSiblingSecret,
      ],
      { windowsHide: true }
    );

    const threadId = "01a27aec-590c-7772-90a2-bd83092d2f78";
    const sessionKey = `codex:${threadId}`;
    const rolloutPath = join(sessionsDir, `rollout-2026-12-16T02-17-19-${threadId}.jsonl`);
    const baseMs = Date.parse("2026-12-15T20:26:00.000Z");

    const moonSlash = imgMoon.replaceAll("\\", "/");
    const cableSlash = imgCable.replaceAll("\\", "/");
    const secretSlash = imgSiblingSecret.replaceAll("\\", "/");

    const noticeBody = [
      "两张来自连续录制的实机帧。第一张是风暴夜的红月，第二张能同时看到缆车机棚、车厢和夕阳里的城区。",
      "",
      `![红月与破碎星环](${moonSlash})`,
      "",
      `![山顶缆车与晚霞](${cableSlash})`,
    ].join("\n");

    const commentaryBody = [
      "先检查实机帧与工作树相对图：",
      "",
      `![过程截图](${moonSlash} "可选标题")`,
      "",
      "![工作树相对图](./assets/wt_preview.png)",
      "",
      `![越界项目图](${secretSlash})`,
    ].join("\n");

    const initialRollout = [
      JSON.stringify({
        timestamp: new Date(baseMs - 10000).toISOString(),
        ordinal: 0,
        type: "session_meta",
        payload: { id: threadId, cwd: worktreeDir },
      }) + "\n",
      noticeRows("call_f3149985", noticeBody, baseMs),
      commentaryRow("msg_commentary_1", commentaryBody, baseMs + 2000),
    ].join("");
    await writeFile(rolloutPath, initialRollout, "utf8");

    const db = new DatabaseSync(join(codexHome, "state_5.sqlite"));
    try {
      db.exec(
        "CREATE TABLE threads(id TEXT PRIMARY KEY,title TEXT,updated_at INTEGER,updated_at_ms INTEGER,preview TEXT,rollout_path TEXT,archived INTEGER,cwd TEXT)"
      );
      db.prepare("INSERT INTO threads VALUES(?,?,?,?,?,?,?,?)").run(
        threadId,
        "DreamBubble · v1.2",
        Math.floor(baseMs / 1000),
        baseMs,
        "",
        rolloutPath,
        0,
        worktreeDir
      );
    } finally {
      db.close();
    }

    const appKey = "codex-inline-images-test-key";
    const gateway = await createGateway({
      stateDir: join(root, "state"),
      appKey,
      defaultWorkspaces: [projectDir],
      workspaceRoots: [projectsRoot],
      codexHome,
      antigravityBrain: join(root, "empty-brain"),
      antigravityUsageSnapshot: null,
      lumiDatabase: join(root, "unused.sqlite"),
      streamWindowMs: 40,
    });
    defer(() => gateway.close());

    const port = await listen(gateway.server);
    const prefix = `/api/agents/sessions/${encodeURIComponent(sessionKey)}`;
    const api = (path, headers = {}, opts = {}) =>
      fetch(`http://127.0.0.1:${port}${path}`, {
        ...opts,
        headers: { "x-pocket-app-key": appKey, ...headers },
      });

    // 1. Historical GET /messages projects BOTH the Codex async notice AND commentary inline images.
    const histRes = await api(`${prefix}/messages?limit=10`);
    assert.equal(histRes.status, 200);
    const hist = await histRes.json();
    const rawWire = JSON.stringify(hist);
    assert.ok(!rawWire.includes(projectDir.replaceAll("\\", "/")), "host paths must never leak to mobile");
    assert.ok(!rawWire.includes("other-project"), "sibling project paths must never leak to mobile");

    const noticeMsg = hist.messages.find((m) => m.id === "codex-notice-call_f3149985");
    assert.ok(noticeMsg, "expected codex async notice message");
    assert.equal(noticeMsg.kind, "notice");
    assert.equal(noticeMsg.richRefs?.length, 2, "expected 2 inline images on Codex async notice");
    assert.deepEqual(
      noticeMsg.richRefs.map((r) => [r.kind, r.label, noticeMsg.text.slice(r.start, r.end)]),
      [
        ["image", "红月与破碎星环", "红月与破碎星环"],
        ["image", "山顶缆车与晚霞", "山顶缆车与晚霞"],
      ]
    );

    // Download thumb, full & lossless for both notice images (verifies mediaSource + findEarlierRecord confirmation).
    for (const ref of noticeMsg.richRefs) {
      const thumb = await api(`${prefix}/media/${ref.mediaId}/thumb`);
      assert.equal(thumb.status, 200, `thumb failed for ${ref.label}`);
      assert.equal(thumb.headers.get("content-type"), "image/webp");
      const thumbBytes = Buffer.from(await thumb.arrayBuffer());
      assert.equal(thumbBytes.toString("ascii", 0, 4), "RIFF");

      const full = await api(`${prefix}/media/${ref.mediaId}/full`);
      assert.equal(full.status, 200, `full failed for ${ref.label}`);
      assert.equal(full.headers.get("content-type"), "image/webp");
      assert.ok((await full.arrayBuffer()).byteLength > 20);

      assert.ok(ref.variants?.includes("lossless"));
      const lossless = await api(`${prefix}/media/${ref.mediaId}/lossless`);
      assert.equal(lossless.status, 200, `lossless failed for ${ref.label}`);
      assert.equal(lossless.headers.get("content-type"), "image/png");
      assert.ok((await lossless.arrayBuffer()).byteLength > 20);
    }

    const commentaryMsg = hist.messages.find((m) => m.id === "msg_commentary_1");
    assert.ok(commentaryMsg, "expected commentary message");
    assert.equal(commentaryMsg.meta?.phase, "commentary");
    assert.deepEqual(
      commentaryMsg.richRefs?.map((r) => [r.kind, r.label]),
      [
        ["image", "过程截图"],
        ["image", "工作树相对图"],
      ]
    );
    for (const ref of commentaryMsg.richRefs) {
      const thumb = await api(`${prefix}/media/${ref.mediaId}/thumb`);
      assert.equal(thumb.status, 200, `commentary thumb failed for ${ref.label}`);
      assert.equal(thumb.headers.get("content-type"), "image/webp");
      assert.ok((await thumb.arrayBuffer()).byteLength > 20);
    }

    // 2. Live SSE /stream delivers inline images for newly appended commentary & async notices.
    const sseAbort = new AbortController();
    defer(() => sseAbort.abort());
    const sseRes = await api(
      `${prefix}/stream?after=${encodeURIComponent(hist.latestEventId)}`,
      {},
      { signal: AbortSignal.any([sseAbort.signal, AbortSignal.timeout(10000)]) }
    );
    assert.equal(sseRes.status, 200);
    const reader = sseRes.body.pipeThrough(new TextDecoderStream()).getReader();
    let sseBuf = "";
    const received = new Map();

    const liveNoticeText = `实时双图播报\n\n![实时红月](${moonSlash})\n\n![实时缆车](${cableSlash})`;
    const liveCommentaryText = `实时过程图\n\n![实时过程红月](${moonSlash})`;
    await appendFile(
      rolloutPath,
      commentaryRow("msg_commentary_live", liveCommentaryText, baseMs + 5000) +
        noticeRows("call_live_notice", liveNoticeText, baseMs + 6000)
    );

    while (received.size < 2) {
      const idx = sseBuf.indexOf("\n\n");
      if (idx < 0) {
        const { done, value } = await reader.read();
        assert.ok(!done, "SSE stream closed before receiving live inline-image messages");
        sseBuf += value;
        continue;
      }
      const frame = sseBuf.slice(0, idx);
      sseBuf = sseBuf.slice(idx + 2);
      assert.ok(!frame.includes(projectDir.replaceAll("\\", "/")), "SSE frame must not leak local paths");
      if (frame.includes("event: message\n")) {
        const payload = JSON.parse(frame.split("\ndata: ")[1]);
        if (payload.id === "msg_commentary_live" || payload.id === "codex-notice-call_live_notice") {
          received.set(payload.id, payload);
        }
      }
    }
    sseAbort.abort();

    const liveCommentary = received.get("msg_commentary_live");
    assert.equal(liveCommentary.richRefs?.length, 1);
    assert.equal(liveCommentary.richRefs[0].label, "实时过程红月");
    const liveCommentaryThumb = await api(`${prefix}/media/${liveCommentary.richRefs[0].mediaId}/thumb`);
    assert.equal(liveCommentaryThumb.status, 200);
    await liveCommentaryThumb.arrayBuffer();

    const liveNotice = received.get("codex-notice-call_live_notice");
    assert.equal(liveNotice.richRefs?.length, 2);
    assert.deepEqual(
      liveNotice.richRefs.map((r) => r.label),
      ["实时红月", "实时缆车"]
    );
    for (const ref of liveNotice.richRefs) {
      const thumb = await api(`${prefix}/media/${ref.mediaId}/thumb`);
      assert.equal(thumb.status, 200);
      await thumb.arrayBuffer();
    }

    // 3. Modifying the underlying notice source revokes its existing media grants immediately (404).
    const originalFile = await readFile(rolloutPath, "utf8");
    await writeFile(rolloutPath, originalFile.replace("红月与破碎星环", "已修订说明"), "utf8");
    const revoked = await api(`${prefix}/media/${noticeMsg.richRefs[0].mediaId}/thumb`);
    assert.equal(revoked.status, 404);
  }
);
