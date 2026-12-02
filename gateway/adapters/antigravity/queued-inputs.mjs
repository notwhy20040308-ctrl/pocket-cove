import { randomUUID } from "node:crypto";
import { field } from "./sqlite-fallback.mjs";

const emptySlice = { startIndex: 0, endIndexExclusive: 0 };
const maxFrame = 4 * 1024 * 1024;

// The desktop Queued Messages card decodes AgentMessage.step_payload as a Step.
// Step.user_input = 19, UserInput.user_response = 2, UserInput.items = 3, TextOrScopeItem.text = 1.
function queuedBody(message) {
  if (!message || (message.deliveryStrategy && !["MESSAGE_DELIVERY_STRATEGY_WHEN_IDLE",
    "MESSAGE_DELIVERY_STRATEGY_UNSPECIFIED"].includes(message.deliveryStrategy)) || typeof message.stepPayload !== "string") return;
  const input = field(Buffer.from(message.stepPayload, "base64"), 19);
  if (!Buffer.isBuffer(input)) return;
  const response = field(input, 2);
  if (Buffer.isBuffer(response) && response.length) return response.toString("utf8");
  const item = field(input, 3);
  const text = Buffer.isBuffer(item) && field(item, 1);
  if (Buffer.isBuffer(text)) return text.toString("utf8");
}

async function firstUpdate(body) {
  const header = Buffer.alloc(5);
  let headerSize = 0, payload, size = 0;
  for await (const chunk of body) {
    const n = Math.min(chunk.length, header.length - headerSize);
    header.set(chunk.subarray(0, n), headerSize);
    headerSize += n;
    if (headerSize < header.length) continue;
    if (!payload) {
      const length = header.readUInt32BE(1);
      if (header[0] !== 0 || !length || length > maxFrame) return;
      payload = Buffer.allocUnsafe(length);
    }
    const part = chunk.subarray(n, n + payload.length - size);
    payload.set(part, size);
    size += part.length;
    if (size === payload.length) return JSON.parse(payload.toString("utf8")).update;
  }
}

export async function readQueuedInputs(url, csrfToken, id, prefix) {
  const request = Buffer.from(JSON.stringify({ conversationId: id, subscriberId: randomUUID(),
    initialStepsPageBounds: emptySlice, initialGeneratorMetadatasPageBounds: emptySlice,
    initialExecutorMetadatasPageBounds: emptySlice, disableRehydration: true,
    trajectoryVerbosity: "CLIENT_TRAJECTORY_VERBOSITY_PROD_UI" }));
  const header = Buffer.alloc(5);
  header.writeUInt32BE(request.length, 1);
  const response = await fetch(url, { method: "POST", redirect: "error", signal: AbortSignal.timeout(1800),
    headers: { "Content-Type": "application/connect+json", "Connect-Protocol-Version": "1", "X-Codeium-Csrf-Token": csrfToken },
    body: Buffer.concat([header, request]) });
  if (!response.ok || !response.headers.get("Content-Type")?.startsWith("application/connect+json")) {
    await response.body?.cancel();
    return [];
  }
  const update = await firstUpdate(response.body);
  const messages = update?.pendingAgentMessagesUpdate?.pendingAgentMessages;
  if (update?.conversationId !== id || !Array.isArray(messages)) return [];
  const inputs = [];
  for (const message of messages) {
    let body;
    try { body = queuedBody(message); } catch { continue; }
    const marker = body?.match(prefix);
    if (marker) inputs.push({ reference: marker[1], text: body.slice(marker[0].length) });
  }
  return inputs;
}
