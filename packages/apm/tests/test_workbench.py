import tempfile
import copy
from datetime import datetime, timedelta, timezone
import json
from pathlib import Path
import unittest
import uuid

from fastapi.testclient import TestClient
from apm.core import InputError
from apm.runtime import Runtime
from apm.service import create_app


class DeliveryTests(unittest.TestCase):
    def setUp(self):
        self._tmp=tempfile.TemporaryDirectory(ignore_cleanup_errors=True);self.addCleanup(self._tmp.cleanup);self.root=Path(self._tmp.name)/'work'
        self.root.mkdir(parents=True)
        self.runtime=Runtime(self.root/'ledger',initialize=True)
        self.artifact=self.root/'candidate.txt';self.artifact.write_text('candidate version one')
        self.evidence=self.root/'verification.json';self.evidence.write_text('{"actual":"verified behavior"}')
        self.identity={'provider':'test','instance':'workbench','session':'session-a','workspace':str(self.root)}
        self.runtime.apply({'operation_id':'create','action':'create','change':{'id':'feature','project':'manager','title':'one real outcome','owner':'tester','source_ref':'fixture:original-goal','next_action':'implement','review_at':(datetime.now(timezone.utc)+timedelta(days=1)).isoformat(),'write_root':str(self.root),'authorization':{'status':'approved','ref':'fixture:approval','scope':'isolated validation'},'criteria':[{'id':'c1','expected':'result matches goal','required':True}]}})
        self.start()

    def tearDown(self):
        self.runtime.close()

    def apply(self,action,**kw):
        return self.runtime.apply({'operation_id':uuid.uuid4().hex,'action':action,'change_id':'feature','expected_revision':self.runtime.get('changes','feature')['revision'],**kw})

    def start(self):
        self.run=self.apply('start',identity=self.identity)['run']

    def submit(self):
        self.apply('submit',identity=self.identity,run_id=self.run['id'],artifact=str(self.artifact),receiver='reviewer',next_action='verify candidate',validation_ref='fixture:review')

    def accept(self):
        return self.apply('record_acceptance',criterion_id='c1',status='pass',evidence_path=str(self.evidence),verifier='fixture independent checker',source_ref='fixture:actual-result')

    def test_incomplete_candidate_stays_waiting_then_evidence_completes(self):
        self.submit()
        with self.assertRaises(InputError) as raised:self.apply('complete',source_ref='fixture:delivery')
        self.assertEqual(raised.exception.error_code,'acceptance_incomplete')
        self.assertEqual(self.runtime.get('changes','feature')['state'],'waiting')
        self.accept();self.assertEqual(self.apply('complete',source_ref='fixture:delivery')['change']['state'],'done')
        with self.assertRaises(InputError):self.start()

    def test_batch_acceptance_commits_once_and_rejects_partial_evidence(self):
        from apm.presentation import task_view

        self.apply('map_criteria', criteria=[
            {'id':'c1','expected':'result matches goal'},
            {'id':'c2','expected':'handoff reaches reviewer'},
        ], source_ref='fixture:two outcomes')
        self.submit()
        before = self.runtime.get('changes', 'feature')
        checks = [{'criterion_id':key, 'evidence_path':str(self.evidence)} for key in ('c1','c2')]
        request = {'operation_id':'batch-check', 'action':'record_acceptance', 'change_id':'feature',
                   'expected_revision':before['revision'], 'status':'pass', 'verifier':'reviewer',
                   'source_ref':'fixture:verified both outcomes'}
        outside = {**checks[1], 'evidence_path':str(self.root.parent/'unadopted.json')}
        with self.assertRaises(InputError) as rejected:
            self.runtime.apply({**request, 'checks':[checks[0], outside]})
        self.assertEqual(rejected.exception.error_code, 'evidence_scope')
        self.assertEqual(self.runtime.get('changes', 'feature'), before)
        request['checks'] = checks
        result = self.runtime.apply(request)
        change = result['change']
        self.assertEqual(change['revision'], before['revision'] + 1)
        self.assertEqual(set(change['acceptance']), {'c1','c2'})
        self.assertEqual(self.runtime.apply(request), result)
        self.assertEqual(len(self.runtime.get('changes', 'feature')['acceptance_history']), 2)
        self.assertEqual(task_view(change, catalog={})['state'], '待确认交付')
        self.assertEqual(self.apply('complete',source_ref='fixture:delivery')['change']['state'], 'done')

    def test_rework_same_bytes_requires_current_candidate_round(self):
        self.submit();self.accept()
        from apm.presentation import task_view

        returned = self.apply('rework',source_ref='fixture:rejection',next_action='fix actual interaction')['change']
        self.assertEqual(task_view(returned, catalog={})['state'], '待返工')
        self.start();self.submit()
        with self.assertRaises(InputError) as raised:self.apply('complete',source_ref='fixture:delivery')
        self.assertEqual(raised.exception.error_code,'acceptance_incomplete')
        change=self.runtime.get('changes','feature');self.assertEqual(change['candidate_round'],2);self.assertEqual(len(change['candidate_history']),1)
        self.accept();self.assertEqual(self.apply('complete',source_ref='fixture:delivery')['change']['state'],'done')

    def test_changed_artifact_and_evidence_require_new_checks(self):
        self.submit();self.artifact.write_text('changed candidate')
        with self.assertRaises(InputError) as raised:self.accept()
        self.assertEqual(raised.exception.error_code,'candidate_changed')
        self.apply('rework',source_ref='fixture:new-candidate',next_action='resubmit');self.start();self.submit();self.accept()
        self.evidence.write_text('{"actual":"changed evidence"}')
        with self.assertRaises(InputError) as raised:self.apply('complete',source_ref='fixture:delivery')
        self.assertEqual(raised.exception.error_code,'evidence_changed')

    def test_pause_and_explicit_resume_preserve_candidate_acceptance(self):
        self.submit();self.accept();before=self.runtime.get('changes','feature')
        self.apply('pause',source_ref='fixture:controlled-test-pause',resume_condition='resume test')
        change=self.runtime.get('changes','feature')
        self.apply('authorize_resume',source_ref='fixture:human-resume',pause_generation=change['generation'],source_kind='human_record',evidence_ref='fixture:raw-record',verified_by='test-importer')
        self.apply('resume',source_ref='fixture:human-resume')
        after=self.runtime.get('changes','feature');self.assertEqual(before['acceptance'],after['acceptance']);self.assertEqual(before['submitted_candidate'],after['submitted_candidate'])
        self.assertEqual(self.apply('complete',source_ref='fixture:delivery')['change']['state'],'done')

    def test_missing_criteria_prevents_empty_completion_and_rolls_back(self):
        self.submit();change=self.runtime.get('changes','feature');change['criteria']=[]
        self.runtime.put('changes',change);self.runtime.db.commit();before=self.runtime.snapshot()
        with self.assertRaises(InputError) as raised:self.apply('complete',source_ref='fixture:delivery')
        self.assertEqual(raised.exception.error_code,'acceptance_unmapped');self.assertEqual(self.runtime.snapshot(),before)

    def test_revision_conflict_preserves_original_owner(self):
        revision=self.runtime.get('changes','feature')['revision'];self.apply('assign',owner='next owner',next_action='next actual step')
        with self.assertRaises(InputError):self.runtime.apply({'operation_id':'stale','action':'assign','change_id':'feature','expected_revision':revision,'owner':'old window','next_action':'stale action'})
        self.assertEqual(self.runtime.get('changes','feature')['owner'],'next owner')

    def test_changed_criterion_meaning_invalidates_prior_acceptance(self):
        self.submit();self.accept()
        self.apply('map_criteria',criteria=[{'id':'c1','expected':'new required behavior'}],source_ref='fixture:adopted-scope-revision')
        with self.assertRaises(InputError) as raised:self.apply('complete',source_ref='fixture:delivery')
        self.assertEqual(raised.exception.error_code,'acceptance_incomplete')

    def test_explicit_evidence_root_adoption_is_scoped_and_audited(self):
        criteria=self.runtime.get('changes','feature')['criteria']
        with self.assertRaises(InputError):
            self.apply('map_criteria',criteria=criteria,source_ref='fixture:adopt-test-scope',evidence_root=str(self.root.parent))
        result=self.apply('map_criteria',criteria=criteria,source_ref='fixture:adopt-test-scope',evidence_root=str(self.root/'adopted-proof'))
        self.assertTrue(result['change']['evidence_root'].endswith('adopted-proof'))


class ServiceBoundaryTests(unittest.TestCase):
    def setUp(self):
        self._tmp=tempfile.TemporaryDirectory(ignore_cleanup_errors=True);self.addCleanup(self._tmp.cleanup);self.root=Path(self._tmp.name)/'http'
        r=Runtime(self.root,initialize=True);r.close()
        self.client=TestClient(create_app(self.root,'fixture-secret',8766),base_url='http://127.0.0.1:8766')
        self.headers={'Authorization':'Bearer fixture-secret'}

    def tearDown(self):self.client.close()

    def test_host_origin_and_token_and_cookie(self):
        self.assertEqual(self.client.get('/api/overview').status_code,401)
        self.assertEqual(self.client.get('/api/overview',headers={**self.headers,'Origin':'http://example.org'}).status_code,403)
        self.assertEqual(self.client.get('/api/overview',headers={**self.headers,'Host':'example.org'}).status_code,403)
        self.assertEqual(self.client.post('/session',json={'token':'fixture-secret'},headers={'Origin':'http://127.0.0.1:8766'}).status_code,200)
        self.assertEqual(self.client.get('/api/overview').status_code,200)

    def test_two_local_ports_keep_independent_browser_sessions(self):
        other=self.root/'other';Runtime(other,initialize=True).close()
        with TestClient(create_app(other,'other-fixture',18772),base_url='http://127.0.0.1:18772') as second:
            self.client.post('/session',json={'token':'fixture-secret'});second.post('/session',json={'token':'other-fixture'})
            combined=dict(self.client.cookies);combined.update(dict(second.cookies))
            self.client.cookies.clear();second.cookies.clear()
            headers={'Cookie':'; '.join(k+'='+v for k,v in combined.items())}
            self.assertEqual(self.client.get('/api/overview',headers=headers).status_code,200)
            self.assertEqual(second.get('/api/overview',headers=headers).status_code,200)

    def test_same_operation_and_cas_and_project_scope(self):
        body={'operation_id':'http-create','action':'create','change':{'id':'http-feature','project':'AIProjectManager','title':'real goal','owner':'owner','next_action':'work','source_ref':'fixture:goal','write_root':str(Path(__file__).resolve().parent.parent),'review_at':(datetime.now(timezone.utc)+timedelta(days=1)).isoformat(),'authorization':{'status':'approved','ref':'fixture:approval','scope':'one test'},'criteria':[{'id':'c1','expected':'visible behavior'}]}}
        self.assertEqual(self.client.post('/api/command',json=body,headers=self.headers).status_code,200)
        self.assertEqual(self.client.post('/api/command',json=body,headers=self.headers).status_code,200)
        snapshot=self.client.get('/api/overview',headers=self.headers).json();self.assertEqual(snapshot['cursor'],1)
        stale={'operation_id':'stale','action':'assign','change_id':'http-feature','expected_revision':0,'owner':'other','next_action':'old'}
        self.assertEqual(self.client.post('/api/command',json=stale,headers=self.headers).status_code,409)
        other=copy.deepcopy(body);other['operation_id']='outside';other['change']['id']='outside';other['change']['write_root']=str(self.root.parent)
        self.assertEqual(self.client.post('/api/command',json=other,headers=self.headers).status_code,400)

    def test_cross_project_create_uses_adopted_root_and_evidence(self):
        work=self.root/'phone';proof=self.root/'phone-evidence';work.mkdir();proof.mkdir()
        change={'id':'enrolled','project':'phone','title':'original request','owner':'developer','next_action':'inspect','source_ref':'fixture:human','write_root':str(work),'evidence_root':str(proof),'review_at':(datetime.now(timezone.utc)+timedelta(days=1)).isoformat(),'authorization':{'status':'approved','ref':'fixture:human','scope':'dedicated phone'},'criteria':[{'id':'c1','expected':'usable device'}]}
        runtime=Runtime(self.root)
        try:runtime.apply({'operation_id':'enroll','action':'create','change':change})
        finally:runtime.close()
        scopes=self.client.get('/api/overview',headers=self.headers).json()['project_scopes']
        scope = next(x for x in scopes if x['project']=='phone' and Path(x['write_root'])==work)
        self.assertEqual(Path(scope['evidence_root']), proof)
        body={'operation_id':'phone-followup','action':'create','change':{**change,'id':'followup','evidence_root':str(self.root/'unadopted-scope')}}
        response=self.client.post('/api/command',json=body,headers=self.headers)
        self.assertEqual(response.status_code,400)
        explicit=copy.deepcopy(body);explicit['change']['evidence_root']=str(proof)
        response=self.client.post('/api/command',json=explicit,headers=self.headers)
        self.assertEqual(response.status_code,200)
        self.assertEqual(Path(response.json()['change']['evidence_root']),proof)
        default=copy.deepcopy(body);default['operation_id']='project-default';default['change']['id']='project-default'
        default['change'].pop('evidence_root')
        response=self.client.post('/api/command',json=default,headers=self.headers)
        self.assertEqual(response.status_code,200)
        self.assertEqual(Path(response.json()['change']['evidence_root']),work)
        wrong=copy.deepcopy(body);wrong.update(operation_id='wrong-project');wrong['change'].update(id='wrong-project',project='unregistered')
        self.assertEqual(self.client.post('/api/command',json=wrong,headers=self.headers).status_code,400)
        wrong=copy.deepcopy(body);wrong.update(operation_id='wrong-root');wrong['change'].update(id='wrong-root',write_root=str(self.root/'outside'))
        self.assertEqual(self.client.post('/api/command',json=wrong,headers=self.headers).status_code,400)


if __name__=='__main__':unittest.main()
