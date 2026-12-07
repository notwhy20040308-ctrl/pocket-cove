import tempfile
from copy import deepcopy
from contextlib import closing
from pathlib import Path
import json
import sqlite3
import unittest
from unittest.mock import patch
import uuid

from fastapi.testclient import TestClient
from apm.history import History
from apm.runtime import Runtime
from apm.service import create_app

from apm.panorama import build_panorama
from apm.sessions import decorate_changes, decorate_history, registered_threads


class PanoramaTests(unittest.TestCase):
    def setUp(self):
        self.snapshot = {'cursor': 7, 'changes': [
            {'id': 'work', 'project': 'P', 'title': '候选等待验收', 'state': 'waiting', 'revision': 6,
             'owner': '当前统筹', 'next_action': '核验候选', 'review_at': '2099-01-01T00:00:00Z'}]}
        self.history = {'projects': [{'id': 'p', 'title': '项目', 'current': {}}], 'sources': [],
            'entities': [
                {'id': 'cap', 'project_id': 'p', 'title': '已关联能力', 'current': {'state': 'active',
                 'runtime_task_id': 'work', 'runtime_task_revision': 3, 'owner': '来源作者'}},
                {'id': 'pause', 'project_id': 'p', 'title': '暂停能力', 'current': {'state': 'paused', 'next_action': '人类恢复'}},
                {'id': 'later', 'project_id': 'p', 'title': '后置能力', 'current': {'state': 'waiting', 'phase': 'deferred'},
                 'dependencies': [{'producer': 'cap', 'gate': 'criterion_passed'}]}]}

    def test_graph_uses_current_work_and_keeps_pause_defer_and_dependency(self):
        original = deepcopy(self.history)
        result = build_panorama(self.snapshot, self.history, [], [], 'p')
        nodes = {x['id']: x for x in result['nodes']}
        self.assertEqual(nodes['cap']['state'], 'waiting')
        self.assertEqual(nodes['cap']['owner'], '当前统筹')
        self.assertEqual(nodes['cap']['source_current']['owner'], '来源作者')
        self.assertTrue(nodes['cap']['linked_work']['needs_review'])
        self.assertNotIn('work', nodes)
        self.assertEqual(nodes['pause']['state'], 'paused')
        self.assertTrue(nodes['later']['deferred'])
        self.assertTrue(any(e['source']=='cap' and e['target']=='later' and e['gate']=='criterion_passed' for e in result['edges']))
        self.assertEqual(original, self.history)

    def test_explicit_cross_project_binding_shows_live_pause(self):
        self.snapshot['changes'][0].update(project='Device', state='paused', resume_condition='人类明确恢复')
        graph = build_panorama(self.snapshot, self.history, [], [], 'p')
        node = next(x for x in graph['nodes'] if x['id']=='cap')
        self.assertEqual(node['state'], 'paused')
        self.assertEqual(node['resume_condition'], '人类明确恢复')
        self.assertEqual(node['linked_work']['project'], 'Device')
        self.assertEqual(node['source_current']['state'], 'active')

    def test_checked_adoption_and_design_keep_business_states_without_runtime_binding(self):
        self.history['entities'].extend([
            {'id': 'adopted', 'project_id': 'p', 'title': '正式采用后观察',
             'freshness': 'basis_checked_at_last_sync', 'current': {'state': 'waiting',
                 'phase': 'formally_adopted_natural_behavior_observation', 'owner': '原统筹'}},
            {'id': 'design', 'project_id': 'p', 'title': '等待设计',
             'freshness': 'basis_checked_at_last_sync', 'current': {'state': 'waiting', 'phase': 'design_decision'}}])
        original = deepcopy(self.history)
        nodes = {x['id']: x for x in build_panorama(self.snapshot, self.history, [], [], 'p')['nodes']}
        for key in ['adopted', 'design']:
            self.assertEqual(nodes[key]['state'], 'waiting')
            self.assertEqual(nodes[key]['coverage'], 'basis_checked_at_last_sync')
            self.assertIsNone(nodes[key]['task_id'])
        self.assertEqual(nodes['adopted']['owner'], '原统筹')
        self.assertEqual(nodes['pause']['state'], 'paused')
        self.assertTrue(nodes['later']['deferred'])
        self.assertEqual(self.history, original)

    def test_dates_are_occurrence_dates_and_scope_is_project_specific(self):
        facts = [{'id':'f1','entity_id':'cap','occurred_at':'2026-10-01T00:00:00Z','field':'adopted_version',
                  'value':'v1','source_id':'s','source_sha256':'sha'},
                 {'id':'f2','entity_id':'cap','occurred_at':None,'field':'state','value':'active'},
                 {'id':'f3','entity_id':'other','occurred_at':'2026-11-03T00:00:00Z'}]
        events = [{'sequence':7,'kind':'submit','created_at':'2026-11-02T00:00:00Z',
                   'payload':{'request':{'change_id':'work','next_action':'验证候选'},'result':{}}}]
        result = build_panorama(self.snapshot, self.history, facts, events, 'P')
        self.assertEqual([x['id'] for x in result['timeline']], ['event:7','f1'])
        self.assertEqual(result['undated_facts'], 1)
        self.assertEqual(result['timeline'][1]['at'], facts[0]['occurred_at'])

    def test_current_sessions_use_only_exact_existing_registry_ids(self):
        tmp_dir = tempfile.TemporaryDirectory(ignore_cleanup_errors=True); self.addCleanup(tmp_dir.cleanup); root = Path(tmp_dir.name) / uuid.uuid4().hex
        root.mkdir(parents=True)
        database = root / 'threads.sqlite'
        real, fake = str(uuid.uuid4()), str(uuid.uuid4())
        with closing(sqlite3.connect(database)) as db:
            db.execute('CREATE TABLE threads (id TEXT PRIMARY KEY,title TEXT)')
            db.execute('INSERT INTO threads VALUES (?,?)', (real,'实际执行会话'))
            db.commit()
        changes = [{**self.snapshot['changes'][0], 'owner': '作者' + real, 'receiver': fake}]
        runs = [{'id':'r','change_id':'work','session':real},{'id':'fake','change_id':'work','session':fake}]
        decorate_changes(changes, runs, database)
        self.assertEqual([x['id'] for x in changes[0]['sessions']], [real])
        self.assertEqual(changes[0]['sessions'][0]['url'], 'codex://threads/'+real)
        self.assertEqual(changes[0]['sessions'][0]['roles'], ['负责人','执行记录'])
        decorate_history(self.history['entities'], [], [], changes, database)
        self.assertEqual(self.history['entities'][0]['sessions'][0]['id'], real)
        self.assertEqual(registered_threads([real], root/'missing.sqlite'), {})

    def test_open_session_auth_scope_and_exact_dispatch_preserve_ledger(self):
        tmp_dir = tempfile.TemporaryDirectory(ignore_cleanup_errors=True); self.addCleanup(tmp_dir.cleanup); root = Path(tmp_dir.name) / uuid.uuid4().hex
        home = root/'codex';home.mkdir(parents=True)
        real, unrelated = str(uuid.uuid4()), str(uuid.uuid4())
        with closing(sqlite3.connect(home/'state_5.sqlite')) as db:
            db.execute('CREATE TABLE threads (id TEXT PRIMARY KEY,title TEXT)')
            db.executemany('INSERT INTO threads VALUES (?,?)', [(real,'事项执行'),(unrelated,'其他会话')])
            db.commit()
        runtime = Runtime(root, initialize=True)
        task = {**self.snapshot['changes'][0], 'owner': real}
        runtime.db.execute('INSERT INTO changes(id,payload) VALUES (?,?)',('work',json.dumps(task)))
        runtime.db.commit();runtime.close()
        History(root,initialize=True).close()
        headers = {'Authorization':'Bearer test'}
        with patch.dict('os.environ',{'CODEX_HOME':str(home)}), patch('apm.service.os.startfile',create=True) as launch:
            with TestClient(create_app(root,'test',18784),base_url='http://127.0.0.1:18784') as client:
                self.assertEqual(client.get('/api/panorama').status_code,401)
                graph = client.get('/api/panorama?project=P',headers=headers).json()
                self.assertEqual(next(n for n in graph['nodes'] if n['id']=='work')['sessions'][0]['id'],real)
                for body in [{'thread_id':unrelated},{'thread_id':'../../bad'},{'thread_id':[]}]:
                    self.assertEqual(client.post('/api/session/open',json=body,headers=headers).status_code,400)
                self.assertEqual(client.post('/api/session/open',json={'thread_id':real}).status_code,401)
                self.assertEqual(client.post('/api/session/open',content='bad',headers=headers).status_code,400)
                self.assertEqual(client.post('/api/session/open',json={'thread_id':real},headers={**headers,'Origin':'https://other.invalid'}).status_code,403)
                launch.assert_not_called()
                self.assertEqual(client.post('/api/session/open',json={'thread_id':real},headers=headers).json(),{'accepted':True,'thread_id':real})
                launch.assert_called_once_with('codex://threads/'+real)
                overview=client.get('/api/overview',headers=headers).json()
                self.assertEqual(overview['cursor'],0)
                self.assertEqual({k:v for k,v in overview['changes'][0].items() if k not in {'sessions','readable'}},task)
            self.assertEqual(overview['changes'][0]['readable']['owner'],overview['changes'][0]['sessions'][0]['readable_name'])


if __name__ == '__main__':
    unittest.main()
