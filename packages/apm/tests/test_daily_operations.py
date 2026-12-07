import tempfile
import contextlib
from copy import deepcopy
from datetime import datetime, timezone
import hashlib
import io
import json
from pathlib import Path
import sys
import unittest
from unittest.mock import patch
import urllib.error
import uuid

from fastapi.testclient import TestClient
from apm import manage
from apm.briefing import build_brief, short_brief
from apm.history import History
from apm.runtime import Runtime
from apm.service import create_app


class DailyOperationsTests(unittest.TestCase):
    def setUp(self):
        self._tmp=tempfile.TemporaryDirectory(ignore_cleanup_errors=True);self.addCleanup(self._tmp.cleanup);self.root=Path(self._tmp.name)/'work'
        self.root.mkdir(parents=True)
        runtime=Runtime(self.root/'ledger',initialize=True)
        runtime.apply({'operation_id':'seed','action':'create','change':{'id':'seed','project':'manager','title':'scope',
            'owner':'other','next_action':'read','source_ref':'fixture:scope','review_at':'2026-11-07T00:00:00Z',
            'write_root':str(self.root),'evidence_root':str(self.root),'authorization':{'status':'approved','ref':'fixture:approval','scope':'isolated tests'},
            'criteria':[{'id':'c1','expected':'scope is explicit'}]}})
        runtime.close();History(self.root/'ledger',initialize=True).close()
        self.client=TestClient(create_app(self.root/'ledger','fixture-token',8777),base_url='http://127.0.0.1:8777')
        self.connection=self.root/'connection.json'
        self.connection.write_text(json.dumps({'url':'http://127.0.0.1:8777','token':'fixture-token','root':str(self.root/'ledger')}))
        self.artifact=self.root/'candidate.txt';self.artifact.write_text('fixed result')
        self.evidence=self.root/'verification.json';self.evidence.write_text('{"actual":"independent required behavior"}')

    def tearDown(self):self.client.close()

    def transport(self,connection,route,body=None):
        response=self.client.request('POST' if body else 'GET',route,json=body,headers={'Authorization':'Bearer fixture-token'})
        if response.status_code>=400:
            raise urllib.error.HTTPError(route,response.status_code,'business rejected',{},io.BytesIO(response.content))
        return response.json()

    def cli(self,*args,success=True,session='daily-session'):
        output,error=io.StringIO(),io.StringIO()
        with patch.object(sys,'argv',['manage','--connection',str(self.connection),'--session',session,*args]),patch.object(manage,'call',self.transport),contextlib.redirect_stdout(output),contextlib.redirect_stderr(error):
            code=manage.main()
        self.assertEqual(code,0 if success else 2,error.getvalue())
        return json.loads(output.getvalue() if success else error.getvalue())

    def create_start(self, project='manager'):
        created=self.cli('create','--id','daily','--project',project,'--write-root',str(self.root),'--title','真实操作样本',
            '--next','实现','--source','fixture:human-request','--approval','fixture:human-approval','--criterion','实际行为保全')
        self.assertEqual(created['change']['owner'],'daily-session')
        self.cli('start')

    def test_complete_lifecycle_inherits_session_task_and_keeps_evidence(self):
        self.create_start()
        progress=self.cli('progress','--summary','"真实成果','with','spaces"','--next','自检')
        self.assertEqual(progress['summary'],'真实成果 with spaces')
        retry=self.cli('retry',progress['operation_id'])
        self.assertEqual(progress,retry)
        self.cli('wait','--summary','等待独评','--on','reviewer','--next','核对结论','--next-owner','reviewer','--source','fixture:review')
        waiting=self.cli('show');self.assertEqual(waiting['execution_status']['kind'],'wait')
        self.cli('progress','--summary','独评通过','--next','交接')
        handoff=self.cli('handoff','--result','固定成果','--validated-scope','真实入口与错误路径','--artifact',str(self.artifact),
            '--receiver','reviewer','--next','验收交付')
        self.assertEqual(handoff['handoff']['receiver'],'reviewer')
        self.cli('submit','--artifact',str(self.artifact),'--receiver','reviewer','--next','核验c1','--validation',str(self.evidence),
            '--result','固定成果','--validated-scope','同源状态与实操')
        submitted=self.cli('show');self.assertEqual(submitted['state'],'waiting')
        self.assertEqual(submitted['handoff']['next_action'],'核验c1')
        self.cli('accept','--criterion','c1','--status','pass','--evidence',str(self.evidence),'--verifier','reviewer','--source','fixture:review')
        done=self.cli('complete','--source','fixture:adoption')['change']
        page=self.transport(None,'/api/overview')
        self.assertEqual(next(t for t in page['changes'] if t['id']=='daily')['state'],'done')
        self.assertEqual(done['state'],'done')
        self.assertEqual(self.cli('show')['state'],'done')

    def test_accept_single_criterion_and_evidence_reject_extra_values_before_business(self):
        self.cli('create','--id','daily','--project','manager','--write-root',str(self.root),
            '--title','two conditions','--next','implement','--source','fixture:human',
            '--approval','fixture:approval','--criterion','first behavior','--criterion','second behavior')
        self.cli('start')
        self.cli('submit','--artifact',str(self.artifact),'--receiver','reviewer','--next','review',
            '--validation',str(self.evidence))
        before=self.cli('show')
        for criterion,evidence in [(['c1','c2'],[str(self.evidence)]),
                                   (['c1'],[str(self.evidence),str(self.artifact)])]:
            output,error=io.StringIO(),io.StringIO()
            argv=['manage','--connection',str(self.connection),'--session','daily-session','accept','daily',
                '--criterion',*criterion,'--status','pass','--evidence',*evidence,
                '--verifier','reviewer','--source','fixture:review']
            with self.subTest(criterion=criterion,evidence=evidence),patch.object(sys,'argv',argv),\
                    patch.object(manage,'call',self.transport),contextlib.redirect_stdout(output),contextlib.redirect_stderr(error):
                with self.assertRaises(SystemExit) as rejected:manage.main()
                self.assertEqual(rejected.exception.code,2)
            self.assertEqual(self.cli('show'),before)
        spaced=self.root/'verified result.json';spaced.write_text('independent c1 evidence')
        accepted=self.cli('accept','--criterion','c1','--status','pass','--evidence','"'+str(spaced)+'"',
            '--verifier','reviewer','--source','fixture:reviewed')['change']
        self.assertEqual(set(accepted['acceptance']),{'c1'})
        self.assertEqual(accepted['acceptance']['c1']['path'],str(spaced.resolve()).lower())
        self.assertEqual(accepted['acceptance']['c1']['sha256'],hashlib.sha256(spaced.read_bytes()).hexdigest())

    def test_repeatable_conditions_and_artifacts_keep_separate_values(self):
        created=self.cli('create','--id','daily','--project','manager','--write-root',str(self.root),
            '--title','two conditions','--next','implement','--source','fixture:human',
            '--approval','fixture:approval','--criterion','first','required','behavior',
            '--criterion','second required behavior')['change']
        self.assertEqual([c['expected'] for c in created['criteria']],['first required behavior','second required behavior'])
        self.cli('start')
        second=self.root/'second artifact.txt';second.write_text('second fixed result')
        result=self.cli('handoff','--artifact',str(self.artifact),'--artifact',str(second),
            '--result','both','fixed','results','--validated-scope','two actual artifacts',
            '--receiver','reviewer','--next','review')['handoff']
        self.assertEqual(result['result'],'both fixed results')
        self.assertEqual({a['path']:a['sha256'] for a in result['artifacts']},
            {str(p.resolve()).lower():hashlib.sha256(p.read_bytes()).hexdigest() for p in [self.artifact,second]})

    def test_history_sync_repeated_source_ids_form_a_real_list(self):
        sources=[]
        for key in ['left','right']:
            path=self.root/(key+'.json');path.write_text(json.dumps({'side':key}))
            sources.append({'id':key,'kind':'file','project_id':'manager','locator':str(path),
                'snapshot_path':str(path),'sha256':hashlib.sha256(path.read_bytes()).hexdigest(),
                'observed_at':'2026-11-17T00:00:00Z','collection_status':'complete','coverage':{'status':'complete'}})
        manifest=self.root/'sources.json';manifest.write_text(json.dumps({'schema':1,'sources':sources}))
        self.cli('history-import','--file',str(manifest))
        synced=self.cli('--operation','sync-both-sources','history-sync','--source','left','--source','right')
        self.assertTrue(synced['ok'])
        store=History(self.root/'ledger')
        try:
            request=store.get('history_sync_runs','history:sync-both-sources')
            self.assertEqual(request['request']['source_ids'],['left','right'])
            self.assertEqual({x['source_id'] for x in request['observations']},{'left','right'})
        finally:store.close()

    def test_same_named_handoffs_short_lookup_and_exact_recipient_acknowledgment(self):
        from apm.presentation import reference
        from apm.synchronization import install
        self.cli('project-register','--project','SampleApp','--write-root',str(self.root),
            '--evidence-root',str(self.root),'--source','fixture:project','--approval','fixture:approval')
        runtime=Runtime(self.root/'ledger');install(runtime);runtime.close()
        ids=[];prefixes={}
        for i in range(100):
            key='same-title-task-'+str(i);prefix=reference(key).split(':')[1][0]
            if prefix in prefixes:ids=[prefixes[prefix],key];break
            prefixes[prefix]=key
        for key,author in zip(ids,['author-left','author-right']):
            self.cli('create','--id',key,'--project','SampleApp','--write-root',str(self.root),
                '--title','同名工作','--next','实现','--source','fixture:human','--approval','fixture:approval',
                '--criterion','独立结果',session=author)
            run=self.cli('start',key,session=author)['run']
            path=self.root/(key+'-registration.json')
            path.write_text(json.dumps({'identity':{'provider':'codex','instance':'fixture','session':author,'workspace':str(self.root)},
                'run_id':run['id'],'role':'owner','capture_scope':'task','entity_ids':[],
                'executor_write_root':str(self.root),'source_ref':'fixture:assigned'}))
            self.cli('session-register','--file',str(path),session=author)
            self.cli('handoff',reference(key),'--artifact',str(self.artifact),'--result',author+'的独立结果',
                '--validated-scope','实际固定原件','--receiver','reviewer','--next','核验对应原件',session=author)
        received=self.cli('inbox',session='reviewer')
        self.assertEqual(len(received),2)
        self.assertNotEqual(received[0]['readable']['task_reference'],received[1]['readable']['task_reference'])
        for item in received:
            self.assertIn('同名工作',item['readable']['text'])
            self.assertEqual(self.cli('show',item['readable']['task_reference'])['id'],item['change_id'])
        left,right=received
        rejected=self.cli('inbox-ack',left['readable']['reference'],'--receipt','fixture:wrong-recipient',
            session='intruder',success=False)
        self.assertEqual(rejected['error'],'delivery_recipient')
        ack=self.cli('inbox-ack',left['readable']['reference'],'--receipt','fixture:left-reviewed',session='reviewer')
        self.assertEqual(ack['delivery']['id'],left['id'])
        after={row['id']:row for row in self.cli('inbox',session='reviewer')}
        self.assertEqual(after[left['id']]['status'],'acknowledged')
        self.assertEqual(after[right['id']]['status'],'pending')
        self.assertEqual(after[left['id']]['readable']['metadata']['task_id'],left['change_id'])
        ambiguous=self.cli('show','T:'+prefix,success=False)
        self.assertEqual(ambiguous['error'],'reference_ambiguous')
        brief=self.cli('brief','--project','SampleApp','--task',left['readable']['task_reference'])
        self.assertIn(left['readable']['task_reference'],brief['continuation_text'])
        handoffs=[x for x in self.cli('events','--task',left['change_id'],'--latest')['events'] if x['kind']=='handoff']
        self.assertEqual(handoffs[-1]['payload']['request']['change_id'],left['change_id'])

    def test_resume_waiting_candidate_and_claim_in_one_durable_transition(self):
        self.create_start()
        waiting = self.cli('submit','--artifact',str(self.artifact),'--receiver','reviewer',
                           '--next','review old result','--validation','fixture:check')['change']
        paused = self.cli('pause','--source','fixture:pause','--condition','wait for the human')['change']
        evidence = ('--source','fixture:human-resume','--evidence',str(self.evidence),'--verifier','original-reader')
        rejected = self.cli('resume','daily','--start',*evidence,success=False)
        self.assertEqual(rejected['layer'],'apm_business')
        unchanged = self.cli('show','daily')
        self.assertEqual((unchanged['revision'],unchanged['resume_authorizations']), (paused['revision'],[]))
        flags = ('--operation','resume-daily','resume','daily','--start','--next','resume authorized experiment',*evidence)
        result = self.cli(*flags)
        self.assertEqual(result,self.cli(*flags))
        self.assertEqual(result,self.cli('retry','resume-daily'))
        readback = self.cli('show','daily')
        self.assertEqual(readback['state'],'active')
        self.assertEqual(readback['revision'],paused['revision']+1)
        self.assertEqual(readback['generation'],paused['generation']+1)
        self.assertEqual(readback['active_run_id'],result['run']['id'])
        self.assertEqual(readback['candidate_history'][-1],waiting['submitted_candidate'])
        self.assertEqual(readback['resume_authorizations'],[
            {'ref':'fixture:human-resume','evidence_ref':str(self.evidence),
             'verified_by':'original-reader','pause_generation':paused['generation']}])
        events = self.cli('events','--task','daily','--latest')['events']
        self.assertEqual([e['kind'] for e in events], ['create','start','submit','pause','resume'])

    def test_evidence_root_preserves_work_and_is_consumed_by_handoff_submit_accept(self):
        self.create_start()
        evidence_root=self.root.parent/(uuid.uuid4().hex+'-evidence')
        evidence_root.mkdir()
        artifact=evidence_root/'result.md';artifact.write_text('actual result at original path')
        evidence=evidence_root/'verification.json';evidence.write_text('{"verified":"external project test"}')
        before=self.cli('show')
        rejected=self.cli('submit','--artifact',str(artifact),'--receiver','reviewer',
            '--validation',str(evidence),'--next','review',success=False)
        self.assertEqual(rejected['error'],'artifact_scope')
        flags=('--operation','adopt-current-evidence','evidence-root','daily','--path',str(evidence_root),
            '--source','fixture:human-approved-original-path','--approval','fixture:approved-project-test')
        adopted=self.cli(*flags)
        self.assertEqual(adopted,self.cli('retry','adopt-current-evidence'))
        after=self.cli('show')
        for key in ['state','active_run_id','owner','generation','criteria']:
            self.assertEqual(after[key],before[key])
        self.assertEqual(after.get('criteria_revision'),before.get('criteria_revision'))
        self.assertEqual(after['evidence_root'],str(evidence_root.resolve()).lower())
        other=self.root.parent/(uuid.uuid4().hex+'-other');other.mkdir()
        outside=other/'result.md';outside.write_text('different project evidence')
        rejected=self.cli('submit','--artifact',str(outside),'--receiver','reviewer',
            '--validation',str(evidence),'--next','review',success=False)
        self.assertEqual(rejected['error'],'artifact_scope')
        self.cli('handoff','--artifact',str(artifact),'--receiver','reviewer','--next','continue whole task',
            '--result','c1 actual subresult','--validated-scope','original evidence for c1')
        active=self.cli('show')
        self.assertEqual(active['state'],'active')
        self.assertNotIn('submitted_candidate',active)
        self.assertEqual(active['handoff']['artifacts'][0]['path'],str(artifact.resolve()).lower())
        rejected=self.cli('accept','--criterion','c1','--status','pass','--evidence',str(evidence),
            '--verifier','reviewer','--source','fixture:subresult',success=False)
        self.assertEqual(rejected['error'],'candidate_required')
        self.cli('submit','--artifact',str(artifact),'--receiver','reviewer','--validation',str(evidence),
            '--next','review','--result','fixed whole result','--validated-scope','whole task proof')
        self.cli('accept','--criterion','c1','--status','pass','--evidence',str(evidence),
            '--verifier','reviewer','--source','fixture:whole-result-reviewed')
        self.assertEqual(self.cli('complete','--source','fixture:adopted')['change']['state'],'done')
        self.assertEqual(artifact.read_text(),'actual result at original path')

    def test_evidence_root_update_preserves_waiting_candidate_and_existing_acceptance(self):
        self.create_start()
        self.cli('submit','--artifact',str(self.artifact),'--receiver','reviewer','--next','review',
            '--validation',str(self.evidence))
        self.cli('accept','--criterion','c1','--status','pass','--evidence',str(self.evidence),
            '--verifier','reviewer','--source','fixture:reviewed')
        before=self.cli('show')
        adopted=self.root/'current-evidence';adopted.mkdir()
        self.cli('evidence-root','daily','--path',str(adopted),'--source','fixture:current-evidence',
            '--approval','fixture:approved-test')
        after=self.cli('show')
        for key in ['state','submitted_candidate','acceptance','criteria','candidate_round','generation']:
            self.assertEqual(after[key],before[key])
        self.assertEqual(after.get('criteria_revision'),before.get('criteria_revision'))
        self.assertEqual(self.cli('complete','--source','fixture:adoption')['change']['state'],'done')
        rejected=self.cli('evidence-root','daily','--path',str(self.root),'--source','fixture:change',
            '--approval','fixture:approval',success=False)
        self.assertEqual(rejected['error'],'state_conflict')

    def test_create_explicit_evidence_root_and_project_default_do_not_inherit_another_task(self):
        older=self.root/'older-task-evidence';older.mkdir()
        runtime=Runtime(self.root/'ledger')
        seed=runtime.get('changes','seed');seed['evidence_root']=str(older)
        runtime.put('changes',seed);runtime.db.commit();runtime.close()
        default=self.cli('create','--id','default-root','--project','manager','--write-root',str(self.root),
            '--title','default scope','--next','work','--source','fixture:scope','--approval','fixture:approval',
            '--criterion','real behavior')['change']
        self.assertEqual(default['evidence_root'],str(self.root.resolve()).lower())
        external=self.root.parent/(uuid.uuid4().hex+'-create-evidence');external.mkdir()
        rejected=self.cli('create','--id','unadopted-root','--project','manager','--write-root',str(self.root),
            '--evidence-root',str(external),'--title','new root','--next','work','--source','fixture:scope',
            '--approval','fixture:approval','--criterion','real behavior',success=False)
        self.assertEqual(rejected['error'],'evidence_scope')
        self.cli('evidence-root','default-root','--path',str(external),'--source','fixture:root-approval',
            '--approval','fixture:explicit-project-test-approval')
        explicit=self.cli('create','--id','explicit-root','--project','manager','--write-root',str(self.root),
            '--evidence-root',str(external),'--title','explicit scope','--next','work','--source','fixture:scope',
            '--approval','fixture:approved-external-evidence','--criterion','real behavior')['change']
        self.assertEqual(explicit['evidence_root'],str(external.resolve()).lower())
        rejected=self.cli('evidence-root','explicit-root','--path',str(external/'missing'),
            '--source','fixture:scope','--approval','fixture:approval',success=False)
        self.assertEqual(rejected['error'],'evidence_scope')
        self.assertEqual(self.cli('show','explicit-root')['revision'],explicit['revision'])
        self.cli('pause','explicit-root','--source','fixture:pause','--condition','explicit human resume')
        rejected=self.cli('evidence-root','explicit-root','--path',str(self.root),'--source','fixture:scope',
            '--approval','fixture:approval',success=False)
        self.assertEqual(rejected['error'],'state_conflict')

    def test_project_registration_discovery_and_scoped_queries(self):
        project = self.root/'new-game'
        evidence = project/'work'
        evidence.mkdir(parents=True)
        unknown = self.cli('brief','--project','HarborBay',success=False)
        self.assertIn('project-register',unknown['recovery'])
        args = ('--operation','register-harbor','project-register','--project','HarborBay',
            '--write-root',str(project),'--evidence-root',str(evidence),
            '--source','fixture:human','--approval','fixture:approval')
        registered = self.cli(*args)
        self.assertEqual(self.cli('retry','register-harbor'),registered)
        scopes = self.cli('projects')['projects']
        self.assertTrue(any(row['project']=='HarborBay' for row in scopes))
        self.assertEqual(self.cli('brief','--project','HarborBay')['projects'][0]['tasks'],[])
        self.cli('create','--id','game-design','--project','HarborBay','--write-root',str(project),
            '--title','新的交互设计','--next','原速验收','--source','fixture:human',
            '--approval','fixture:approval','--criterion','交互可使用')
        overview = self.cli('overview','--project','harborbay')
        self.assertEqual([row['id'] for row in overview['changes']],['game-design'])
        self.assertTrue(all(row['project']=='HarborBay' for row in overview['project_scopes']))
        result = self.cli('list','--project','HarborBay','--query','交互')
        self.assertEqual(result['total'],1)
        self.assertEqual(result['items'][0]['owner'],'daily-session')
        self.assertEqual(self.cli('list','--project','HarborBay','--state','done')['total'],0)
        self.assertEqual(self.cli('list','--project','unknown',success=False)['error'],'project_missing')

    def test_work_list_links_current_adoption_and_exposes_shared_write_responsibility(self):
        self.create_start()
        runtime=Runtime(self.root/'ledger')
        try:
            original=runtime.get('changes','daily')
            runtime.apply({'operation_id':'parallel','action':'create','change':{
                **original,'id':'parallel','owner':'other','title':'相同故障的实现',
                'next_action':'按0.18.39核对候选'}})
        finally:
            runtime.close()
        store=History(self.root/'ledger')
        store.put('history_projects','manager',{'id':'manager','current':{'runtime_release':{
            'version':'0.18.85','commit':'current-source','verified_at':'2026-11-17T00:00:00Z',
            'source_ref':'fixture:deployment'}}})
        store.db.commit();store.close()
        result=self.cli('list','--project','manager','--query','故障')
        item=result['items'][0]
        self.assertEqual(item['continuation_review']['recorded_versions'],['0.18.39'])
        self.assertEqual(item['project_adoption']['version'],'0.18.85')
        self.assertEqual(item['next_action'],'按0.18.39核对候选')
        self.assertEqual(item['state'],'ready')
        self.assertTrue(any(peer['id']=='daily' for peer in item['overlapping_writes']))
        self.cli('relate','daily','--with','parallel','--source','fixture:shared-fault')
        linked=self.cli('list','--project','manager','--query','真实操作样本')
        self.assertEqual({row['id'] for row in linked['items']},{'daily','parallel'})
        self.assertEqual(self.cli('show','parallel')['revision'],1)

    def test_self_submit_complete_keep_cli_events_and_inbox_without_desktop_delivery(self):
        from apm.synchronization import install, inbox, drain
        runtime=Runtime(self.root/'ledger');install(runtime)
        self.addCleanup(runtime.close)
        runtime.apply({'operation_id':'sampleapp-scope','action':'create',
            'change':{**runtime.get('changes','seed'),'id':'sampleapp-scope','project':'SampleApp'}})
        self.create_start('SampleApp')
        run=runtime.get('changes','daily')['active_run_id']
        runtime.apply({'operation_id':'owner-registration','action':'register_session','run_id':run,
            'identity':{'provider':'codex','instance':'fixture','session':'daily-session','workspace':str(self.root)},
            'role':'owner','source_ref':'fixture:owner'})
        policy=self.root/'ledger/sync/policy.json'
        policy.write_text(json.dumps({'recipients':['daily-session'],'codex_cli':'fixture-cli'}))
        submitted=self.cli('submit','--artifact',str(self.artifact),'--receiver','daily-session','--next','核验c1',
            '--validation',str(self.evidence),'--result','固定成果','--validated-scope','实际行为')
        self.assertEqual(submitted['change']['state'],'waiting')
        self.cli('accept','--criterion','c1','--status','pass','--evidence',str(self.evidence),
            '--verifier','daily-session','--source','fixture:verification')
        completed=self.cli('complete','--source','fixture:adoption')
        self.assertEqual(completed['change']['state'],'done')
        with patch('apm.synchronization.subprocess.run') as desktop:
            drain(self.root/'ledger');desktop.assert_not_called()
        items=inbox(runtime,'daily-session')
        self.assertEqual([(x['kind'],x['status'],x['projection']) for x in items],
            [('submit','local_recorded','applied'),('complete','local_recorded','applied')])
        event=json.loads(runtime.db.execute("SELECT payload FROM events WHERE kind='complete'").fetchone()[0])
        self.assertEqual(event['request']['initiator_session'],'daily-session')
        self.assertEqual(self.cli('retry',completed['operation_id']),completed)
        self.assertEqual(len(inbox(runtime,'daily-session')),2)
        self.cli('inbox-ack',items[-1]['id'],'--receipt',str(self.evidence))
        self.assertEqual(inbox(runtime,'daily-session')[-1]['status'],'acknowledged')

    def test_failure_layers_and_no_claim_or_execution_invention(self):
        self.create_start()
        self.cli('fail','--summary','宿主在CreateProcess前拦截','--on','host-policy','--next','单动作重试',
            '--source','fixture:tool-result','--layer','tool_before_process')
        task=self.cli('show')
        self.assertEqual(task['state'],'active')
        self.assertEqual(task['execution_status']['failure_layer'],'tool_before_process')
        self.assertFalse(task['last_action']['execution_fact'])
        self.cli('pause','--source','fixture:human-pause','--condition','human resumes')
        error=self.cli('start','daily',success=False)
        self.assertEqual(error['layer'],'apm_business');self.assertEqual(error['delivery'],'rejected')
        self.assertEqual(error['error'],'paused')
        self.assertIn('retry_command',error)
        retry=self.cli('retry',error['operation_id'],success=False)
        self.assertEqual(retry['operation_id'],error['operation_id'])
        self.assertEqual(retry['retry_command'],error['retry_command'])
        self.assertEqual(self.cli('show','daily')['state'],'paused')

    def test_generated_id_and_registered_delegate_reuse_current_assignment(self):
        created=self.cli('create','--project','manager','--write-root',str(self.root),'--title','自动编号',
            '--next','接手','--source','fixture:human','--approval','fixture:approval','--criterion','真实交付')
        self.assertTrue(created['change']['id'].startswith('work-'))
        run=self.cli('start')['run']
        from apm.synchronization import install
        runtime=Runtime(self.root/'ledger');change=runtime.get('changes',run['change_id'])
        change['project']='SampleApp';runtime.put('changes',change);runtime.db.commit();install(runtime)
        old={**change,'id':'previous-delegate-work','owner':'delegate','state':'ready','active_run_id':None}
        runtime.apply({'operation_id':'old-create','action':'create','change':old})
        identity={'provider':'apm-managed','instance':'gui-cli-1','session':'delegate','workspace':str(self.root)}
        previous=runtime.apply({'operation_id':'old-start','action':'start','change_id':old['id'],'expected_revision':1,'identity':identity})['run']
        runtime.apply({'operation_id':'old-submit','action':'submit','change_id':old['id'],'expected_revision':2,
            'identity':identity,'run_id':previous['id'],'artifact':str(self.artifact),'receiver':'old-reviewer',
            'validation_ref':str(self.evidence),'next_action':'核对旧候选'})
        runtime.apply({'operation_id':'delegate-registration','action':'register_session','run_id':run['id'],
            'identity':{'provider':'codex','instance':'fixture','session':'delegate','workspace':str(self.root)},
            'role':'delegate','entity_ids':[],'source_ref':'fixture:explicit-delegation'})
        runtime.close()
        progress=self.cli('progress','--summary','委派成果','--next','交接',session='delegate')
        self.assertEqual(progress['change']['id'],created['change']['id'])
        self.assertEqual(progress['run_id'],run['id'])
        self.assertEqual(self.cli('show',session='delegate')['last_action']['session'],'delegate')
        runtime=Runtime(self.root/'ledger')
        self.assertEqual(runtime.get('changes',old['id'])['state'],'waiting')
        self.assertEqual(runtime.get('changes',old['id'])['revision'],3)
        runtime.close()

    def test_offline_current_owner_retains_cached_selection(self):
        self.create_start()
        snapshot=self.transport(None,'/api/overview')
        with patch.object(manage,'call',side_effect=urllib.error.URLError('offline')):
            selected=manage.session_change({},snapshot,'daily-session')
        self.assertEqual(selected['id'],'daily')

    def test_ambiguous_session_requires_concrete_task(self):
        self.create_start()
        snapshot=self.transport(None,'/api/overview')
        other=deepcopy(next(t for t in snapshot['changes'] if t['id']=='daily'));other['id']='other'
        snapshot['changes'].append(other)
        snapshot['runs'].append({**snapshot['runs'][0],'change_id':'other'})
        with self.assertRaises(ValueError):manage.current_change(snapshot,'daily-session')


class ShortBriefTests(unittest.TestCase):
    def test_bounded_view_preserves_pauses_and_separates_release_receipts(self):
        changes=[{'id':str(i),'title':'工作'+str(i),'project':'SampleApp','state':'active','revision':i,'owner':'author',
            'active_run_id':'run','next_action':'下一步','source_ref':'fixture:human','last_progress_summary':'x'*200,
            'last_action':{'at':f'2026-11-06T00:00:{i:02d}Z','summary':'修改已回传'}} for i in range(20)]
        changes.append({**changes[0],'id':'paused','state':'paused','resume_condition':'人类恢复','pause_source':'fixture:pause'})
        history={'projects':[{'id':'sampleapp','current':{'formal_version':'0.36','source_adoption':{'version':'0.38','commit':'new','verified_at':'2026-11-06'},
            'runtime_release':{'version':'0.36','commit':'old','verified_at':'2026-11-05'}}}]}
        full=build_brief({'changes':changes},history)
        short=short_brief(full)
        self.assertEqual(len(short['projects'][0]['tasks']),6)
        self.assertIn('源码采用回执：0.38',short['continuation_text'])
        self.assertIn('部署回执：0.36',short['continuation_text'])
        specific=short_brief(build_brief({'changes':changes},history,task_id='paused'),'paused')
        self.assertIn('人类恢复',specific['continuation_text'])
        self.assertIn('fixture:pause',specific['continuation_text'])
        self.assertLess(len(short['continuation_text']),len(full['continuation_text']))


if __name__=='__main__':unittest.main()
