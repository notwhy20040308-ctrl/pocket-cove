import assert from "node:assert/strict";
import test from "node:test";
import { readRoleDirectory, validRoleChange } from "../../gateway/contracts/coordinator-roles.mjs";

test("role lists and changes never use another gateway's identical session ID", () => {
  const role = {id:"r", gatewayId:"home", revision:1, name:"review", duty:"tests", sessionId:"codex:s", title:"Lead"};
  const row = {roles:[role,{...role,gatewayId:"work"}]};
  assert.deepEqual(readRoleDirectory(row,"home"), {roleGatewayId:"home",roles:[role]});
  assert.deepEqual(readRoleDirectory({},"home"), {});
  assert.deepEqual(readRoleDirectory({roles:[]},"home"), {roleGatewayId:"home",roles:[]});
  const add = {...role,action:"assign",project:"p",revision:0};
  assert.equal(validRoleChange(add,"home"),true);
  assert.equal(validRoleChange(add,"work"),false);
  assert.equal(validRoleChange({...add, action:"remove"},"home"),false);
  assert.equal(validRoleChange({...add, action:"remove",revision:1},"home"),true);
});
