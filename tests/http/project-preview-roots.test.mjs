import assert from "node:assert/strict";
import { test } from "node:test";
import { DatabaseSync } from "node:sqlite";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { pathToFileURL } from "node:url";
import { readConfig } from "../../gateway/config.mjs";
import { createGateway } from "../../gateway/create-gateway.mjs";
import { listen } from "../helpers/listen.mjs";
import { win32, basename, dirname, join } from "node:path";
import { mediaRoots } from "../../gateway/contracts/rich-media-roots.mjs";
import { documentRoots, resolveAllowedDocumentPath } from "../../gateway/contracts/document-roots.mjs";

const session = "antigravity:project-a";
const win = {platform:"win32"};
const cfg = {workspaceRoots:["F:/Projects"]};

test("workspace parents expose only the current project to documents and preview subdirectories", () => {
  const workspace = "f:\\Projects\\demo";
  const roots = mediaRoots(cfg, session, workspace);
  for (const folder of ["artifacts","outputs","var/previews",".evidence","docs","assets"]) {
    assert.ok(roots.includes(win32.join(workspace,folder)),folder);
  }
  assert.ok(!roots.includes(workspace));
  assert.deepEqual(mediaRoots(cfg,session,"\\\\?\\"+workspace),roots);
  const docs = documentRoots(cfg,session,workspace,win);
  assert.deepEqual(docs,[workspace]);
  assert.equal(resolveAllowedDocumentPath("docs/plan.md",{workspace,roots:docs,...win}).docKind,"markdown");
  assert.equal(resolveAllowedDocumentPath("../sibling/docs/plan.md",{workspace,roots:docs,...win}).error,"FORBIDDEN");
  assert.deepEqual(mediaRoots({...cfg,richMediaRoots:{[session]:[]}},session,workspace),[]);
  assert.deepEqual(documentRoots({...cfg,documentRoots:[]},session,workspace,win),[]);
  assert.deepEqual(documentRoots({workspaceRoots:["/src"]},session,"/src/code",{platform:"linux"}),["/src/code"]);
  assert.ok(mediaRoots({workspaceRoots:["/src"]},session,"/src/code").includes("/src/code/assets"));
});

test("project parent matching rejects broad roots, siblings, traversal and sensitive paths", () => {
  for (const [parent,workspace] of [
    ["F:/","F:/demo"], ["F:/Projects","F:/Projects"], ["F:/Projects","F:/Projects2/demo"],
    ["F:/Projects","F:/Projects/../Projects/demo"], ["F:/Projects","F:/Projects/brain"],
    ["F:/Projects","F:/Projects/.git"], ["F:/Projects","F:/Projects/.env.local"],
    ["F:/Projects","F:/Projects/secrets"], ["F:/Projects","F:/Projects/credentials"],
    ["F:/appdata","F:/appdata/demo"], ["F:/Projects/.ssh","F:/Projects/.ssh/demo"],
    ["F:/work/../Projects","F:/Projects/demo"], ["F:/brain/id","F:/brain/id/project"],
  ]) {
    const options={workspaceRoots:[parent]};
    assert.deepEqual(mediaRoots(options,session,workspace),[],workspace);
    assert.deepEqual(documentRoots(options,session,workspace,win),[],workspace);
  }
  assert.deepEqual(mediaRoots({workspaceRoots:["/"]},session,"/root"),[]);
  assert.deepEqual(mediaRoots(cfg,session,undefined),[]);
  assert.deepEqual(mediaRoots({...cfg,antigravityBrain:"F:/agent/brain"},session,"F:/other/project"),
    ["F:\\agent\\brain\\project-a"]);
});

test("project-nested worktrees expose only their own and parent project preview roots", () => {
  const worktree = "F:\\Projects\\demo\\.worktrees\\feature-a";
  const fromWorkspaceRoots = mediaRoots(cfg, "codex:wt-1", worktree);
  assert.ok(fromWorkspaceRoots.includes("F:\\Projects\\demo\\.evidence"));
  assert.ok(fromWorkspaceRoots.includes("F:\\Projects\\demo\\.worktrees\\feature-a\\.evidence"));
  assert.ok(!fromWorkspaceRoots.some(r => r.toLowerCase().includes("other")));

  const fromDefaultWorkspaces = mediaRoots({ defaultWorkspaces: ["F:/Projects/demo"] }, "codex:wt-2", worktree);
  assert.ok(fromDefaultWorkspaces.includes("F:\\Projects\\demo\\.evidence"));
  assert.ok(fromDefaultWorkspaces.includes("F:\\Projects\\demo\\.worktrees\\feature-a\\.evidence"));

  const posixRoots = mediaRoots({ workspaceRoots: ["/src"] }, "codex:wt-posix", "/src/demo/.worktrees/feat-1");
  assert.ok(posixRoots.includes("/src/demo/.evidence"));
  assert.ok(posixRoots.includes("/src/demo/.worktrees/feat-1/.evidence"));

  for (const badWorktree of [
    "F:\\Projects\\demo\\.worktrees\\.git",
    "F:\\Projects\\demo\\.worktrees\\secrets",
    "F:\\Projects\\demo\\.worktrees\\brain",
    "F:\\Projects\\demo\\.worktrees\\..\\other",
    "F:\\Projects\\.git\\.worktrees\\feat",
    "F:\\Projects\\other\\sub\\nested",
  ]) {
    assert.deepEqual(mediaRoots(cfg, "codex:bad", badWorktree), [], badWorktree);
  }
  assert.deepEqual(mediaRoots({ ...cfg, richMediaRoots: { "codex:wt-1": [] } }, "codex:wt-1", worktree), []);
});

test("project discovery from configuration projects only local preview files over HTTP", {skip:process.platform !== "win32"}, async t => {
  const root = await mkdtemp(join(process.env.AGENT_POCKET_EVIDENCE || tmpdir(),"project-preview-"));
  let gw;
  t.after(async () => { await gw?.close(); await rm(root,{recursive:true,force:true}); });
  const parent = join(root,"projects"), workspace = join(parent,"sample");
  const brain = join(root,"brain"), logs = join(brain,"project-a",".system_generated","logs");
  await mkdir(logs,{recursive:true});
  const summary = join(root,"conversation_summaries.db");
  const db = new DatabaseSync(summary);
  db.exec("CREATE TABLE conversation_summaries(conversation_id TEXT PRIMARY KEY,workspace_uris TEXT)");
  db.prepare("INSERT INTO conversation_summaries VALUES(?,?)").run("project-a",JSON.stringify([pathToFileURL(workspace).href]));
  db.close();
  const configFile=join(root,"config.json");
  const appKey="project-preview-fixture-123456789";
  await writeFile(configFile,JSON.stringify({workspaceRoots:[parent],appKey}));
  const {workspaceRoots} = await readConfig(configFile);
  const png=Buffer.from("iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAEklEQVR4nGOsV/RiYGBgYgADAAtXAO7UqZAJAAAAAElFTkSuQmCC","base64");
  const links=[];
  for (const file of [".evidence/set/p.png","docs/view.png","assets/map.png","docs/plan.md",
    "docs/.env/hidden.png","docs/.git/hidden.png","assets/secrets/hidden.png",
    "docs/credentials/hidden.md","docs/AppData/hidden.md","docs/brain/other/hidden.md",
    "../other/docs/foreign.png","../other/docs/foreign.md","../other/brain/other/foreign.png"]) {
    const path=join(workspace,file);
    await mkdir(dirname(path),{recursive:true});
    await writeFile(path,file.endsWith(".png")?png:"# Sample");
    links.push("["+basename(file)+"]("+pathToFileURL(path).href+")");
  }
  await writeFile(join(logs,"transcript.jsonl"),JSON.stringify({source:"MODEL",type:"PLANNER_RESPONSE",
    status:"DONE",step_index:1,created_at:new Date().toISOString(),content:links.join("\n")})+"\n");
  gw=await createGateway({stateDir:join(root,"state"),appKey,workspaceRoots,antigravityBrain:brain,
    antigravitySummaries:summary,antigravityUsageSnapshot:null,codexHome:join(root,"empty")});
  const port=await listen(gw.server);
  const get=path=>fetch("http://127.0.0.1:"+port+"/api/agents/sessions/"+encodeURIComponent(session)+path,
    {headers:{"x-pocket-app-key":appKey}});
  const [m]=(await (await get("/messages?limit=1")).json()).messages;
  assert.deepEqual(m.richRefs?.map(x=>x.label),["p.png","view.png","map.png"]);
  assert.deepEqual(m.documentRefs?.map(x=>x.label),["plan.md"]);
  for(const ref of m.richRefs) {
    const result=await get("/media/"+ref.mediaId+"/thumb");
    assert.equal(result.status,200);
    assert.equal(result.headers.get("content-type"),"image/webp");
    assert.ok((await result.arrayBuffer()).byteLength>0);
  }
  const doc=m.documentRefs[0];
  const r=await get("/messages?view=document&messageId=ag-1&refIndex="+doc.refIndex+"&rev="+doc.rev);
  assert.equal(r.status,200);
  assert.match(await r.text(),/# Sample/);
});
