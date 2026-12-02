import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { test } from "node:test";
import { approvalDecision, operationSignature, validateAnswer } from "../gateway/contracts/pending-interactions.mjs";

const fixture = JSON.parse(readFileSync(new URL("./fixtures/pending-answer-contract.json", import.meta.url)));

test("native approval choices retain their scope, and only offered decisions can be submitted", () => {
  for (const choice of fixture.approval.approval.decisions) {
    assert.deepEqual(approvalDecision(choice.id, choice.scopeLabel), choice);
    validateAnswer(fixture.approval, {kind: "approval", decision: choice.id});
  }
  assert.throws(() => approvalDecision("allow_always"));
  const once = {kind: "approval", approval: {decisions: [approvalDecision("allow_once"), approvalDecision("deny")]}};
  assert.throws(() => validateAnswer(once, {kind:"approval", decision:"allow_always"}));
});

test("option, free text and their combination represent three distinct answers", () => {
  const { choice, answers } = fixture;
  for (const answer of answers) validateAnswer(choice, answer);
  assert.equal(new Set(answers.map(a => operationSignature("pi_example", 1, a))).size, answers.length);
  assert.throws(() => validateAnswer(choice, {kind:"question", items:[{id:"format",optionIds:["a","b"]}]}));
  const alt = structuredClone(choice);
  alt.question.items[0].textPolicy = "alternative";
  assert.throws(() => validateAnswer(alt, answers[1]));
  validateAnswer(alt, answers[2]);
});
