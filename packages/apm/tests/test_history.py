import tempfile
import copy
from datetime import datetime, timedelta, timezone
import hashlib
import json
from pathlib import Path
import sqlite3
import unittest
import uuid

from apm.core import InputError
from apm.runtime import Runtime
from apm.history import History


class HistoryTests(unittest.TestCase):
    def setUp(self):
        self._tmp=tempfile.TemporaryDirectory(ignore_cleanup_errors=True);self.addCleanup(self._tmp.cleanup);self.root=Path(self._tmp.name)/'work'
        self.root.mkdir(parents=True)
        self.ledger=self.root/'ledger';r=Runtime(self.ledger,initialize=True);r.close()
        self.store=History(self.ledger,initialize=True)
        self.stamp=datetime.now(timezone.utc).isoformat()
        self.source=self.root/'original.json';self.source.write_text(json.dumps({'state':'waiting','version':'v1'}),encoding='utf-8')

    def tearDown(self):self.store.close()

    def manifest(self, state='waiting', assessed_at=None):
        raw=self.source.read_bytes();version=hashlib.sha256(raw).hexdigest();snapshot=self.root/(version+'.snapshot');snapshot.write_bytes(raw)
        return {'schema':1,'batch_id':'fixture','sources':[{'id':'s1','project_id':'p1','kind':'file','locator':str(self.source),'snapshot_path':str(snapshot),'sha256':version,'observed_at':self.stamp,'coverage':{'status':'complete','scope':'fixture two fields'}}],
            'facts':[{'id':'f1','entity_id':'e1','source_id':'s1','source_sha256':version,'selector':{'kind':'json','pointer':'/state'},'original_value':json.loads(raw)['state'],'field':'state','value':state,'temporal_role':'current','occurred_at':None,'grade':'source_reported'}],
            'projects':[{'id':'p1','title':'fixture project','based_on':['f1'],'assessed_at':assessed_at or self.stamp,'current':{'lifecycle':'ongoing','owner':'fixture owner','next_action':'inspect','trigger':'source_changed'}}],
            'entities':[{'id':'e1','project_id':'p1','title':'fixture capability','kind':'capability','based_on':['f1'],'assessed_at':assessed_at or self.stamp,'current':{'state':state,'owner':'fixture owner','next_action':'inspect actual result','trigger':'review_due'}}]}

    def apply(self,manifest,operation=None):
        return self.store.apply({'operation_id':operation or 'history:'+uuid.uuid4().hex,'action':'import','manifest':manifest})

    def test_identical_request_and_new_batch_reuse_facts_and_judgments(self):
        m=self.manifest();a=self.apply(m,'history:first');before=self.store.overview()
        self.assertEqual(self.apply(m,'history:first'),a);self.assertEqual(self.store.overview(),before)
        m['batch_id']='second';r=self.apply(m);after=self.store.overview()
        self.assertEqual(r['facts_added'],0);self.assertEqual(r['projections_applied'],0)
        self.assertEqual(after['facts_count'],1);self.assertEqual(after['entities'][0]['revision'],1)
        changed=copy.deepcopy(m);changed['batch_id']='changed'
        with self.assertRaises(InputError):self.apply(changed,'history:first')

    def test_sync_keeps_original_assertion_and_marks_changed_basis(self):
        self.apply(self.manifest());original=self.store.rows('history_facts')
        self.source.write_text('{"state":"done","version":"v2"}',encoding='utf-8')
        request={'operation_id':'history:sync1','action':'sync','source_ids':['s1']}
        result=self.store.apply(request);self.assertEqual(result['source_versions_added'],1)
        after=self.store.overview();self.assertEqual(after['entities'][0]['current']['state'],'waiting')
        self.assertEqual(after['entities'][0]['freshness'],'needs_review');self.assertEqual(self.store.rows('history_facts'),original)
        self.assertIn('stale_basis',{x['kind'] for x in after['issues'] if x['state']=='open'})
        self.assertEqual(self.store.apply(request),result)
        self.assertEqual(self.store.db.execute('select count(*) from history_sync_runs').fetchone()[0],1)

    def test_fact_readback_uses_referenced_snapshot_after_source_changes(self):
        self.apply(self.manifest());fact=self.store.rows('history_facts')[0]
        self.source.write_text('{"state":"done","version":"v2"}',encoding='utf-8')
        self.store.apply({'operation_id':'history:source-new','action':'sync','source_ids':['s1']})
        old=self.store.source_detail('s1',fact_id=fact['id'])
        self.assertEqual(old['preview'],'waiting');self.assertEqual(old['selected_version'],fact['source_sha256'])
        self.assertNotEqual(old['selected_version'],old['source']['head_digest'])
        with self.assertRaises(InputError):self.store.source_detail('s1',old['source']['head_digest'],fact['id'])

    def test_missing_owner_keeps_source_status_separate(self):
        m=self.manifest();m['entities'][0]['current']['owner']=None;self.apply(m)
        entity=self.store.overview()['entities'][0]
        self.assertEqual(entity['current']['state'],'waiting');self.assertEqual(entity['freshness'],'basis_checked_at_last_sync')
        self.assertEqual(entity['responsibility_status'],'needs_assignment')

    def test_explicit_increment_closes_issue_and_keeps_history(self):
        self.apply(self.manifest());self.source.write_text('{"state":"done","version":"v2"}',encoding='utf-8')
        self.store.apply({'operation_id':'history:sync','action':'sync','source_ids':['s1']})
        self.stamp=(datetime.now(timezone.utc)+timedelta(seconds=2)).isoformat()
        m=self.manifest('done');m['projects'][0]['expected_revision']=1;m['entities'][0]['expected_revision']=1
        self.apply(m);detail=self.store.detail('e1')
        self.assertEqual(detail['entity']['current']['state'],'done');self.assertEqual(len(detail['history']),2)
        self.assertFalse(detail['issues']);self.assertTrue(any(x['state']=='resolved' for x in self.store.rows('history_issues')))

    def test_older_judgment_is_retained_without_overwriting_current(self):
        old=self.manifest('waiting',assessed_at='2020-01-01T00:00:00+00:00')
        old['sources'][0]['observed_at']='2020-01-01T00:00:00+00:00'
        self.source.write_text('{"state":"done","version":"v2"}',encoding='utf-8')
        self.apply(self.manifest('done'))
        result=self.apply(old);self.assertEqual(result['older_judgments_retained'],2)
        self.assertEqual(self.store.detail('e1')['entity']['current']['state'],'done')
        self.assertTrue(any(not x['applied'] for x in self.store.rows('history_revisions')))

    def test_http_delayed_sync_retains_new_head_coverage_and_valid_basis(self):
        from fastapi.testclient import TestClient
        from apm.service import create_app
        self.apply(self.manifest());before=self.store.overview();head=before['sources'][0]
        older=self.root/'delayed.json';older.write_text('{"state":"done","version":"old"}',encoding='utf-8')
        sha=hashlib.sha256(older.read_bytes()).hexdigest();stamp='2020-01-01T00:00:00+00:00'
        request={'operation_id':'history:delayed-http','action':'sync','observations':[{'source_id':'s1','snapshot_path':str(older),'sha256':sha,'observed_at':stamp,'checked_at':stamp,'collection_status':'available'}]}
        headers={'Authorization':'Bearer fixture-local'}
        with TestClient(create_app(self.ledger,'fixture-local',18768),base_url='http://127.0.0.1:18768') as client:
            response=client.post('/api/history/command',headers=headers,json=request)
            self.assertEqual(response.status_code,200);self.assertEqual(response.json()['source_versions_added'],1)
            after=self.store.overview();self.assertEqual(after['sources'][0],head)
            self.assertEqual(after['entities'],before['entities']);self.assertEqual(after['facts_count'],1)
            self.assertEqual(client.post('/api/history/command',headers=headers,json=request).json(),response.json())
            self.assertEqual(self.store.overview(),after)
            failure={'operation_id':'history:delayed-failure','action':'sync','observations':[{'source_id':'s1','error':'historical timeout','checked_at':stamp}]}
            self.assertEqual(client.post('/api/history/command',headers=headers,json=failure).status_code,200)
            self.assertEqual(self.store.overview()['sources'][0],head)
        self.assertEqual(self.store.blob('s1',sha),older.read_bytes())
        old_import=self.manifest();old_import['sources'][0].update(collection_status='deferred',observed_at=stamp)
        self.apply(old_import);self.assertEqual(self.store.overview()['sources'][0],head)

    def test_successful_sync_after_later_failure_requires_fresh_observation(self):
        self.apply(self.manifest());base=datetime.fromisoformat(self.stamp)
        latest=(base+timedelta(seconds=2)).isoformat()
        self.store.apply({'operation_id':'history:new-failure','action':'sync','observations':[{'source_id':'s1','error':'latest timeout','checked_at':latest}]})
        failed=self.store.overview()['sources'][0]
        source=self.manifest()['sources'][0];late=(base+timedelta(seconds=1)).isoformat()
        observation={'source_id':'s1','snapshot_path':source['snapshot_path'],'sha256':source['sha256'],'observed_at':late,'checked_at':late,'collection_status':'available'}
        self.store.apply({'operation_id':'history:late-success','action':'sync','observations':[observation]})
        self.assertEqual(self.store.overview()['sources'][0],failed)
        fresh=(base+timedelta(seconds=3)).isoformat();observation.update(observed_at=fresh,checked_at=fresh)
        self.store.apply({'operation_id':'history:fresh-success','action':'sync','observations':[observation]})
        self.assertEqual(self.store.overview()['sources'][0]['availability'],'available')
        self.assertNotIn('error',self.store.overview()['sources'][0])

    def test_http_imported_unavailable_and_deferred_keep_latest_check(self):
        from fastapi.testclient import TestClient
        from apm.service import create_app
        base=datetime.fromisoformat(self.stamp)
        for status in ['unavailable','deferred']:
            with self.subTest(status=status):
                ledger=self.root/status;Runtime(ledger,initialize=True).close();store=History(ledger,initialize=True)
                try:
                    manifest=self.manifest();store.apply({'operation_id':'history:initial','action':'import','manifest':manifest})
                    first=store.overview()['sources'][0];later=(base+timedelta(seconds=2)).isoformat()
                    failure=copy.deepcopy(manifest);failure.update(facts=[],projects=[],entities=[])
                    failure['sources'][0].update(collection_status=status,observed_at=later,checked_at=later,error='fixture collection pending',coverage={'status':'deferred','reason':'fixture source pending'})
                    request={'operation_id':'history:import-failure','action':'import','manifest':failure}
                    headers={'Authorization':'Bearer fixture-local'}
                    with TestClient(create_app(ledger,'fixture-local',18768),base_url='http://127.0.0.1:18768') as client:
                        response=client.post('/api/history/command',headers=headers,json=request);self.assertEqual(response.status_code,200)
                        failed=store.overview()['sources'][0]
                        self.assertEqual(failed['observed_at'],first['observed_at']);self.assertEqual(failed['head_digest'],first['head_digest'])
                        self.assertEqual(failed['checked_at'],later);self.assertEqual(failed['availability'],status)
                        source=manifest['sources'][0];delayed=(base+timedelta(seconds=1)).isoformat()
                        observation={'source_id':'s1','snapshot_path':source['snapshot_path'],'sha256':source['sha256'],'observed_at':delayed,'checked_at':delayed,'collection_status':'available'}
                        command={'operation_id':'history:delayed-success','action':'sync','observations':[observation]}
                        self.assertEqual(client.post('/api/history/command',headers=headers,json=command).status_code,200)
                        self.assertEqual(store.overview()['sources'][0],failed)
                        self.assertIn('source_unavailable',{i['kind'] for i in store.overview()['issues'] if i['state']=='open'})
                        self.assertEqual(client.post('/api/history/command',headers=headers,json=request).json(),response.json())
                        self.assertEqual(store.overview()['sources'][0],failed)
                        fresh=(base+timedelta(seconds=3)).isoformat();observation.update(observed_at=fresh,checked_at=fresh)
                        self.assertEqual(client.post('/api/history/command',headers=headers,json={**command,'operation_id':'history:fresh-success'}).status_code,200)
                        self.assertEqual(store.overview()['sources'][0]['availability'],'available')
                        self.assertFalse(any(i['kind']=='source_unavailable' and i['state']=='open' for i in store.overview()['issues']))
                finally:store.close()

    def test_conflicting_current_claims_are_visible(self):
        m=self.manifest();other=self.root/'other.json';other.write_text('{"state":"done"}',encoding='utf-8');raw=other.read_bytes();sha=hashlib.sha256(raw).hexdigest()
        m['sources'].append({**m['sources'][0],'id':'s2','locator':str(other),'snapshot_path':str(other),'sha256':sha})
        m['facts'].append({**m['facts'][0],'id':'f2','source_id':'s2','source_sha256':sha,'original_value':'done','value':'done'})
        m['entities'][0]['based_on']=['f1','f2'];self.apply(m)
        self.assertIn('conflicting_basis',{x['kind'] for x in self.store.detail('e1')['issues']})

    def test_wrong_source_quote_or_hash_rolls_back_all_domain_rows(self):
        m=self.manifest();m['facts'][0]['original_value']='invented'
        with self.assertRaises(InputError):self.apply(m)
        self.assertEqual(self.store.rows('history_sources'),[]);self.assertEqual(self.store.rows('history_facts'),[])
        self.assertEqual(self.store.runtime.snapshot()['event_count'],0)
        m=self.manifest();m['sources'][0]['sha256']='0'*64
        with self.assertRaises(InputError):self.apply(m)
        self.assertEqual(self.store.rows('history_entities'),[])

    def test_dependency_cycle_rolls_back(self):
        m=self.manifest();m['entities'].append({**m['entities'][0],'id':'e2'})
        m['entities'][0]['dependencies']=[{'producer':'e2','gate':'adoption_verified','source_refs':['s1']}]
        m['entities'][1]['dependencies']=[{'producer':'e1','gate':'criterion_passed','source_refs':['s1']}]
        with self.assertRaises(InputError) as error:self.apply(m)
        self.assertEqual(error.exception.error_code,'dependency_cycle');self.assertEqual(self.store.rows('history_facts'),[])

    def test_missing_owner_evidence_and_deferred_source_have_actions(self):
        m=self.manifest();m['entities'][0]['current']['owner']=None
        m['facts'][0]['evidence']=[{'path':str(self.root/'missing-report.json'),'sha256':None}]
        m['sources'].append({'id':'unread','project_id':'p1','kind':'file','locator':str(self.root/'unread.md'),'collection_status':'deferred','observed_at':self.stamp,'coverage':{'status':'deferred','reason':'original range pending'}})
        self.apply(m);overview=self.store.overview();types={x['kind'] for x in overview['issues'] if x['state']=='open'}
        self.assertTrue({'missing_owner','evidence_unavailable','coverage_gap','source_unavailable'}<=types)
        self.assertEqual(overview['coverage']['inventory_sources'],2);self.assertEqual(overview['coverage']['global_denominator'],'unknown')
        self.assertTrue(all(x['owner'] and x['next_action'] and x['trigger'] for x in overview['issues']))

    def test_runtime_records_are_preserved_and_schema_stays_compatible(self):
        before=self.store.runtime.snapshot();self.apply(self.manifest());after=self.store.runtime.snapshot()
        self.assertEqual(before['changes'],after['changes']);self.assertEqual(before['runs'],after['runs'])
        self.assertEqual(after['event_count'],before['event_count']+1)
        self.assertEqual(self.store.db.execute('pragma user_version').fetchone()[0],201)

    def test_source_identity_and_cross_project_basis_require_explicit_handling(self):
        m=self.manifest();self.apply(m)
        changed=copy.deepcopy(m);changed['sources'][0]['locator']=str(self.root/'different.json')
        with self.assertRaises(InputError) as raised:self.apply(changed)
        self.assertEqual(raised.exception.error_code,'source_identity_conflict')
        changed=copy.deepcopy(m);changed['entities'][0]['project_id']='other-project'
        with self.assertRaises(InputError) as raised:self.apply(changed)
        self.assertEqual(raised.exception.error_code,'basis_scope')

    def test_scope_narrowing_retains_history_and_excludes_coverage_and_tasks(self):
        m=self.manifest();m['entities'][0]['current']['owner']=None;self.apply(m)
        original=self.store.get('history_entities','e1')
        scope={'operation_id':'history:narrow','action':'scope','source_ref':'fixture:human-narrowing',
               'projects':[{'id':'p2','title':'current project','root':str(self.root)}]}
        self.store.apply(scope)
        view=self.store.overview();self.assertEqual(view['projects'],[]);self.assertEqual(view['entities'],[])
        self.assertEqual(view['sources'],[]);self.assertEqual(view['issues'],[]);self.assertEqual(view['facts_count'],0)
        archive=self.store.overview(True);self.assertEqual(len(archive['entities']),1)
        self.assertEqual(archive['entities'][0]['scope_status'],'out_of_scope_retained')
        self.assertEqual(self.store.get('history_entities','e1'),original)
        self.assertEqual(self.store.collect_sync(),[])
        with self.assertRaises(InputError) as raised:self.apply(self.manifest())
        self.assertEqual(raised.exception.error_code,'project_scope')
        self.assertEqual(self.store.apply(scope)['ok'],True)

    def test_scope_change_requires_current_scope_revision(self):
        first={'operation_id':'history:scope-a','action':'scope','source_ref':'fixture:scope-a','projects':[{'id':'p1','title':'first','root':str(self.root)}]}
        self.store.apply(first)
        second={**first,'operation_id':'history:scope-b','projects':[{'id':'p2','title':'second','root':str(self.root)}]}
        with self.assertRaises(InputError) as raised:self.store.apply(second)
        self.assertEqual(raised.exception.error_code,'revision_conflict')
        second['expected_scope_id']='history:scope-a';self.store.apply(second)
        self.assertEqual(self.store.overview()['scope']['projects'][0]['id'],'p2')


if __name__=='__main__':unittest.main()
