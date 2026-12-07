import {test} from 'node:test';
import assert from 'node:assert/strict';
import {api} from '../src/api.ts';

test('API preserves JSON results and command payloads', async () => {
 globalThis.fetch=async (route, options)=>{
  assert.equal(route, '/api/command');
  assert.equal(options.method, 'POST');
  assert.deepEqual(JSON.parse(options.body), {action:'progress'});
  return Response.json({ok:true});
 };
 assert.deepEqual(await api('/api/command', {action:'progress'}), {ok:true});
});

test('plain HTTP 500 and malformed success responses show actionable errors', async () => {
 for (const status of [500, 200]) {
  globalThis.fetch=async ()=>new Response('Internal Server Error', {status});
  await assert.rejects(api('/api/brief'), new RegExp(`HTTP ${status}.*刷新状态`));
 }
});

test('JSON business errors keep their original detail', async () => {
 globalThis.fetch=async ()=>Response.json({error:'revision_conflict', detail:'请核对当前修订'}, {status:409});
 await assert.rejects(api('/api/command', {}), /请核对当前修订/);
});

test('expired sessions offer the local launcher', async () => {
 globalThis.fetch=async ()=>Response.json({error:'session_required'}, {status:401});
 await assert.rejects(api('/api/brief'), /OPEN.cmd/);
});
