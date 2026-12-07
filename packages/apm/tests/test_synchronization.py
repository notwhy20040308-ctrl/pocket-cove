import tempfile
"""Scope, recovery and delivery invariants for opted-in development sessions."""
from copy import deepcopy
import json
from pathlib import Path
import sqlite3
import unittest
import uuid
import queue
from types import SimpleNamespace
from datetime import datetime, timezone
from unittest.mock import patch
from fastapi.testclient import TestClient
from apm.service import create_app

from apm.runtime import Runtime, digest, file_digest, normalized_identity, spool, write_json
from apm.runtime_hook import handle, tool_fact, tool_path
from apm.synchronization import install, drain, inbox, registrations, consume_native, scan_registered, read_native, stage_message, enqueue
from apm.history import History
from apm.core import InputError


class PersistedItems:
    """Native list/read wire shapes with paging across a fixed source sequence."""
    def __init__(self, turns):
        self.turns=turns;self.calls=[]

    def request(self,method,params):
        self.calls.append((method,deepcopy(params)))
        if method=='thread/turns/list':
            values=[{'id':key} for key in self.turns]
        elif method=='thread/items/list':values=self.turns[params['turnId']]
        elif method=='thread/items/read':
            return {'data':[x for x in self.turns[params['turnId']] if x['item']['id'] in params['itemIds']]}
        else:raise AssertionError(method)
        start=int(params.get('cursor') or 0);end=start+params['limit']
        return {'data':deepcopy(values[start:end]),'nextCursor':str(end) if end<len(values) else None}



def _init_synthetic_release_repo(root: Path):
    repo = root / "release-repo"
    (repo / "scripts").mkdir(parents=True, exist_ok=True)
    subprocess = __import__("subprocess")
    for cmd in (
        ["git", "init", "--quiet", str(repo)],
        ["git", "-C", str(repo), "config", "user.name", "Test User"],
        ["git", "-C", str(repo), "config", "user.email", "test@example.com"],
    ):
        subprocess.run(cmd, check=True)
    review_mjs = repo / "scripts" / "review.mjs"
    review_mjs.write_text(
        """export function assertReviewRelease({ release }) {
  if (!release || release.verdict !== 'approved') throw Error('Unapproved');
  return {
    version: release.version,
    releaseDigest: release.releaseDigest,
    candidateDigest: release.candidateDigest,
    reviewedCommit: release.reviewedCommit,
  };
}
""",
        encoding="utf-8",
    )
    subprocess.run(["git", "-C", str(repo), "add", "."], check=True)
    subprocess.run(["git", "-C", str(repo), "commit", "-m", "init"], check=True, capture_output=True)
    head = subprocess.check_output(["git", "-C", str(repo), "rev-parse", "HEAD"], text=True).strip()
    release_meta = {
        "verdict": "approved",
        "version": "0.18.32",
        "releaseDigest": "rel-digest-01832",
        "candidateDigest": "cand-digest-01832",
        "reviewedCommit": head,
    }
    deployment_body = {
        "kind": "deployment",
        "verdict": "pass",
        "version": "0.18.32",
        "commit": head,
        "verifiedAt": "2026-11-05T12:00:00Z",
        "release": release_meta,
        "releaseDigest": "rel-digest-01832",
        "candidateDigest": "cand-digest-01832",
        "reviewedCommit": head,
        "health": {"app": "sample-service", "version": "0.18.32", "releaseCommit": head},
    }
    canonical_body = json.dumps(deployment_body, separators=(",", ":"), sort_keys=True, ensure_ascii=False)
    deployment = {**deployment_body, "digest": __import__("hashlib").sha256(canonical_body.encode("utf-8")).hexdigest()}
    outcome = {"outcome": "deployed", "version": "0.18.32", "commit": head}
    receipt_dir = root / "release-receipts"
    receipt_dir.mkdir(parents=True, exist_ok=True)
    write_json(receipt_dir / "deployment.json", deployment)
    write_json(receipt_dir / "outcome.json", outcome)
    return repo, receipt_dir, head

class SynchronizationTests(unittest.TestCase):
    def setUp(self):
        self._tmp = tempfile.TemporaryDirectory(ignore_cleanup_errors=True); self.addCleanup(self._tmp.cleanup); self.root = Path(self._tmp.name) / 'work'
        self.workspace = self.root/'source'; self.workspace.mkdir(parents=True)
        self.runtime = Runtime(self.root, initialize=True)
        install(self.runtime)
        History(self.root, initialize=True).close()
        self.owner = {'provider': 'apm-managed', 'instance': 'gui-cli-1', 'session': 'owner', 'workspace': str(self.workspace)}
        self.actual = {'provider': 'codex', 'instance': 'sampleapp-dev', 'session': 'delegate', 'workspace': str(self.root)}
        change = {'id': 'feature', 'title': '真实功能夹具', 'project': 'SampleApp', 'source_ref': 'fixture:human',
            'write_root': str(self.workspace), 'review_at': '2099-01-01T00:00:00Z', 'owner': 'owner',
            'authorization': {'status': 'approved', 'ref': 'fixture:human', 'scope': 'isolated tests'},
            'next_action': '提交真实产物'}
        self.apply('create', change=change)
        self.run = self.apply('start', change_id='feature', expected_revision=1, identity=self.owner)['run']
        source = write_json(self.root/'basis.json', {'phase': 'design_decision'})
        h = History(self.root)
        h.apply({'operation_id': 'history:fixture', 'action': 'import', 'manifest': {'schema': 1,
            'sources': [{'id': 's', 'project_id': 'sampleapp', 'kind': 'file', 'locator': str(source),
                'snapshot_path': str(source), 'sha256': file_digest(source), 'observed_at': '2026-11-01T00:00:00Z',
                'coverage': {'status': 'complete'}}],
            'facts': [{'id': 'f', 'source_id': 's', 'source_sha256': file_digest(source), 'entity_id': 'cap',
                'field': 'phase', 'value': 'design_decision', 'original_value': 'design_decision',
                'selector': {'kind': 'json', 'pointer': '/phase'}, 'temporal_role': 'historical'}],
            'projects': [{'id': 'sampleapp', 'title': '示例项目', 'based_on': ['f'],
                'assessed_at': '2026-11-01T00:00:00Z', 'current': {'formal_version': '0.18.25'}}],
            'entities': [{'id': 'cap', 'project_id': 'sampleapp', 'title': '能力', 'based_on': ['f'],
                'assessed_at': '2026-11-01T00:00:00Z',
                'current': {'phase': 'design_decision', 'state': 'waiting', 'owner': 'original', 'next_action': '原设计'}}]}})
        h.close()
        self.register()

    def tearDown(self):
        self.runtime.close()

    def apply(self, action, **fields):
        return self.runtime.apply({'operation_id': uuid.uuid4().hex, 'action': action, **fields})

    def register(self, **fields):
        return self.apply('register_session', identity=self.actual, run_id=self.run['id'],
            role='delegate', source_ref='fixture:explicit delegated task', entity_ids=['cap'], **fields)

    def handoff(self):
        artifact=self.workspace/'stage.txt';artifact.write_text('reviewable result')
        return self.apply('handoff',identity=self.actual,run_id=self.run['id'],
            expected_revision=self.runtime.get('changes','feature')['revision'],
            handoff={'result':'候选成果','validated_scope':'fixture','blockers':[], 'receiver':'reviewer',
                'next_action':'评审固定成果','artifacts':[{'path':str(artifact),'sha256':file_digest(artifact)}]})

    def delivery_policy(self):
        write_json(self.root/'sync/policy.json', {'recipients':['reviewer'],'codex_cli':'fixture-cli'})

    def resume_round(self):
        current=self.runtime.get('changes','feature')
        paused=self.apply('pause',change_id='feature',expected_revision=current['revision'],
            source_ref='fixture:human-pause',resume_condition='人类明确恢复')['change']
        approved=self.apply('authorize_resume',change_id='feature',expected_revision=paused['revision'],
            source_ref='fixture:human-resume',source_kind='human_record',pause_generation=paused['generation'],
            evidence_ref='fixture:original-human',verified_by='fixture:source-reader')['change']
        resumed=self.apply('resume',change_id='feature',expected_revision=approved['revision'],source_ref='fixture:human-resume')['change']
        return self.apply('start',change_id='feature',expected_revision=resumed['revision'],identity=self.owner)['run']

    def test_twenty_old_generation_deliveries_preserve_current_round_progress(self):
        self.delivery_policy()
        for _ in range(20):self.handoff()
        old=self.run
        self.run=self.resume_round()
        self.register()
        self.handoff()
        with patch('apm.synchronization.subprocess.run',return_value=SimpleNamespace(returncode=0,stdout='queued',stderr='')) as sender:
            drain(self.root,20);drain(self.root,20)
            self.assertEqual(sender.call_count,1)
        stages=inbox(self.runtime,'reviewer')
        self.assertEqual(sum(x['status']=='queued' for x in stages),1)
        self.assertEqual(self.runtime.resolve(self.actual)['id'],self.run['id'])
        self.assertEqual(self.runtime.resolve(self.actual,old['id'])['id'],old['id'])

    def test_registration_switch_uses_live_claim_and_preserves_active_assignment(self):
        other={**self.runtime.get('changes','feature'),'id':'other','title':'other'}
        self.apply('create',change=other)
        other_run=self.apply('start',change_id='other',expected_revision=1,identity={**self.owner,'session':'other-owner'})['run']
        with self.assertRaises(InputError) as caught:
            self.apply('register_session',identity=self.actual,run_id=other_run['id'],role='delegate',source_ref='fixture:second',entity_ids=[])
        self.assertEqual(caught.exception.error_code,'binding_in_use')
        old=self.run;self.run=self.resume_round();self.register()
        self.assertEqual(self.runtime.resolve(self.actual)['id'],self.run['id'])
        self.assertEqual(self.runtime.resolve(self.actual,old['id'])['id'],old['id'])

    def test_followup_progress_retains_original_handoff_delivery(self):
        self.delivery_policy();self.handoff()
        self.apply('progress',identity=self.actual,run_id=self.run['id'],expected_revision=3,
            summary='补充进展',next_action='等待结果')
        with patch('apm.synchronization.subprocess.run',return_value=SimpleNamespace(returncode=0,stdout='queued',stderr='')) as sender:
            drain(self.root)
            self.assertEqual(sender.call_count,1)
        self.assertIn('APM.cmd inbox --text',sender.call_args.args[0][-2])
        self.assertIn('评审固定成果',inbox(self.runtime,'reviewer',actionable=True)[0]['readable']['text'])
        self.assertEqual(inbox(self.runtime,'reviewer')[0]['status'],'queued')

    def test_receiver_ack_during_transport_survives_sender_receipt(self):
        self.delivery_policy();self.handoff()
        delivery=inbox(self.runtime,'reviewer')[0]
        def send(*args,**kwargs):
            self.apply('inbox_ack',delivery_id=delivery['id'],recipient='reviewer',receipt_ref='fixture:actual receiver accepted')
            return SimpleNamespace(returncode=0,stdout='queued',stderr='')
        with patch('apm.synchronization.subprocess.run',side_effect=send):drain(self.root)
        value=inbox(self.runtime,'reviewer')[0]
        self.assertEqual(value['status'],'acknowledged')
        self.assertEqual(value['receipt_ref'],'fixture:actual receiver accepted')
        self.assertEqual(value['transport']['exit_code'],0)

    def rework_stage(self, initiator):
        write_json(self.root/'sync/policy.json', {'recipients':['owner'],'codex_cli':'fixture-cli'})
        identity={**self.actual,'session':'owner'}
        self.apply('register_session',identity=identity,run_id=self.run['id'],
                   role='owner',source_ref='fixture:owner',entity_ids=[])
        candidate=self.workspace/'candidate.txt';candidate.write_text('fixed candidate')
        submitted=self.apply('submit',identity=self.actual,run_id=self.run['id'],expected_revision=2,
            artifact=str(candidate),receiver='owner',next_action='review',validation_ref='fixed',
            handoff={'result':'candidate','validated_scope':'fixture','blockers':[], 'receiver':'owner',
                     'next_action':'review','artifacts':[{'path':str(candidate),'sha256':file_digest(candidate)}]})['change']
        return self.apply('rework',change_id='feature',expected_revision=submitted['revision'],
            next_action='continue the approved experiment',source_ref='fixture:decision',initiator_session=initiator)['change']

    def test_finished_rework_and_old_submission_stay_in_history_without_desktop_queue(self):
        ready=self.rework_stage('owner')
        self.apply('start',change_id='feature',identity=self.owner,expected_revision=ready['revision'])
        write_json(self.root/'sync/policy.json', {'recipients':[],'codex_cli':'fixture-cli'})
        with patch('apm.synchronization.subprocess.run') as sender: drain(self.root)
        sender.assert_not_called()
        self.assertEqual([(x['kind'],x['status']) for x in inbox(self.runtime,'owner')],
            [('submit','acknowledged'),('rework','local_recorded')])

    def test_cross_session_rework_retires_before_first_dispatch_when_already_claimed(self):
        ready=self.rework_stage('delegate')
        self.apply('start',change_id='feature',identity=self.owner,expected_revision=ready['revision'])
        with patch('apm.synchronization.subprocess.run') as sender: drain(self.root)
        sender.assert_not_called()
        self.assertEqual(inbox(self.runtime,'owner')[-1]['status'],'acknowledged')
        self.assertFalse(inbox(self.runtime,'owner',actionable=True))

    def test_stale_notification_already_queued_withdraws_only_its_exact_submission(self):
        ready=self.rework_stage('delegate')
        reply=SimpleNamespace(returncode=0,stdout='Queued message stale-only for thread owner.\n',stderr='')
        with patch('apm.synchronization.subprocess.run',return_value=reply) as sender:
            drain(self.root)
        self.assertEqual(sender.call_count,1)
        message=sender.call_args.args[0][-2]
        self.assertIn('领取返工', message)
        self.assertIn('continue the approved experiment', inbox(self.runtime,'owner',actionable=True)[-1]['readable']['text'])
        self.apply('start',change_id='feature',identity=self.owner,expected_revision=ready['revision'])
        entries=[
            {'id':'unrelated','input':[{'type':'text','text':'quoted '+message}]},
            {'id':'copied-text','input':[{'type':'text','text':message}]},
            {'id':'stale-only','input':[{'type':'text','text':message}]},
        ]
        with patch('apm.native_reader.NativeReader') as reader, patch('apm.synchronization.subprocess.run') as sender:
            native=reader.return_value
            native.request.side_effect=[{'data':entries,'nextCursor':None},{'deleted':True}]
            drain(self.root)
            sender.assert_not_called()
            self.assertEqual(native.request.call_args.args,('thread/queue/delete',{
                'threadId':'owner','queuedSubmissionId':'stale-only'}))
        stages=inbox(self.runtime,'owner')
        self.assertEqual(stages[-1]['status'],'acknowledged')
        self.assertFalse(inbox(self.runtime,'owner',actionable=True))
        self.assertEqual(stages[-1]['withdrawal'],'removed')
        self.assertEqual(stages[-1]['stage']['state'],'ready')
        self.assertEqual(stages[-1]['current']['state'],'active')

    def test_real_root_c5_handoff_notifies_only_the_other_session(self):
        event=json.loads((Path(__file__).parent/'fixtures/root-handoff-c5.json').read_text(encoding='utf-8'))
        request=event['request'];change=event['result']['change'];recipient=request['identity']['session']
        self.assertEqual(change['handoff']['receiver'],recipient)
        self.runtime.put('changes',change)
        self.runtime.put('sync_sessions',{'id':'actual-root-registration','change_id':change['id'],
            'identity':request['identity'],'role':'owner','enabled':True,'run_id':event['result']['run_id'],'entity_ids':[]})
        self.runtime.db.execute('INSERT INTO events(sequence,id,kind,payload,created_at) VALUES(?,?,?,?,?)',
            (44142,request['operation_id'],'handoff',json.dumps(event),change['handoff']['recorded_at']))
        enqueue(self.runtime,44142,request,event['result'])
        enqueue(self.runtime,44142,request,event['result'])
        local=inbox(self.runtime,recipient)
        self.assertEqual(len(local),1)
        self.assertEqual(local[0]['id'],'stage-3c5eab37fb92ef8187e1a6f7c480b122fe9b71389cbdb0ed328b207d9843df3a')
        self.assertEqual(local[0]['status'],'local_recorded')
        for revision,actor,blockers in [(8,'other-executor',[]),(9,recipient,['需要当前负责人决定'])]:
            variant=deepcopy(event)
            variant['request']['identity']['session']=actor
            variant['request']['operation_id']='variant-'+str(revision)
            revised=variant['result']['change'];revised['revision']=revision
            revised['id']+='-case-'+str(revision);variant['request']['change_id']=revised['id']
            revised['handoff']['blockers']=blockers
            revised['handoff']['executor_identity']=variant['request']['identity']
            self.runtime.put('changes',revised)
            self.runtime.put('sync_sessions',{'id':'case-registration-'+str(revision),'change_id':revised['id'],
                'identity':request['identity'],'role':'owner','enabled':True,'run_id':event['result']['run_id'],'entity_ids':[]})
            self.runtime.db.execute('INSERT INTO events(sequence,id,kind,payload,created_at) VALUES(?,?,?,?,?)',
                (44142+revision,variant['request']['operation_id'],'handoff',json.dumps(variant),revised['handoff']['recorded_at']))
            enqueue(self.runtime,44142+revision,variant['request'],variant['result'])
        self.runtime.db.commit()
        self.assertEqual([row['status'] for row in inbox(self.runtime,recipient)],['local_recorded','pending','local_recorded'])
        write_json(self.root/'sync/policy.json',{'recipients':[recipient],'codex_cli':'fixture-cli'})
        with patch('apm.synchronization.subprocess.run',return_value=SimpleNamespace(returncode=0,stdout='queued',stderr='')) as desktop:
            drain(self.root)
        stages=inbox(self.runtime,recipient)
        self.assertEqual(stages[0]['status'],'local_recorded')
        self.assertEqual([row['status'] for row in stages],['local_recorded','queued','local_recorded'])
        self.assertEqual(desktop.call_count,1)

    def test_self_blocker_stays_in_ledger_after_explicit_boundary_is_satisfied(self):
        owner={**self.actual,'session':'owner'}
        self.apply('register_session',identity=owner,run_id=self.run['id'],role='owner',
            source_ref='fixture:owner',boundary_required=True)
        write_json(self.root/'sync/policy.json',{'recipients':['owner'],'codex_cli':'fixture-cli'})
        boundary=self.apply('check_boundary',identity=owner,run_id=self.run['id'])
        self.assertTrue(boundary['boundary_pending'])
        artifact=self.workspace/'blocked.txt';artifact.write_text('fixed candidate')
        handoff={'result':'候选成果','validated_scope':'fixture','blockers':['需要原负责人决定'],
            'receiver':'owner','next_action':'决定阻碍处理','artifacts':[{'path':str(artifact),'sha256':file_digest(artifact)}]}
        self.apply('submit',identity=owner,run_id=self.run['id'],expected_revision=2,
            artifact=str(artifact),receiver='owner',next_action=handoff['next_action'],validation_ref='fixture:check',handoff=handoff)
        with patch('apm.synchronization.subprocess.run',return_value=SimpleNamespace(returncode=0,stdout='queued',stderr='')) as desktop:
            drain(self.root)
        self.assertEqual(desktop.call_count,0)
        self.assertEqual([(x['kind'],x['status']) for x in inbox(self.runtime,'owner')],
            [('check_boundary','acknowledged'),('submit','local_recorded')])

    def test_completion_updates_ledger_without_requesting_more_work(self):
        write_json(self.root/'sync/policy.json',{'recipients':['owner'],'codex_cli':'fixture-cli'})
        for key,actor in [('unknown',None),('reviewer','reviewer')]:
            original=self.runtime.get('changes','feature')
            self.apply('create',change={**original,'id':key,'criteria':[{'id':'c1','expected':'fixed result'}]})
            run=self.apply('start',change_id=key,expected_revision=1,
                identity={**self.owner,'instance':key})['run']
            owner={**self.actual,'session':'owner','instance':key}
            self.apply('register_session',identity=owner,run_id=run['id'],role='owner',source_ref='fixture:owner')
            artifact=self.workspace/(key+'.txt');artifact.write_text('fixed result')
            handoff={'result':'固定成果','validated_scope':'fixture','blockers':[],'receiver':'owner',
                'next_action':'核对成果','artifacts':[{'path':str(artifact),'sha256':file_digest(artifact)}]}
            self.apply('submit',identity=owner,run_id=run['id'],expected_revision=2,artifact=str(artifact),
                receiver='owner',next_action=handoff['next_action'],validation_ref='fixture:check',handoff=handoff)
            self.apply('record_acceptance',change_id=key,expected_revision=3,criterion_id='c1',status='pass',
                evidence_path=str(artifact),verifier='reviewer',source_ref='fixture:verification')
            fields={'initiator_session':actor} if actor else {}
            self.apply('complete',change_id=key,expected_revision=4,source_ref='fixture:adoption',**fields)
        with patch('apm.synchronization.subprocess.run',return_value=SimpleNamespace(returncode=0,stdout='queued',stderr='')) as desktop:
            drain(self.root)
        self.assertEqual(desktop.call_count,0)
        self.assertEqual([x['status'] for x in inbox(self.runtime,'owner') if x['kind']=='complete'],
            ['local_recorded','local_recorded'])
        self.assertFalse(inbox(self.runtime,'owner',actionable=True))

    def test_stage_delivery_after_thousand_tool_facts_has_no_scan_starvation(self):
        for i in range(1000):
            self.apply('observe',identity=self.actual,run_id=self.run['id'],observation={
                'event':'PostToolUse','execution_fact':True,'tool_name':'apply_patch','tool_use_id':str(i),
                'tool_fact':{'status':'completed'}})
        self.delivery_policy();self.handoff()
        with patch('apm.synchronization.subprocess.run',return_value=SimpleNamespace(returncode=0,stdout='queued',stderr='')) as sender:
            drain(self.root,2000);drain(self.root,2000)
            self.assertEqual(sender.call_count,1)
        self.assertEqual(inbox(self.runtime,'reviewer')[0]['status'],'queued')

    def test_cross_project_assignment_and_prerequisite_wake_once(self):
        ledger_owner = 'ledger-owner'
        downstream = self.runtime.get('changes','feature')
        self.apply('create', initiator_session='owner', change={
            'id':'ledger-release', 'project':'FridgeLedger', 'title':'账本发布',
            'source_ref':downstream['source_ref'], 'owner':ledger_owner,
            'write_root':str(self.workspace), 'next_action':'采用账本并提交只读回执',
            'review_at':downstream['review_at'], 'authorization':downstream['authorization'],
            'unblocks':'feature', 'criteria':[{'id':'c1','expected':'正式验证'}],
        })
        write_json(self.root/'sync/policy.json',{'recipients':['owner'],'codex_cli':'fixture-cli'})
        fake = SimpleNamespace(returncode=0,stdout='queued',stderr='')
        with patch('apm.synchronization.subprocess.run',return_value=fake) as sender:
            drain(self.root)
            sender.assert_not_called()
        self.assertEqual([x['kind'] for x in inbox(self.runtime,ledger_owner,actionable=True)], ['create'])
        write_json(self.root/'sync/policy.json',{'recipients':['owner',ledger_owner],'codex_cli':'fixture-cli'})
        with patch('apm.synchronization.subprocess.run',return_value=fake) as sender:
            drain(self.root); drain(self.root)
            self.assertEqual(sender.call_count,1)
            self.assertIn('领取任务',sender.call_args.args[0][-2])
        identity = {**self.owner,'session':ledger_owner,'instance':'ledger'}
        run = self.apply('start',change_id='ledger-release',expected_revision=1,identity=identity)['run']
        self.assertFalse(inbox(self.runtime,ledger_owner,actionable=True))
        artifact = self.workspace/'verified-ledger.json'
        artifact.write_text('{"version":"0.2.1"}',encoding='utf-8')
        self.apply('submit',change_id='ledger-release',run_id=run['id'],identity=identity,expected_revision=2,
            artifact=str(artifact),receiver=ledger_owner,validation_ref='fixture:check',next_action='验收')
        self.assertFalse(inbox(self.runtime,'owner',actionable=True))
        self.apply('record_acceptance',change_id='ledger-release',expected_revision=3,
            criterion_id='c1',status='pass',evidence_path=str(artifact),verifier=ledger_owner,source_ref='fixture:verified')
        self.apply('complete',change_id='ledger-release',expected_revision=4,
            initiator_session=ledger_owner,source_ref='fixture:accepted')
        notification, = inbox(self.runtime,'owner',actionable=True)
        self.assertEqual(notification['kind'],'unblocked')
        self.assertEqual(notification['stage']['prerequisite']['artifact']['sha256'],file_digest(artifact))
        view = next(x for x in self.runtime.snapshot()['changes'] if x['id']=='feature')
        self.assertTrue(view['dependency_ready'])
        self.assertEqual(view['active_run_id'],self.run['id'])
        with patch('apm.synchronization.subprocess.run',return_value=fake) as sender:
            drain(self.root); drain(self.root)
            self.assertEqual(sender.call_count,1)
            self.assertIn('前置已完成，可接续',sender.call_args.args[0][-2])
        self.apply('progress',change_id='feature',expected_revision=2,run_id=self.run['id'],identity=self.owner,
            summary='已核对前置结果',next_action='集成')
        self.assertFalse(inbox(self.runtime,'owner',actionable=True))
        self.assertFalse(any(x.get('dependency_ready') for x in self.runtime.snapshot()['changes']))

    def test_revised_handoff_keeps_one_actionable_inbox_entry(self):
        self.handoff()
        prior, = inbox(self.runtime,'reviewer',actionable=True)
        handoff = dict(prior['stage']['handoff'], next_action='核对新的固定产物')
        self.apply('handoff',change_id='feature',expected_revision=3,identity=self.actual,
            run_id=self.run['id'],handoff=handoff)
        current, = inbox(self.runtime,'reviewer',actionable=True)
        self.assertNotEqual(current['id'],prior['id'])
        self.assertEqual(self.runtime.get('sync_outbox',prior['id'])['status'],'superseded')
        self.assertIn('核对新的固定产物',current['readable']['text'])

    def test_crashed_transport_reconciles_absent_found_and_unknown_before_retry(self):
        class Crash(BaseException): pass
        self.delivery_policy();self.handoff()
        with patch('apm.synchronization.subprocess.run',side_effect=Crash()):
            with self.assertRaises(Crash):drain(self.root)
        self.assertEqual(inbox(self.runtime,'reviewer')[0]['status'],'dispatching')
        with patch('apm.synchronization.reconcile_delivery',return_value='unavailable: fixture offline'), patch('apm.synchronization.subprocess.run') as sender:
            drain(self.root);sender.assert_not_called()
        self.assertEqual(inbox(self.runtime,'reviewer')[0]['status'],'delivery_uncertain')
        with patch('apm.synchronization.reconcile_delivery',return_value='absent'), patch('apm.synchronization.subprocess.run',return_value=SimpleNamespace(returncode=0,stdout='queued',stderr='')) as sender:
            drain(self.root);drain(self.root);self.assertEqual(sender.call_count,1)
        item=inbox(self.runtime,'reviewer')[0];item['status']='delivery_uncertain'
        self.runtime.put('sync_outbox',item);self.runtime.db.commit()
        with patch('apm.synchronization.reconcile_delivery',return_value='found'),patch('apm.synchronization.subprocess.run') as sender:
            drain(self.root);sender.assert_not_called()
        self.assertEqual(inbox(self.runtime,'reviewer')[0]['status'],'queued')

    def test_automatic_recovery_preserves_other_project_and_unregistered_sampleapp_spool(self):
        for key,project in [('other','Worldtree'),('unregistered','SampleApp')]:
            change={'id':key,'title':key,'project':project,'source_ref':'fixture:human','owner':key,
                'write_root':str(self.workspace),'next_action':'original','review_at':'2099-01-01T00:00:00Z',
                'authorization':{'status':'approved','ref':'fixture:human','scope':'isolated'}}
            self.apply('create',change=change);identity={**self.owner,'session':key}
            run=self.apply('start',change_id=key,identity=identity,expected_revision=1)['run']
            spool(self.root,{'operation_id':key+'-offline','action':'progress','identity':identity,'run_id':run['id'],
                'expected_revision':2,'summary':'offline','next_action':'pending'})
        spool(self.root,{'operation_id':'adopted-offline','action':'progress','identity':self.actual,'run_id':self.run['id'],
            'expected_revision':2,'summary':'registered offline','next_action':'审阅'})
        drain(self.root)
        self.assertEqual(self.runtime.get('changes','feature')['revision'],3)
        for key in ['other','unregistered']:
            self.assertEqual(self.runtime.get('changes',key)['revision'],2)
            self.assertEqual(self.runtime.get('changes',key)['next_action'],'original')
        self.assertEqual(len(list((self.root/'spool').glob('*.json'))),2)

    def test_actual_executor_preserves_owner_run_and_unknown_sessions(self):
        before = self.runtime.get('runs', self.run['id'])
        resolved = self.runtime.resolve(self.actual)
        self.assertEqual(resolved['id'], self.run['id'])
        self.assertEqual(resolved['session'], 'owner')
        payload = {'hook_event_name': 'PreToolUse', 'session_id': 'unknown', 'cwd': str(self.root), 'tool_use_id': 'a'}
        count = self.runtime.snapshot()['event_count']
        self.assertEqual(handle(self.root, payload, 'codex', 'sampleapp-dev', registered_only=True), {})
        self.assertEqual(self.runtime.snapshot()['event_count'], count)
        self.assertEqual(self.runtime.get('runs', self.run['id']), before)

    def test_handoff_requires_existing_exact_artifacts_and_keeps_task_active(self):
        base = {'change_id': 'feature', 'expected_revision': 2, 'identity': self.actual, 'run_id': self.run['id']}
        before = self.runtime.get('changes', 'feature')
        for invalid in [None, {'result': '旧话题已讨论'}]:
            with self.assertRaises(InputError): self.apply('handoff', handoff=invalid, **base)
        self.assertEqual(self.runtime.get('changes', 'feature'), before)
        artifact = self.workspace/'candidate.json'; artifact.write_text('{"result":true}', encoding='utf-8')
        handoff = {'result': '功能候选已交付', 'validated_scope': 'isolated CLI', 'blockers': [],
            'receiver': 'reviewer', 'next_action': '评审固定产物',
            'artifacts': [{'path': str(artifact), 'sha256': file_digest(artifact)}]}
        result = self.apply('handoff', handoff=handoff, **base)
        self.assertEqual(result['change']['state'], 'active')
        self.assertEqual(result['change']['active_run_id'], self.run['id'])
        outbox = inbox(self.runtime, 'reviewer')
        self.assertEqual(len(outbox), 1)
        with self.assertRaises(InputError):
            self.apply('inbox_ack', delivery_id=outbox[0]['id'], recipient='other', receipt_ref='fake')
        self.apply('inbox_ack', delivery_id=outbox[0]['id'], recipient='reviewer', receipt_ref='fixture:received')
        self.assertEqual(inbox(self.runtime, 'reviewer')[0]['status'], 'acknowledged')
        artifact.write_text('changed')
        with self.assertRaises(InputError):
            self.apply('handoff', handoff=handoff, **{**base, 'expected_revision': 3})

    def test_projection_and_spool_replay_are_idempotent_and_preserve_business_judgment(self):
        request = {'operation_id': 'stable-progress', 'action': 'progress', 'identity': self.actual,
            'run_id': self.run['id'], 'expected_revision': 2, 'summary': '实测已保存', 'next_action': '审阅'}
        spool(self.root, request)
        drain(self.root); first = self.runtime.snapshot()['event_count']
        drain(self.root)
        self.assertEqual(self.runtime.snapshot()['event_count'], first)
        h = History(self.root)
        try:
            cap = h.get('history_entities', 'cap')
            self.assertEqual(cap['current']['runtime_task_revision'], 3)
            self.assertEqual(cap['current']['phase'], 'design_decision')
            self.assertEqual(cap['current']['state'], 'waiting')
            self.assertEqual(h.get('history_projects', 'sampleapp')['current']['formal_version'], '0.18.25')
        finally: h.close()
        self.assertEqual(self.runtime.get('changes', 'feature')['state'], 'active')

    def test_native_long_command_poll_keeps_original_run_and_exit_result(self):
        def hook(event, tool, ident, response=None, args=None):
            tool_input={'workdir':str(self.workspace),**(args or {})} if tool=='Bash' else (args or {})
            return handle(self.root, {'hook_event_name': event, 'session_id': 'delegate', 'cwd': str(self.root),
                'turn_id': 't1', 'tool_use_id': ident, 'tool_name': tool,
                'tool_input': tool_input, 'tool_response': response}, 'codex', 'sampleapp-dev', registered_only=True)
        hook('PreToolUse', 'Bash', 'launch')
        hook('PostToolUse', 'Bash', 'launch', {'session_id': 123})
        self.apply('pause', change_id='feature', expected_revision=2, source_ref='fixture:pause', resume_condition='人类恢复')
        hook('PreToolUse', 'write_stdin', 'poll', args={'session_id': 123})
        hook('PostToolUse', 'write_stdin', 'poll', {'exit_code': 7, 'output': 'failure'})
        events = self.runtime.event_page(0, 200)['events']
        observed = [e['payload']['result'] for e in events if e['kind']=='observe']
        self.assertEqual([x['observation']['tool_fact']['status'] for x in observed], ['running', 'failed'])
        self.assertTrue(all(x['run_id']==self.run['id'] for x in observed))
        self.assertEqual(observed[-1]['observation']['executor_identity']['session'], 'delegate')
        self.assertEqual(self.runtime.get('changes', 'feature')['state'], 'paused')

    def test_claim_adopted_project_rebinds_closed_turn_without_reassigning_old_tools(self):
        def hook(event, tool=None, tool_id=None, args=None, response=None):
            return handle(self.root, {'hook_event_name': event, 'session_id': 'delegate',
                'cwd': str(self.root), 'turn_id': 'cross-project-turn', 'tool_name': tool,
                'tool_use_id': tool_id, 'tool_input': args, 'tool_response': response},
                'codex', 'sampleapp-dev', registered_only=True)

        def patch_gate(tool_id, path):
            return hook('PreToolUse', 'apply_patch', tool_id,
                        {'command': f'*** Add File: {path}'})['hookSpecificOutput']

        observer = {**self.actual, 'workspace': str(self.workspace)}
        self.apply('register_session', identity=observer, run_id=self.run['id'], role='delegate',
                   capture_scope='session', source_ref='fixture:session observation')
        hook('UserPromptSubmit')
        hook('PreToolUse', 'Bash', 'old-tool', {'workdir': str(self.workspace)})
        artifact = self.workspace / 'final.txt'
        artifact.write_text('fixed result', encoding='utf-8')
        self.apply('submit', identity=self.actual, run_id=self.run['id'], expected_revision=2,
                   artifact=str(artifact), receiver='owner', next_action='核对成果',
                   validation_ref='fixture:validation', handoff={
                       'result': '固定成果', 'validated_scope': 'fixture', 'blockers': [],
                       'receiver': 'owner', 'next_action': '核对成果',
                       'artifacts': [{'path': str(artifact), 'sha256': file_digest(artifact)}]})

        project_dir = self.root / 'agent-pocket'
        project_dir.mkdir()
        self.apply('create', change={**self.runtime.get('changes', 'feature'),
                   'id': 'pocket-design', 'owner': 'delegate', 'project': 'Agent-Pocket',
                   'write_root': str(project_dir)})
        identity = {**self.owner, 'session': 'delegate', 'workspace': str(project_dir)}
        target = project_dir / 'architecture.md'
        first = self.apply('start', change_id='pocket-design', expected_revision=1, identity=identity)
        self.assertNotIn('registration', first)
        self.assertIn('run_closed', patch_gate('unadopted-patch', target)['permissionDecisionReason'])

        self.apply('register_project', project='agent-pocket', write_root=str(project_dir),
                   evidence_root=str(project_dir), source_ref='fixture:approved', approval_ref='fixture:human')
        second = self.apply('start', change_id='pocket-design', expected_revision=2, identity=identity)
        self.assertEqual(second['run']['id'], first['run']['id'])
        observation = registrations(self.runtime, observer)[0]
        self.assertTrue(observation['enabled'])
        self.assertEqual(observation['run_id'], self.run['id'])
        self.assertEqual(second['registration']['write_root'], normalized_identity(identity)['workspace'])
        self.assertEqual(patch_gate('new-patch', target)['permissionDecision'], 'allow')
        self.assertIn('outside', patch_gate('cross-scope', self.workspace / 'other.py')['permissionDecisionReason'])
        hook('PostToolUse', 'apply_patch', 'new-patch', {'command': f'*** Add File: {target}'}, {'exit_code': 0})
        hook('PostToolUse', 'Bash', 'old-tool', {'workdir': str(self.workspace)}, {'exit_code': 0})

        observed = {event['payload']['result']['observation']['tool_use_id']:
                    event['payload']['result']['run_id']
                    for event in self.runtime.event_page(0, 200)['events'] if event['kind'] == 'observe'}
        self.assertEqual(observed['new-patch'], second['run']['id'])
        self.assertEqual(observed['old-tool'], self.run['id'])

    def test_closed_turn_allows_only_the_current_registered_task_write(self):
        def hook(event, tool=None, tool_id=None, args=None, response=None):
            return handle(self.root, {'hook_event_name':event, 'session_id':'delegate', 'cwd':str(self.root),
                'turn_id':'same-turn', 'tool_name':tool, 'tool_use_id':tool_id, 'tool_input':args,
                'tool_response':response}, 'codex', 'sampleapp-dev', registered_only=True)

        def patch_gate(tool_id, path, **extra):
            return hook('PreToolUse', 'apply_patch', tool_id, {'command':f'*** Add File: {path}', **extra})['hookSpecificOutput']

        identity = normalized_identity(self.actual)
        hook('UserPromptSubmit')
        turn = self.root/'turn-bindings'/(digest({'identity':identity, 'turn_id':'same-turn'})+'.json')
        original_turn = turn.read_bytes()
        hook('PreToolUse', 'Bash', 'launch', {'workdir':str(self.workspace)})
        hook('PostToolUse', 'Bash', 'launch', {'workdir':str(self.workspace)}, {'session_id':123})
        original_tool = tool_path(self.root, identity, 'launch').read_bytes()
        artifact = self.workspace/'candidate.txt'
        artifact.write_text('fixed result', encoding='utf-8')
        handoff = {'result':'固定成果','validated_scope':'fixture','blockers':[],'receiver':'owner',
            'next_action':'核对成果','artifacts':[{'path':str(artifact),'sha256':file_digest(artifact)}]}
        self.apply('submit', identity=self.actual, run_id=self.run['id'], expected_revision=2,
            artifact=str(artifact), receiver='owner', next_action=handoff['next_action'],
            validation_ref='fixture:validation', handoff=handoff)

        new_root = self.root/'successor'
        new_root.mkdir()
        self.apply('create', change={**self.runtime.get('changes','feature'), 'id':'successor',
            'owner':'delegate', 'write_root':str(new_root)})
        successor = self.apply('start', change_id='successor', expected_revision=1,
            identity={**self.owner, 'session':'delegate', 'workspace':str(new_root)})['run']
        target = new_root/'code.py'
        self.assertIn('run_closed', patch_gate('unregistered', target)['permissionDecisionReason'])
        self.apply('register_session', identity=self.actual, run_id=successor['id'], role='owner',
            source_ref='fixture:successor')
        self.assertEqual(patch_gate('successor', target)['permissionDecision'],'allow')
        self.assertIn('outside', patch_gate('cross-scope', self.workspace/'code.py')['permissionDecisionReason'])
        self.assertIn('run_closed', patch_gate('old-process', target, session_id=123)['permissionDecisionReason'])
        hook('PostToolUse','apply_patch','successor',{'command':f'*** Add File: {target}'},{'exit_code':0})
        hook('PreToolUse','write_stdin','old-poll',{'session_id':123})
        hook('PostToolUse','write_stdin','old-poll',{'session_id':123},{'exit_code':7})
        observed = {e['payload']['result']['observation']['tool_use_id']:e['payload']['result']['run_id']
            for e in self.runtime.event_page(0,200)['events'] if e['kind']=='observe'}
        self.assertEqual(observed['successor'],successor['id'])
        self.assertEqual(observed['old-poll'],self.run['id'])
        self.assertEqual(turn.read_bytes(),original_turn)
        self.assertEqual(tool_path(self.root,identity,'launch').read_bytes(),original_tool)
        self.apply('pause', change_id='successor', expected_revision=2, source_ref='fixture:pause',
            resume_condition='explicit human resume')
        self.assertIn('paused',patch_gate('paused',target)['permissionDecisionReason'])

    def test_tool_fact_uses_observable_status(self):
        for response, status in [({'exit_code': 0}, 'completed'), ({'exit_code': 3}, 'failed'),
            ({'session_id': 45}, 'running'), ({'isError': True}, 'failed'), ('Process exited with code 0', 'completed'),
            ('unstructured MCP content', 'recorded')]:
            with self.subTest(response=response):
                self.assertEqual(tool_fact({'tool_response': response})['status'], status)

    def test_exact_native_completion_adds_exit_fact_and_rejects_another_item(self):
        pending = {'id': 'native-fixture', 'identity': self.actual, 'run_id': self.run['id'],
            'turn_id': 't1', 'tool_use_id': 'exec-1', 'raw_hook_ref': 'fixture:raw-empty-bash', 'status': 'pending'}
        item = {'type': 'commandExecution', 'id': 'exec-1', 'status': 'failed', 'exitCode': 7,
            'processId': 'p1', 'aggregatedOutput': None}
        with self.assertRaises(InputError): consume_native(self.runtime, pending, {**item, 'id': 'exec-2'})
        result = consume_native(self.runtime, pending, item)
        self.assertEqual(result['status'], 'failed'); self.assertEqual(result['exit_code'], 7)
        count = self.runtime.snapshot()['event_count']
        consume_native(self.runtime, pending, item)
        self.assertEqual(self.runtime.snapshot()['event_count'], count)
        self.assertEqual(self.runtime.get('changes', 'feature')['state'], 'active')

    def native_entry(self, ident, *, turn='t1', started=None, status='completed', code=0, **fields):
        registration=registrations(self.runtime,self.actual)[-1]
        timestamp=int(datetime.fromisoformat(registration['registered_at']).timestamp()*1000)+100
        return {'turnId':turn,'startedAtMs':started if started is not None else timestamp,
            'completedAtMs':None if status=='inProgress' else timestamp+20,
            'item':{'type':'commandExecution','id':ident,'status':status,'exitCode':code,
                'cwd':str(self.workspace),'processId':'fixture-process',**fields}}

    def native_events(self):
        return [e['payload']['result'] for e in self.runtime.event_page(0,200)['events']
            if e['kind'] in {'observe','session_observation'} and e['payload']['result']['observation'].get('source_kind')=='native_persisted_item']

    def test_native_scan_uses_registration_time_and_execution_cwd_with_zero_tool_notifications(self):
        current=self.native_entry('exit-seven',code=7)
        old=self.native_entry('before-registration',started=current['startedAtMs']-1000)
        mcp=self.native_entry('mcp-failure',type='mcpToolCall',server='fixture',tool='lookup',result={'isError':True})
        reader=PersistedItems({'t1':[mcp,current,old]})
        scan_registered(self.root,reader)
        events=self.native_events()
        self.assertEqual({x['observation']['tool_use_id'] for x in events},{'exit-seven','mcp-failure'})
        self.assertTrue(all(x['observation']['tool_fact']['status']=='failed' for x in events))
        self.assertTrue(all(x['observation']['executor_identity']==registrations(self.runtime,self.actual)[0]['identity'] for x in events))
        self.assertTrue(all(x['observation']['execution_workspace']==str(self.workspace) for x in events))
        self.assertTrue(all(params['threadId']=='delegate' for _,params in reader.calls))
        self.assertTrue(all(json.loads(x[0]).get('recipient') is None for x in self.runtime.db.execute('SELECT payload FROM sync_outbox')))
        self.assertEqual(datetime.fromisoformat(events[1]['observation']['occurred_at']).timestamp()*1000,current['completedAtMs'])

    def test_native_scan_pages_turns_and_items_with_small_batches_and_new_head(self):
        reader=PersistedItems({f't{n}':[self.native_entry(f'item-{n}-{j}',turn=f't{n}') for j in range(3)] for n in range(8)})
        scan_registered(self.root,reader,2)
        reader.turns={'new':[self.native_entry('new-item',turn='new')],**reader.turns}
        for _ in range(25):scan_registered(self.root,reader,2)
        expected={f'item-{n}-{j}' for n in range(8) for j in range(3)}|{'new-item'}
        self.assertEqual({x['observation']['tool_use_id'] for x in self.native_events()},expected)
        count=len(self.native_events())
        scan_registered(self.root,reader,2)
        self.assertEqual(len(self.native_events()),count)

    def test_native_scan_budget_preserves_unvisited_turns(self):
        reader=PersistedItems({f't{n}':[self.native_entry(f'item-{n}',turn=f't{n}')] for n in range(6)})
        with patch('apm.synchronization.time.monotonic',side_effect=[0,0,0,6]):scan_registered(self.root,reader)
        for _ in range(3):scan_registered(self.root,reader)
        self.assertEqual({x['observation']['tool_use_id'] for x in self.native_events()},{f'item-{n}' for n in range(6)})

    def test_unavailable_registered_chat_keeps_other_chat_capture_moving(self):
        healthy={**self.actual,'session':'healthy'}
        self.apply('register_session',identity=healthy,run_id=self.run['id'],role='delegate',source_ref='fixture:second executor')
        reader=PersistedItems({'t1':[self.native_entry('healthy-tool')]})
        original=reader.request
        def request(method,params):
            if params['threadId']=='delegate':raise ValueError('fixture:chat unavailable')
            return original(method,params)
        reader.request=request
        scan_registered(self.root,reader)
        self.assertEqual([x['observation']['tool_use_id'] for x in self.native_events()],['healthy-tool'])
        errors=[json.loads(x[0]) for x in self.runtime.db.execute('SELECT payload FROM sync_cursors')]
        self.assertTrue(any(x.get('last_error')=='fixture:chat unavailable' for x in errors))

    def test_reregistration_preserves_source_start_and_late_completion_original_run(self):
        before=registrations(self.runtime,self.actual)[0]['registered_at']
        item=self.native_entry('long-tool',status='inProgress',code=None)
        reader=PersistedItems({'t1':[item]})
        scan_registered(self.root,reader)
        future=datetime.fromtimestamp(item['startedAtMs']/1000+10,timezone.utc).isoformat()
        with patch('apm.synchronization.now',return_value=future):self.register()
        self.assertEqual(registrations(self.runtime,self.actual)[0]['registered_at'],before)
        original=self.run
        self.run=self.resume_round()
        with patch('apm.synchronization.now',return_value=future):self.register()
        reader.turns['t1'][0]['item'].update(status='completed',exitCode=7)
        reader.turns['t1'][0]['completedAtMs']=item['startedAtMs']+11000
        read_native(self.root,reader)
        events=self.native_events()
        self.assertEqual([x['observation']['tool_fact']['status'] for x in events],['running','failed'])
        self.assertTrue(all(x['run_id']==original['id'] for x in events))
        self.assertEqual(self.runtime.get('changes','feature')['active_run_id'],self.run['id'])
        self.assertEqual(self.runtime.get('changes','feature')['state'],'active')

    def test_completion_recovery_rotates_past_twenty_persistent_pending_items(self):
        for mode in ['running','unavailable']:
            with self.subTest(mode=mode):
                entries=[]
                for n in range(21):
                    entry=self.native_entry(f'{mode}-{n}',status='inProgress',code=None)
                    entries.append(entry)
                    pending={'id':'native-'+digest({'identity':self.actual,'tool':entry['item']['id']}),'identity':self.actual,'run_id':self.run['id'],
                        'turn_id':'t1','tool_use_id':entry['item']['id']}
                    consume_native(self.runtime,pending,entry['item'],entry)
                entries[-1]['item'].update(status='completed',exitCode=7)
                reader=PersistedItems({'t1':entries})
                original=reader.request
                def request(method,params):
                    if mode=='unavailable' and params['itemIds'][0]!=entries[-1]['item']['id']:
                        raise ValueError('fixture:temporarily unavailable')
                    return original(method,params)
                reader.request=request
                for _ in range(4):read_native(self.root,reader,20)
                events=[x for x in self.native_events() if x['observation']['tool_use_id']==entries[-1]['item']['id']]
                self.assertEqual([x['observation']['tool_fact']['status'] for x in events],['running','failed'])
                self.assertTrue(all(x['run_id']==self.run['id'] for x in events))

    def test_completion_rotation_survives_budget_timeout_and_runtime_restart(self):
        entries=[self.native_entry(f'budget-{n}',status='inProgress',code=None) for n in range(2)]
        for entry in entries:
            consume_native(self.runtime,{'id':entry['item']['id'],'identity':self.actual,'run_id':self.run['id'],
                'turn_id':'t1','tool_use_id':entry['item']['id']},entry['item'],entry)
        reader=PersistedItems({'t1':entries})
        original=reader.request
        def request(method,params):
            if params['itemIds']==['budget-0']:raise queue.Empty()
            return original(method,params)
        reader.request=request
        with patch('apm.synchronization.time.monotonic',side_effect=[0,0,6]):read_native(self.root,reader)
        entries[-1]['item'].update(status='completed',exitCode=7)
        read_native(self.root,reader)
        target=[x for x in self.native_events() if x['observation']['tool_use_id']=='budget-1']
        self.assertEqual([x['observation']['tool_fact']['status'] for x in target],['running','failed'])

    def test_release_notice_and_inbox_preserve_event_and_read_current_continuation(self):
        self.handoff()
        event=inbox(self.runtime,'reviewer')[0]
        self.apply('progress',identity=self.actual,run_id=self.run['id'],expected_revision=3,
            summary='采用已完成',next_action='继续真实工具采集。')
        current=self.runtime.get('changes','feature')
        release={**event,'kind':'record_release','stage':{**event['stage'],
            'next_action':'采用旧候选','release':{'version':'0.18.33','commit':'reviewed-commit'}}}
        message=stage_message(release,current)
        self.assertIn('结论：已采用 0.18.33',message)
        self.assertIn('reviewed-commit',message)
        self.assertIn('当前：进行中',message)
        self.assertIn('下一步：继续真实工具采集。',message)
        self.assertNotIn('采用旧候选',message)
        self.assertNotIn('。。',message)
        read=inbox(self.runtime,'reviewer')[0]
        self.assertEqual(read['stage'],event['stage'])
        self.assertEqual(read['current']['next_action'],'继续真实工具采集。')
        self.assertNotIn('current',self.runtime.get('sync_outbox',event['id']))

    def test_coordinator_interleaving_records_session_facts_and_explicit_business_handoff(self):
        self.register(capture_scope='session')
        other={**self.runtime.get('changes','feature'),'id':'second-feature','title':'第二事项'}
        self.apply('create',change=other)
        before=[self.runtime.get('changes',key) for key in ['feature','second-feature']]
        reader=PersistedItems({'t1':[
            self.native_entry('first-business-command',command='APM.cmd show feature'),
            self.native_entry('second-business-command',command='APM.cmd show second-feature')]})
        scan_registered(self.root,reader);scan_registered(self.root,reader)
        events=self.native_events()
        self.assertEqual(len(events),2)
        self.assertTrue(all(x.get('run_id') is None and x['scope']=='session' for x in events))
        self.assertEqual([self.runtime.get('changes',key) for key in ['feature','second-feature']],before)
        self.assertEqual(self.runtime.get('runs',self.run['id'])['last_observed_at'],None)
        handoff=self.handoff()
        self.assertEqual(handoff['run_id'],self.run['id'])
        self.assertEqual(len(inbox(self.runtime,'reviewer')),1)
        page=self.runtime.event_page(0,200)['events'];sequence=next(e['sequence'] for e in page if e['kind']=='session_observation')
        with TestClient(create_app(self.root,'fixture-token'),base_url='http://127.0.0.1:8766') as client:
            response=client.get(f'/api/observation/{sequence}',headers={'Authorization':'Bearer fixture-token'})
        self.assertEqual(response.status_code,200)
        self.assertEqual(response.json()['sha256'],events[0]['observation']['payload_sha256'])

    def test_legacy_session_recovery_retains_original_source_and_task_state(self):
        self.register(capture_scope='session')
        before=self.runtime.get('changes','feature')
        raw=write_json(self.root/'legacy-source.json',{'event':'Stop','session':'delegate'})
        observation={'raw_ref':str(raw),'payload_sha256':file_digest(raw),'executor_identity':self.actual}
        pending=self.apply('unresolved_observation',identity=self.actual,change_id='feature',observation=observation)['observation']
        fields={'observation_id':pending['id'],'scope':'session','run_id':self.run['id'],
                'source_ref':'fixture:legacy-entry-recovery','reason':'Original registration captures session facts'}
        request={'operation_id':'recover-session','action':'correlate_observation',**fields}
        result=self.runtime.apply(request)
        count=self.runtime.snapshot()['event_count']
        self.assertEqual(self.runtime.apply(request),result)
        self.assertEqual(self.runtime.snapshot()['event_count'],count)
        self.apply('correlate_observation',**{**fields,'source_ref':'fixture:later-retry'})
        saved=self.runtime.get('unresolved',pending['id'])
        self.assertEqual(saved['request']['observation'],observation)
        self.assertEqual(saved['correlation_source'],fields['source_ref'])
        self.assertEqual(saved['scope'],'session')
        self.assertEqual(self.runtime.snapshot()['observations_needing_correlation'],[])
        self.assertEqual(self.runtime.get('changes','feature'),before)
        self.assertFalse(any(e['kind']=='correlate_observation' for e in self.runtime.event_page(change_id='feature')['events']))
        sequence=next(e['sequence'] for e in self.runtime.event_page()['events'] if e['id']=='recover-session')
        with TestClient(create_app(self.root,'fixture-token'),base_url='http://127.0.0.1:8766') as client:
            response=client.get(f'/api/observation/{sequence}',headers={'Authorization':'Bearer fixture-token'})
        self.assertEqual(response.status_code,200)
        self.assertEqual(response.json()['sha256'],file_digest(raw))
        with self.assertRaises(InputError) as caught:
            self.apply('correlate_observation',**{**fields,'scope':'task'})
        self.assertEqual(caught.exception.error_code,'correlation_scope_conflict')

    def test_session_recovery_uses_registration_at_original_observation(self):
        pending=self.apply('unresolved_observation',identity=self.actual,observation={'event':'Stop'})['observation']
        self.register(capture_scope='session')
        with self.assertRaises(InputError) as caught:
            self.apply('correlate_observation',observation_id=pending['id'],scope='session',
                source_ref='fixture:later-session-mode',reason='Mode changed after original event')
        self.assertEqual(caught.exception.error_code,'session_scope_unconfirmed')
        self.assertEqual(self.runtime.get('unresolved',pending['id'])['status'],'needs_correlation')
        self.apply('correlate_observation',observation_id=pending['id'],run_id=self.run['id'],
            source_ref='fixture:original-task-mode',reason='Explicit original task association')
        self.assertEqual(self.runtime.get('unresolved',pending['id'])['run_id'],self.run['id'])

    def test_delegate_workdir_mismatch_and_unknown_tool_context_stay_session_scoped(self):
        inside=self.native_entry('inside')
        outside=self.native_entry('outside',cwd=str(self.root))
        unknown=self.native_entry('unknown',type='mcpToolCall',server='fixture',tool='read')
        unknown['item'].pop('cwd')
        patch_inside=self.native_entry('patch-inside',type='fileChange',changes=[{'path':str(self.workspace/'a.py')}])
        patch_inside['item'].pop('cwd')
        patch_outside=self.native_entry('patch-outside',type='fileChange',changes=[{'path':str(self.root/'b.py')}])
        patch_outside['item'].pop('cwd')
        reader=PersistedItems({'t1':[inside,outside,unknown,patch_inside,patch_outside]})
        scan_registered(self.root,reader)
        events=self.native_events()
        task={x['observation']['tool_use_id'] for x in events if x.get('run_id')==self.run['id']}
        session={x['observation']['tool_use_id'] for x in events if x.get('scope')=='session'}
        self.assertEqual(task,{'inside','patch-inside'})
        self.assertEqual(session,{'outside','unknown','patch-outside'})
        self.assertTrue(all(x['observation']['execution_workspace'] is None for x in events
            if x['observation']['tool_use_id'] in {'unknown','patch-inside','patch-outside'}))

    def test_coordinator_hook_context_and_stop_preserve_session_scope(self):
        self.register(capture_scope='session',boundary_required=True)
        results=[]
        for event in ['SessionStart','UserPromptSubmit','PreToolUse','PostToolUse','Stop']:
            results.append(handle(self.root,{'hook_event_name':event,'session_id':'delegate','cwd':str(self.root),
                'turn_id':'coordinator-turn','tool_use_id':'coordinator-tool','tool_name':'Bash',
                'tool_input':{'workdir':str(self.workspace)},'tool_response':{'exit_code':0}},
                'codex','sampleapp-dev',registered_only=True))
        self.assertEqual(json.loads(results[0]['hookSpecificOutput']['additionalContext'])['scope'],'session')
        self.assertEqual(results[-1],{})
        self.assertEqual(self.runtime.get('runs',self.run['id'])['last_observed_at'],None)
        self.assertEqual(self.runtime.get('changes','feature')['state'],'active')
        self.assertEqual(len([e for e in self.runtime.event_page(0,200)['events'] if e['kind']=='session_observation']),5)

    def test_session_spool_recovers_registered_executor_and_preserves_unknown_actor(self):
        for session in ['delegate','outside-registration']:
            spool(self.root,{'operation_id':'offline-session-'+session,'action':'session_observation',
                'identity':{**self.actual,'session':session},'observation':{'event':'Interrupt','execution_fact':False}})
        drain(self.root,deliver_stage=False)
        events=[e for e in self.runtime.event_page(0,200)['events'] if e['kind']=='session_observation']
        self.assertEqual([e['payload']['request']['identity']['session'] for e in events],['delegate'])
        count=self.runtime.snapshot()['event_count'];drain(self.root,deliver_stage=False)
        self.assertEqual(self.runtime.snapshot()['event_count'],count)
        self.assertTrue(any('outside-registration' in p.read_text() for p in (self.root/'spool').glob('*.json')))

    def test_real_hook_registration_read_lock_keeps_session_envelope_and_recovers(self):
        for event,scope in [('PostToolUse','session'),('Interrupt','session'),('PostToolUse','task')]:
            with self.subTest(event=event,scope=scope):
                self.register(capture_scope=scope)
                payload={'hook_event_name':event,'session_id':'delegate','cwd':str(self.root),
                    'turn_id':event+'-'+scope,'tool_use_id':'locked-'+scope,'tool_name':'Bash',
                    'tool_input':{'workdir':str(self.root) if scope=='task' else str(self.workspace)},
                    'tool_response':{'exit_code':0}}
                self.runtime.close()
                locker=sqlite3.connect(self.root/'a0.sqlite3',timeout=.1)
                locker.execute('PRAGMA locking_mode=EXCLUSIVE');locker.execute('BEGIN EXCLUSIVE')
                locker.execute('UPDATE sync_meta SET version=version')
                try:
                    handle(self.root,payload,'codex','sampleapp-dev',registered_only=True)
                    self.assertEqual(handle(self.root,{**payload,'session_id':'unknown'},'codex',
                        'sampleapp-dev',registered_only=True),{})
                finally:locker.rollback();locker.close();self.runtime=Runtime(self.root)
                pending=[json.loads(p.read_text()) for p in (self.root/'spool').glob('*.json')]
                self.assertEqual([x['action'] for x in pending],['session_observation'])
                drain(self.root,deliver_stage=False)
                self.assertEqual(list((self.root/'spool').glob('*.json')),[])
                count=self.runtime.snapshot()['event_count']
                handle(self.root,payload,'codex','sampleapp-dev',registered_only=True)
                drain(self.root,deliver_stage=False)
                self.assertEqual(self.runtime.snapshot()['event_count'],count)
                self.assertEqual(self.runtime.get('changes','feature')['state'],'active')

    def test_completion_cycles_retry_old_item_while_new_slow_items_arrive(self):
        entries=[self.native_entry('original',status='inProgress',code=None)]
        reader=PersistedItems({'t1':entries});original=reader.request;clock=[0]
        def request(method,params):
            if method=='thread/items/read' and (params['itemIds']!=['original'] or entries[-1]['item']['status']=='inProgress'):
                clock[0]+=5.1;raise queue.Empty()
            return original(method,params)
        reader.request=request
        with patch('apm.synchronization.time.monotonic',side_effect=lambda:clock[0]):
            scan_registered(self.root,reader);read_native(self.root,reader)
            entries[-1]['item'].update(status='completed',exitCode=7)
            for n in range(8):
                entries.insert(0,self.native_entry(f'new-slow-{n}',status='inProgress',code=None))
                scan_registered(self.root,reader);read_native(self.root,reader)
        observed=[x['observation']['tool_fact']['status'] for x in self.native_events() if x['observation']['tool_use_id']=='original']
        self.assertEqual(observed,['running','failed'])

    def test_scan_stops_old_backfill_and_reads_new_head_on_next_round(self):
        reader=PersistedItems({'old':[self.native_entry('old-item')]})
        original=reader.request
        registered=datetime.fromisoformat(registrations(self.runtime,self.actual)[0]['registered_at']).timestamp()
        def request(method,params):
            if method=='thread/turns/list' and len(reader.turns)==1:
                reader.calls.append((method,deepcopy(params)))
                return {'data':[{'id':'old','completedAt':registered-10}],'nextCursor':'older-history'}
            return original(method,params)
        reader.request=request
        scan_registered(self.root,reader)
        self.assertEqual([method for method,_ in reader.calls],['thread/turns/list'])
        reader.turns={'new':[self.native_entry('newest',turn='new')],**reader.turns}
        scan_registered(self.root,reader)
        self.assertIn('newest',{x['observation']['tool_use_id'] for x in self.native_events()})

    def test_task_event_tail_keeps_stages_through_session_noise_and_old_run_completion(self):
        self.handoff();old=self.run
        self.run=self.resume_round()
        late=self.apply('observe',identity=self.owner,run_id=old['id'],observation={'event':'late-completion','execution_fact':False})
        other={**self.runtime.get('changes','feature'),'id':'unrelated','title':'其他事项','resume_authorizations':[]}
        self.apply('create',change=other)
        for n in range(250):
            self.apply('session_observation',identity=self.actual,change_id='feature',run_id=old['id'],
                observation={'event':'source-only','execution_fact':True,'tool_use_id':str(n)})
        cursor=self.runtime.snapshot()['event_count']
        with TestClient(create_app(self.root,'fixture-token'),base_url='http://127.0.0.1:8766') as client:
            headers={'Authorization':'Bearer fixture-token'}
            recent=client.get(f'/api/events?after={cursor-200}',headers=headers).json()
            self.assertTrue(all(e['kind']=='session_observation' for e in recent['events']))
            page=client.get('/api/events?task=feature&latest=true',headers=headers).json()
            self.assertIn('handoff',[e['kind'] for e in page['events']])
            self.assertIn(late['operation_id'],[e['payload']['request']['operation_id'] for e in page['events']])
            self.assertTrue(all(e['kind']!='session_observation' for e in page['events']))
            self.assertTrue(all(e['payload']['request'].get('change',{}).get('id')!='unrelated' for e in page['events']))
            tail=client.get('/api/events?task=feature&latest=true&limit=2',headers=headers).json()
            self.assertEqual([e['kind'] for e in tail['events']],['start','observe'])
            following=client.get(f"/api/events?task=feature&after={tail['events'][0]['sequence']}&limit=1",headers=headers).json()
            self.assertEqual(following['events'][0]['payload']['result']['run_id'],old['id'])
            self.assertEqual(following['next_cursor'],following['events'][0]['sequence'])

    def test_waiting_candidate_registration_observes_without_restarting_work(self):
        artifact = self.workspace/'result.txt'; artifact.write_text('candidate')
        self.apply('submit', identity=self.owner, run_id=self.run['id'], expected_revision=2,
            artifact=str(artifact), receiver='reviewer', next_action='评审候选', validation_ref='fixture:checks',
            handoff={'result':'候选', 'validated_scope':'fixture', 'blockers':[], 'receiver':'reviewer',
                'next_action':'评审候选','artifacts':[{'path':str(artifact),'sha256':file_digest(artifact)}]})
        waiting = self.runtime.get('changes','feature')
        actual = {**self.actual, 'session':'waiting-developer'}
        self.apply('register_session',identity=actual,run_id=self.run['id'],role='delegate',
            source_ref='fixture:waiting ownership',entity_ids=['cap'])
        self.assertEqual(self.runtime.get('changes','feature'),waiting)
        self.assertEqual(self.runtime.resolve(actual)['state'],'submitted')
        with self.assertRaises(InputError):
            self.runtime.assert_active(self.runtime.resolve(actual))

    def test_gui_submit_shorthand_freezes_candidate_and_all_handoff_fields(self):
        artifact=self.workspace/'gui.txt';artifact.write_text('GUI result')
        result=self.apply('submit',identity=self.owner,run_id=self.run['id'],expected_revision=2,
            artifact=str(artifact),receiver='reviewer',next_action='评审',validation_ref='fixture:gui',
            handoff={'result':'GUI成果','validated_scope':'真实页面操作','blockers':[],
                'receiver':'reviewer','next_action':'评审'})
        handoff=result['change']['handoff']
        self.assertEqual(handoff['artifacts'][0]['sha256'],file_digest(artifact))
        self.assertEqual(handoff['validated_scope'],'真实页面操作')
        self.assertEqual(handoff['blockers'],[])
        self.assertTrue(self.runtime.snapshot()['changes'][0]['sync_registered'])

    def test_tool_original_endpoint_checks_auth_scope_sha_and_preview(self):
        original={'tool_name':'Bash','tool_response':'原件'*3000}
        path=write_json(self.root/'observations/source.json',original)
        request={'operation_id':'original-event','action':'observe','identity':self.actual,'run_id':self.run['id'],
            'observation':{'event':'PostToolUse','execution_fact':True,'tool_name':'Bash',
                'raw_ref':str(path),'payload_sha256':digest(original),'executor_identity':self.actual}}
        self.runtime.apply(request)
        sequence=self.runtime.db.execute("SELECT sequence FROM events WHERE id='original-event'").fetchone()[0]
        with TestClient(create_app(self.root,'fixture-token',18991),base_url='http://127.0.0.1:18991') as client:
            route='/api/observation/'+str(sequence);headers={'Authorization':'Bearer fixture-token'}
            self.assertEqual(client.get(route).status_code,401)
            source=client.get(route,headers=headers).json()
            self.assertEqual(source['sha256'],file_digest(path));self.assertTrue(source['preview_truncated'])
            self.assertEqual(client.get('/api/observation/999999',headers=headers).status_code,400)
            path.write_text('changed')
            self.assertEqual(client.get(route,headers=headers).json()['error'],'source_changed')
            self.runtime.apply({**request,'operation_id':'outside-event','observation':{**request['observation'],
                'raw_ref':str(self.root.parent/'outside.json')}})
            outside=self.runtime.db.execute("SELECT sequence FROM events WHERE id='outside-event'").fetchone()[0]
            self.assertEqual(client.get('/api/observation/'+str(outside),headers=headers).json()['error'],'source_scope')

    def test_completed_turn_without_delivery_preserves_explicit_obligation_once(self):
        owner = {**self.actual, 'session': 'owner'}
        self.apply('register_session', identity=owner, run_id=self.run['id'], role='owner',
            source_ref='fixture:owner', entity_ids=['cap'])
        self.register(boundary_required=True)
        payload = {'hook_event_name': 'Stop', 'session_id': 'delegate', 'cwd': str(self.root),
            'turn_id': 'drift', 'last_assistant_message': '旧评论话题已回复', 'stop_hook_active': False}
        result = handle(self.root, payload, 'codex', 'sampleapp-dev', registered_only=True)
        self.assertEqual(result['decision'], 'block')
        count = len(inbox(self.runtime, 'owner'))
        payload['stop_hook_active'] = True
        self.assertNotIn('decision', handle(self.root, payload, 'codex', 'sampleapp-dev', registered_only=True))
        self.assertEqual(len(inbox(self.runtime, 'owner')), count)
        self.assertEqual(self.runtime.get('changes', 'feature')['state'], 'active')
        self.assertNotIn('submitted_candidate', self.runtime.get('changes', 'feature'))

    def test_source_adoption_receipt_projects_separately_from_deployment(self):
        release_repo, receipt_dir, _ = _init_synthetic_release_repo(self.root)
        receipt=receipt_dir/'deployment.json'
        deployment=json.loads(receipt.read_text(encoding='utf-8'))
        copied=write_json(self.workspace/'adoption.json',{'kind':'source-only-adoption','at':deployment['verifiedAt'],
            'version':deployment['version'],'commit':deployment['commit'],
            'check':{'verdict':'pass','commit':deployment['commit'],**{k:deployment[k] for k in ['reviewedCommit','release','releaseDigest','candidateDigest']}}})
        write_json(self.root/'sync/policy.json',{'release_repo':str(release_repo),'recipients':['owner'],'codex_cli':'fixture-cli','receipt_roots':[]})
        owner={**self.actual,'session':'owner'}
        self.apply('register_session',identity=owner,run_id=self.run['id'],role='owner',source_ref='fixture:owner',entity_ids=['cap'])
        h=History(self.root);project=h.get('history_projects','sampleapp')
        project['current']['runtime_release']={'version':'0.18.25','commit':'earlier-deployment','verified_at':'2026-11-01T00:00:00Z'}
        h.put('history_projects',project['id'],project)
        entity=h.get('history_entities','cap');entity['current']['runtime_release']=project['current']['runtime_release']
        h.put('history_entities','cap',entity);h.db.commit();h.close()
        request={'operation_id':'source-adoption','action':'record_release','identity':owner,'run_id':self.run['id'],
            'source_ref':'fixture:source-only-adoption','adoption':{'path':str(copied),'sha256':file_digest(copied)}}
        wrong=deepcopy(request);wrong['adoption']['sha256']='0'*64
        with self.assertRaises(InputError):self.runtime.apply(wrong)
        wrong=deepcopy(request);wrong['identity']=self.actual
        with self.assertRaises(InputError):self.runtime.apply(wrong)
        first=self.runtime.apply(request);self.assertEqual(first['release']['kind'],'source_adoption')
        self.assertEqual(self.runtime.apply(request),first)
        with patch('apm.synchronization.subprocess.run') as desktop:
            drain(self.root);desktop.assert_not_called()
        self.assertEqual([(x['kind'],x['status'],x['projection']) for x in inbox(self.runtime,'owner')],
            [('record_release','local_recorded','applied')])
        h=History(self.root)
        try:
            current=h.get('history_projects','sampleapp')['current']
            self.assertEqual(current['source_adoption']['version'],'0.18.32')
            self.assertEqual(current['runtime_release']['version'],'0.18.25')
            cap=h.get('history_entities','cap')['current']
            self.assertEqual(cap['source_adoption']['version'],'0.18.32')
            self.assertEqual(cap['runtime_release']['version'],'0.18.25')
        finally:h.close()
        self.assertEqual(self.runtime.get('changes','feature')['state'],'active')

    def test_verified_event_projection_orders_source_and_deployment_independently(self):
        from apm.runtime import canonical
        from apm.synchronization import enqueue
        write_json(self.root/'sync/policy.json',{'recipients':[]})
        def verified_event(operation,release):
            request={'operation_id':operation,'action':'record_release','identity':self.owner,'run_id':self.run['id']}
            result={'change':self.runtime.get('changes','feature'),'run_id':self.run['id'],'release':release}
            row=self.runtime.db.execute('INSERT INTO events(id,kind,payload,created_at) VALUES(?,?,?,?)',
                (operation,'record_release',canonical({'request':request,'result':result}),'2026-11-06T13:30:00Z'))
            enqueue(self.runtime,row.lastrowid,request,result);self.runtime.db.commit();drain(self.root)
        verified_event('source38',{'kind':'source_adoption','version':'0.18.38','commit':'source38','verified_at':'2026-11-06T11:52:00Z'})
        verified_event('deployment37',{'version':'0.18.37','commit':'runtime37','verified_at':'2026-11-06T13:00:00Z'})
        verified_event('delayed36',{'version':'0.18.36','commit':'old-runtime36','verified_at':'2026-11-06T01:00:00Z'})
        h=History(self.root)
        try:
            for current in [h.get('history_projects','sampleapp')['current'],h.get('history_entities','cap')['current']]:
                self.assertEqual(current['source_adoption']['version'],'0.18.38')
                self.assertEqual(current['runtime_release']['version'],'0.18.37')
            self.assertEqual(h.get('history_projects','sampleapp')['current']['formal_version'],'0.18.37')
        finally:h.close()

    def test_reviewed_existing_release_projects_from_real_receipts_and_rejects_bad_sha(self):
        release_repo, receipt_root, expected_commit = _init_synthetic_release_repo(self.root)
        write_json(self.root/'sync/policy.json', {'release_repo': str(release_repo),
            'receipt_roots': [str(receipt_root)], 'recipients': []})
        owner = {**self.actual, 'session': 'owner'}
        self.apply('register_session', identity=owner, run_id=self.run['id'], role='owner',
            source_ref='fixture:owner', entity_ids=['cap'])
        request = {'operation_id': 'release-32', 'action': 'record_release', 'identity': owner,
            'run_id': self.run['id'], 'source_ref': 'fixture:adopted review receipts',
            **{key: {'path': str(receipt_root/(key+'.json')), 'sha256': file_digest(receipt_root/(key+'.json'))}
                for key in ['deployment', 'outcome']}}
        bad = deepcopy(request); bad['deployment']['sha256'] = '0'*64
        with self.assertRaises(InputError): self.runtime.apply(bad)
        first = self.runtime.apply(request); self.assertEqual(first['release']['version'], '0.18.32')
        self.assertEqual(self.runtime.apply(request), first)
        drain(self.root)
        h = History(self.root)
        try:
            project = h.get('history_projects', 'sampleapp')
            self.assertEqual(project['current']['formal_version'], '0.18.32')
            self.assertEqual(project['current']['formal_source'], expected_commit)
            self.assertEqual(h.get('history_entities', 'cap')['current']['state'], 'waiting')
        finally: h.close()
        self.assertEqual(self.runtime.get('changes', 'feature')['state'], 'active')


if __name__ == '__main__': unittest.main()
