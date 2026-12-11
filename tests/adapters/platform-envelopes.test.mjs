import assert from "node:assert/strict";
import { test } from "node:test";
import { normalizeDeliveryReceipt } from "../../gateway/contracts/delivery-receipt.mjs";
import { cleanMessageText } from "../../gateway/shared/message-text.mjs";

test("only a complete outer envelope is removed and the payload is byte-for-byte Markdown", () => {
  const meta = "<ADDITIONAL_METADATA>private</ADDITIONAL_METADATA>";
  const payload = ["  indented", "```xml", "</USER_REQUEST>", meta, "```",
    "<think>keep <USER_REQUEST> here</think>", "tail  ", ""].join("\r\n");
  for (const body of [payload, "```xml\n" + meta + "\n```", "<think>" + meta + "</think>",
    "Prose " + meta, "<USER_REQUEST>unclosed", meta + " after", "    <USER_REQUEST>x</USER_REQUEST>"]) {
    assert.equal(cleanMessageText(body), body);
  }
  assert.equal(cleanMessageText("<USER_REQUEST>\r\n" + payload + "\r\n</USER_REQUEST>\n" + meta), payload);
  assert.equal(cleanMessageText(meta), "");
});

test("receipt normalization retains existing mobile fields and distinct native identities", () => {
  const legacy = { state: "queued", ticket: "ticket", admissionId: "admit", inputId: "input", status: "waiting" };
  const view = normalizeDeliveryReceipt(legacy);
  assert.deepEqual(view, { ...legacy, receiptState: "queued", nativeRef: "ticket" });
  assert.deepEqual(normalizeDeliveryReceipt(view), view);
  assert.deepEqual(normalizeDeliveryReceipt({ accepted: true }), { accepted: true });
});
