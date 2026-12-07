import tempfile
from copy import deepcopy
from datetime import datetime, timezone
from pathlib import Path
import unittest
import uuid

from fastapi.testclient import TestClient
from apm.briefing import build_brief
from apm.history import History
from apm.runtime import Runtime
from apm.runtime_hook import alignment_context
from apm.service import create_app


class BriefingTests(unittest.TestCase):
    def setUp(self):
        self.now = datetime(2026, 11, 3, tzinfo=timezone.utc)
        self.change = {'id': 'feature', 'project': 'SampleApp', 'title': '原始体验目标', 'state': 'waiting',
                       'revision': 4, 'owner': '原负责会话', 'next_action': '核验固定候选',
                       'source_ref': 'human:request', 'authorization': {'status': 'approved', 'ref': 'human:approval', 'scope': '本次体验改造'},
                       'review_at': '2026-11-02T00:00:00Z', 'candidate_round': 2, 'criteria_revision': 1,
                       'submitted_candidate': {'artifact': {'path': 'candidate.zip', 'sha256': 'same-bytes'}},
                       'criteria': [{'id': 'c1', 'expected': '真实入口保留草稿', 'required': True}],
                       'acceptance': {'c1': {'status': 'pass', 'candidate_sha256': 'same-bytes', 'candidate_round': 1, 'criteria_revision': 1}}}
        self.history = {'cursor': 8, 'projects': [{'id': 'sampleapp', 'title': '示例项目', 'goal': '长期目标',
                       'authority_entry': './project/spec', 'current': {'scope_controls': [{'scope': '手机运行', 'state': 'paused'}]}}],
                       'entities': [{'id': 'chat', 'project_id': 'sampleapp', 'title': '长期聊天能力', 'current': {'state': 'done'}}]}

    def build(self, changes=None, **kwargs):
        return build_brief({'cursor': 7, 'changes': changes or [self.change]}, self.history, now=self.now, **kwargs)

    def test_previous_candidate_pass_is_pending_after_rework(self):
        task = self.build()['projects'][0]['tasks'][0]
        self.assertEqual(task['acceptance']['passed'], 0)
        self.change['acceptance']['c1']['candidate_round'] = 2
        self.assertEqual(self.build()['projects'][0]['tasks'][0]['acceptance']['passed'], 1)
        self.change['criteria_revision'] = 2
        self.assertEqual(self.build()['projects'][0]['tasks'][0]['acceptance']['passed'], 0)

    def test_historical_criterion_wording_survives_read_projection(self):
        self.change['criteria'] = [
            {'id': 'c1', 'expected_behavior': '历史验收原文', 'required': True},
            {'id': 'c2', 'expected': '当前验收原文', 'expected_behavior': '旧版原文'},
            {'id': 'c3', 'required': True}]
        original = deepcopy(self.change)
        result = self.build()
        criteria = result['projects'][0]['tasks'][0]['acceptance']['criteria']
        self.assertEqual([row['expected'] for row in criteria], ['历史验收原文', '当前验收原文', '验收行为待补充'])
        self.assertIn('验收 c1 [pending]：历史验收原文', result['continuation_text'])
        self.assertIn('验收 c3 [pending]：验收行为待补充', result['continuation_text'])
        self.assertEqual(self.change, original)

    def test_pause_keeps_restore_condition_separate_from_attention(self):
        self.change.update(state='paused', owner='', resume_condition='人类明确恢复手机运行', pause_source='human:pause')
        result = self.build()
        self.assertEqual(result['counts']['paused'], 1)
        self.assertEqual(result['projects'][0]['attention_count'], 0)
        self.assertIn('人类明确恢复手机运行', result['continuation_text'])
        self.assertIn('手机运行 · paused', result['continuation_text'])
        self.assertIn('human:pause', result['continuation_text'])
        restored = alignment_context(self.change)
        self.assertEqual(restored['resume_condition'], '人类明确恢复手机运行')
        self.assertEqual(restored['pause_source'], 'human:pause')

    def test_project_and_task_selection_preserves_origin_and_excludes_other_projects(self):
        other = {**deepcopy(self.change), 'id': 'other', 'project': 'Other', 'title': '其他项目'}
        result = self.build([other, self.change], project='sampleapp', task_id='feature')
        self.assertEqual(len(result['projects']), 1)
        self.assertEqual(len(result['projects'][0]['capabilities']), 1)
        self.assertIn('human:request', result['continuation_text'])
        self.assertIn('human:approval', result['continuation_text'])
        self.assertIn('真实入口保留草稿', result['continuation_text'])
        self.assertNotIn('其他项目', result['continuation_text'])
        with self.assertRaises(ValueError): self.build([other, self.change], project='Other', task_id='feature')
        with self.assertRaises(ValueError): self.build(project='unknown')

    def test_attention_uses_recorded_status_and_review_time(self):
        task = self.build()['projects'][0]['tasks'][0]
        self.assertEqual(task['attention'], ['等待验收回传', '已到复核时间'])
        self.change['state'] = 'active'
        self.change['review_at'] = '2026-11-04T00:00:00Z'
        self.assertEqual(self.build()['projects'][0]['tasks'][0]['attention'], [])

    def test_history_open_entries_preserve_responsibility_and_pause_in_brief(self):
        self.history['entities'] = [
            {'id':'direction','project_id':'sampleapp','title':'整体方向','based_on':['human:direction'],
             'current':{'state':'waiting','owner':'原统筹','next_action':'讨论组合依据','candidate_version':'0.35'}},
            {'id':'character','project_id':'sampleapp','title':'角色','current':{'state':'paused','owner':'原作者','next_action':'等待恢复'}}]
        result=self.build(task_id='direction')
        self.assertIn('原统筹',result['continuation_text'])
        self.assertIn('讨论组合依据',result['continuation_text'])
        self.assertIn('0.35',result['continuation_text'])
        result=self.build()
        self.assertEqual(len(result['projects'][0]['continuations']),3)
        self.assertEqual(result['projects'][0]['history_open'][1]['attention'],[])

    def test_explicitly_deferred_history_keeps_revisit_condition_out_of_attention(self):
        self.history['entities']=[{'id':'wind','project_id':'sampleapp','title':'风动',
            'current':{'state':'waiting','phase':'deferred','owner':'原作者','next_action':'有后续制作安排再接续'}}]
        p=self.build()['projects'][0]
        self.assertEqual(p['history_open'][0]['attention'],[])
        self.assertIn('明确后置',self.build()['continuation_text'])
        self.assertIn('有后续制作安排再接续',self.build()['continuation_text'])

    def test_linked_work_is_deduplicated_and_version_difference_visible(self):
        self.history['entities']=[{'id':'linked','project_id':'sampleapp','title':'相同工作',
            'current':{'state':'active','runtime_task_id':'feature','runtime_task_revision':2}}]
        result=self.build();project=result['projects'][0]
        self.assertEqual(len(project['continuations']),1)
        self.assertEqual(project['history_open'],[])
        self.assertEqual(project['capabilities'][0]['current']['state'],'active')
        self.assertEqual(project['capabilities'][0]['linked_work']['state'],'waiting')
        self.assertIn('来源任务Rev 2；当前任务Rev 4',result['continuation_text'])

    def test_history_queue_uses_linked_work_action_and_preserves_source(self):
        from apm.manage import history_queue_item
        source={'state':'active','owner':'原开发','next_action':'继续开发','runtime_task_revision':3}
        entity={'id':'qq','current':source,'linked_work':{'id':'work','revision':6,'recorded_revision':3,
            'state':'waiting','owner':'统筹','next_action':'审阅固定候选','needs_review':True}}
        item=history_queue_item(entity)
        self.assertEqual(item['current']['state'],'waiting')
        self.assertEqual(item['current']['next_action'],'审阅固定候选')
        self.assertEqual(item['current']['runtime_task_revision'],6)
        self.assertEqual(item['source_current'],source)
        self.assertEqual(item['freshness'],'needs_review')
        self.assertEqual(entity['current']['state'],'active')

    def test_checked_history_continues_while_coverage_is_counted_separately(self):
        self.history['entities'] = [
            {'id': 'adopted', 'project_id': 'sampleapp', 'title': '采用后观察',
             'freshness': 'basis_checked_at_last_sync',
             'current': {'state': 'waiting', 'phase': 'formally_adopted_natural_behavior_observation',
                         'owner': '原统筹', 'next_action': '沿真实使用观察'}},
            {'id': 'design', 'project_id': 'sampleapp', 'title': '设计取舍',
             'current': {'state': 'waiting', 'phase': 'design_decision', 'next_action': '提交设计'}}]
        self.history['issues'] = [
            {'id': 'coverage', 'project_id': 'sampleapp', 'entity_id': 'source', 'state': 'open',
             'category': 'source_coverage', 'message': '来源剩余范围待提取'},
            {'id': 'resolved', 'project_id': 'sampleapp', 'entity_id': 'design', 'state': 'resolved',
             'category': 'responsibility', 'message': '旧责任问题'},
            {'id': 'other', 'project_id': 'Other', 'entity_id': 'design', 'state': 'open',
             'category': 'trust', 'message': '其他项目问题'}]
        original = deepcopy(self.history)
        project = self.build()['projects'][0]
        self.assertEqual([x['id'] for x in project['history_open']], ['adopted', 'design'])
        self.assertEqual([x['attention'] for x in project['history_open']], [[], []])
        self.assertEqual(project['review_counts'], {'responsibility_basis': 0, 'linked_versions': 0, 'source_coverage': 1})
        self.assertIn('沿真实使用观察', self.build()['continuation_text'])
        self.assertEqual(self.history, original)

    def test_history_attention_tracks_open_problems_and_retains_pause_defer(self):
        self.history['entities'] = [
            {'id': key, 'project_id': 'sampleapp', 'title': key,
             'current': {'state': state, 'phase': phase}}
            for key, state, phase in [('design', 'waiting', 'design_decision'),
                                      ('paused', 'paused', ''), ('later', 'waiting', 'deferred')]]
        self.history['issues'] = [
            {'id': key, 'project_id': 'sampleapp', 'entity_id': key, 'state': 'open',
             'category': 'responsibility', 'message': '下一步待补齐'}
            for key in ['design', 'paused', 'later']]
        project = self.build()['projects'][0]
        rows = {x['id']: x for x in project['history_open']}
        self.assertEqual(rows['design']['attention'], ['责任待核对：下一步待补齐'])
        self.assertEqual(rows['paused']['attention'], [])
        self.assertEqual(rows['later']['attention'], [])
        self.assertEqual(project['review_counts']['responsibility_basis'], 3)

    def test_linked_history_problems_follow_current_work_and_revision(self):
        self.history['entities'] = [{'id': 'linked', 'project_id': 'sampleapp', 'title': '关联历史',
            'current': {'state': 'active', 'runtime_task_id': 'feature', 'runtime_task_revision': 3}}]
        self.history['issues'] = [{'id': 'basis', 'project_id': 'sampleapp', 'entity_id': 'linked',
            'state': 'open', 'category': 'trust', 'message': '原件依据已变化'}]
        for project_name in ['SampleApp', 'Other']:
            with self.subTest(project=project_name):
                self.change.update(project=project_name, state='active', review_at='2099-01-01T00:00:00Z')
                project = self.build(project='sampleapp')['projects'][0]
                row = project['continuations'][0]
                self.assertEqual(row['attention'], ['依据待核对：原件依据已变化', '关联历史版本待核对'])
                self.assertEqual(project['review_counts']['linked_versions'], 1)
                self.change['state'] = 'paused'
                paused = self.build(project='sampleapp')['projects'][0]
                self.assertEqual(paused['continuations'][0]['attention'], [])
                self.assertEqual(paused['review_counts']['linked_versions'], 1)
        self.change.update(project='SampleApp', state='active')
        self.history['entities'][0]['current']['runtime_task_revision'] = 4
        self.history['issues'][0]['state'] = 'resolved'
        project = self.build()['projects'][0]
        self.assertEqual(project['tasks'][0]['attention'], [])
        self.assertEqual(project['review_counts']['linked_versions'], 0)

    def test_next_review_excludes_paused_and_updates_attention_when_due(self):
        self.change.update(state='active',review_at='2026-11-03T00:00:01Z')
        before=self.build()
        self.assertEqual(before['next_review_at'],'2026-11-03T00:00:01+00:00')
        after=build_brief({'changes':[self.change]},self.history,now=datetime(2026,11,3,0,0,2,tzinfo=timezone.utc))
        self.assertIn('已到复核时间',after['projects'][0]['tasks'][0]['attention'])
        self.change['state']='paused'
        self.assertIsNone(self.build()['next_review_at'])


class BriefEndpointTests(unittest.TestCase):
    def test_historical_criteria_load_in_overview_brief_and_panorama(self):
        tmp_dir = tempfile.TemporaryDirectory(ignore_cleanup_errors=True); self.addCleanup(tmp_dir.cleanup); root = Path(tmp_dir.name) / uuid.uuid4().hex
        runtime = Runtime(root, initialize=True)
        change = {'id': 'legacy', 'project': 'AIProjectManager', 'title': '历史事项',
                  'state': 'active', 'revision': 1, 'owner': 'owner', 'next_action': '检查原文',
                  'criteria': [{'id': 'c1', 'expected_behavior': '历史验收原文', 'required': True}]}
        runtime.put('changes', change)
        runtime.db.commit()
        History(root, initialize=True).close()
        before = runtime.get('changes', 'legacy')
        with TestClient(create_app(root, 'test-token', 8773), base_url='http://127.0.0.1:8773') as client:
            headers = {'Authorization': 'Bearer test-token'}
            for route in ['/api/overview', '/api/brief', '/api/brief?compact=true', '/api/brief?task=legacy', '/api/panorama']:
                with self.subTest(route=route):
                    response = client.get(route, headers=headers)
                    self.assertEqual(response.status_code, 200)
                    self.assertIn('历史事项' if 'compact=true' in route else '历史验收原文', response.text)
            criterion = client.get('/api/overview', headers=headers).json()['changes'][0]['criteria'][0]
            self.assertEqual(criterion['expected'], '历史验收原文')
        self.assertEqual(runtime.get('changes', 'legacy'), before)
        self.assertEqual(runtime.db.execute('SELECT count(*) FROM events').fetchone()[0], 0)
        runtime.close()

    def test_authenticated_read_preserves_events_and_projection(self):
        tmp_dir = tempfile.TemporaryDirectory(ignore_cleanup_errors=True); self.addCleanup(tmp_dir.cleanup); root = Path(tmp_dir.name) / uuid.uuid4().hex
        runtime = Runtime(root, initialize=True)
        runtime.close()
        store = History(root, initialize=True)
        store.close()
        with TestClient(create_app(root, 'test-token', 8773), base_url='http://127.0.0.1:8773') as client:
            self.assertEqual(client.get('/api/brief').status_code, 401)
            headers = {'Authorization': 'Bearer test-token'}
            before = client.get('/api/overview', headers=headers).json()
            response = client.get('/api/brief', headers=headers)
            self.assertEqual(response.status_code, 200)
            self.assertEqual(response.json()['runtime_cursor'], before['cursor'])
            self.assertEqual(client.get('/api/overview', headers=headers).json(), before)
            self.assertEqual(client.get('/api/brief?project=unknown', headers=headers).status_code, 400)


if __name__ == '__main__':
    unittest.main()
