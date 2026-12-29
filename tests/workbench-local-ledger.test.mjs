import test from "node:test";
import assert from "node:assert/strict";
import {mkdtempSync, rmSync} from "node:fs";
import {tmpdir} from "node:os";
import {join} from "node:path";
import {openLocalLedger} from "../gateway/bff/apm/local-ledger.mjs";

test("phone writes, receipt replay, filters, promotion and persistent per-instance projects", t => {
  const tmp = mkdtempSync(join(tmpdir(),"pocket-hub-"));
  const file = join(tmp,"ledger.sqlite");
  let ledger = openLocalLedger(file);
  const second = openLocalLedger(file);
  const other = openLocalLedger(join(tmp,"other.sqlite"));
  t.after(() => { ledger.close(); second.close(); other.close(); rmSync(tmp,{recursive:true,force:true}); });
  const issueBody = {operation_id:"mob-iss-1", project:"notes", title:"Fix the layout", severity:"p1", module:"ui",
    description:"sample", evidence_ref:"att-12345", source_ref:"mobile", notify_coordinator:false};
  const post = (path, body) => ledger.handle("POST","/api/"+path,body);
  const patch = (path, body) => ledger.handle("PATCH","/api/"+path,body);
  const get = path => ledger.handle("GET","/api/"+path).body;
  assert.deepEqual(get("issues").items,[]);
  const issue = post("issues",issueBody).body.issue;
  assert.equal(issue.id,"ISS-001");
  assert.equal(issue.evidence_ref,"att-12345");
  assert.equal(second.handle("POST","/api/issues",{...issueBody}).body.replayed,true);
  assert.equal(post("issues",{...issueBody,title:"different"}).status,409);
  assert.equal(post("ideas",{...issueBody}).status,409);
  assert.equal(patch("issues/ISS-001",{status:"pending_acceptance",evidence_ref:null}).body.issue.evidence_ref,null);
  assert.equal(patch("issues/ISS-001",{status:"closed"}).body.issue.status,"closed");
  assert.equal(get("issues?open=true").total,0);
  assert.equal(patch("issues/ISS-001",{status:"open"}).body.issue.reopen_count,1);
  assert.equal(patch("issues/ISS-001",{status:"open"}).body.issue.reopen_count,1);
  assert.equal(patch("issues/ISS-001",{expected_revision:1,title:"late"}).status,409);
  assert.equal(get("issues?project=notes&query=layout&severity=p1").total,1);
  assert.equal(get("issues?project=other").total,0);
  assert.equal(other.handle("GET","/api/issues").body.total,0);
  const idea = post("ideas",{operation_id:"mob-idea-1",title:"快捷记录",notes:"笔记",tags:["a","a"],source_ref:"mobile"}).body.idea;
  assert.equal(idea.project,"local");
  assert.deepEqual(idea.tags,["a"]);
  const promoted = post("ideas/IDEA-001/promote",{operation_id:"mob-promote-1",target:"issue",severity:"p2"}).body;
  assert.equal(promoted.idea.promoted_to,promoted.issue.id);
  assert.equal(promoted.issue.description,idea.notes);
  assert.equal(promoted.issue.project,idea.project);
  ledger.close();
  ledger = openLocalLedger(file);
  assert.equal(post("ideas/IDEA-001/promote",{severity:"p2",target:"issue",operation_id:"mob-promote-1"}).body.replayed,true);
  assert.equal(post("ideas/IDEA-001/promote",{target:"issue"}).status,409);
  assert.equal(get("issues").total,2);
  assert.deepEqual(ledger.snapshot().projects.map(row => row.id),["local","notes"]);
  assert.deepEqual(get("swarm/missions?limit=50").missions,[]);
  assert.equal(post("swarm/missions/M-1/halt",{}).status,501);
});

test("batch membership and L1/L2/release transitions update issues and batch atomically", t => {
  const db = openLocalLedger(":memory:");
  t.after(() => db.close());
  const post = (path, input) => db.handle("POST","/api/"+path,input);
  const issues = () => db.handle("GET","/api/issues").body.items;
  const a = post("issues",{project:"p",title:"A"}).body.issue.id;
  const b = post("issues",{project:"p",title:"B"}).body.issue.id;
  const foreign = post("issues",{project:"q",title:"Foreign"}).body.issue.id;
  assert.equal(post("batches",{project:"p",title:"R1",issue_ids:[a,foreign]}).status,409);
  assert.equal(db.handle("GET","/api/batches").body.total,0);
  assert.ok(issues().every(i => i.status === "open"));
  const batch = post("batches",{project:"p",title:"R1",issue_ids:[a,b]}).body.batch;
  const step = (path, input = {}) => post("batches/"+batch.id+"/"+path,input);
  assert.equal(step("freeze").status,409);
  assert.deepEqual(step("issues",{remove:[a]}).body.batch.issue_ids,[b]);
  assert.deepEqual(step("issues",{add:[a]}).body.batch.issue_ids,[b,a]);
  for (const id of batch.issue_ids) assert.equal(step("l1",{issue_id:id,passed:true,summary:"tests pass"}).body.batch.l1_checks[id].passed,true);
  const frozen = step("freeze").body.batch;
  assert.equal(frozen.status,"frozen");
  assert.equal(step("release",{status:"pass",release_version:"R1"}).status,409);
  const failed = step("verify",{status:"fail",failed_issue_ids:[b]}).body.batch;
  assert.equal(failed.status,"failed");
  assert.ok(failed.l1_checks[a]);
  assert.equal(step("freeze").status,409);
  step("l1",{issue_id:b,passed:true,summary:"repaired"});
  const fixed = step("freeze").body.batch;
  assert.notEqual(fixed.candidate_digest,frozen.candidate_digest);
  assert.equal(step("verify",{status:"pass",candidate_digest:frozen.candidate_digest}).status,409);
  assert.equal(step("verify",{status:"pass",review_verdict:"approved",candidate_digest:fixed.candidate_digest}).body.batch.l2_gate.status,"passed");
  assert.equal(step("release",{status:"pass",release_version:"R1",await_acceptance:true}).body.batch.l3_smoke.release_version,"R1");
  assert.ok(issues().filter(i=>i.project==="p").every(i=>i.status==="pending_acceptance"));
  assert.equal(issues().find(i=>i.id===foreign).status,"open");
});

import { DatabaseSync } from "node:sqlite";

test("imported project keys can be patched while local allocation follows the original issue sequence", t => {
  const dir = mkdtempSync(join(tmpdir(),"issue-alias-"));
  const file = join(dir,"ledger.sqlite");
  const store = openLocalLedger(file);
  t.after(() => { store.close(); rmSync(dir,{recursive:true,force:true}); });
  const create = () => store.handle("POST","/api/issues",{project:"sample",title:"Example",severity:"p1"}).body.issue;
  const original = create();
  const db = new DatabaseSync(file);
  try {
    for (const [index,id] of ["XY-100000","AB2-123456","ABCD1234-9"].entries()) {
      db.prepare("INSERT INTO hub_records VALUES(?,?,?,?,?)").run("issues",index+2,id,"sample",JSON.stringify({...original,id}));
      assert.equal(store.handle("PATCH","/api/issues/"+id,{title:"updated"}).body.issue.id,id);
    }
  } finally { db.close(); }
  assert.equal(create().id,"ISS-005");
});
