from copy import deepcopy
import hashlib
import json
from pathlib import Path
import unittest

from apm.core import InputError
from apm.presentation import Reader,reference,resolve_reference,stage_view,notification_in_input

class PresentationTests(unittest.TestCase):
    def test_real_acknowledged_handoff_keeps_routing_and_current_conclusion(self):
        fixture=json.loads((Path(__file__).parent/'fixtures/readable-handoff-real.json').read_text(encoding='utf-8'))
        original=deepcopy(fixture)
        item,change=fixture['item'],fixture['change']
        view=stage_view(item,change,fixture['catalog'])
        self.assertIn(change['title'],view['text'])
        self.assertIn('当前：已交付',view['text'])
        self.assertIn('已接收',view['text'])
        self.assertNotIn(item['id'],view['text'])
        self.assertNotIn(change['owner'],view['text'])
        self.assertNotIn(item['recipient'],view['text'])
        self.assertNotIn('e49c27f035031e5ee3140b77ba379e7f992d3635',view['text'])
        self.assertIn('e49c27f0',view['text'])
        self.assertEqual(view['metadata'],{'delivery_id':item['id'],'task_id':change['id'],
            'recipient':item['recipient'],'event_revision':6,'current_revision':10})
        self.assertEqual(fixture,original)

    def test_numeric_task_ids_leave_numbers_and_generated_references_intact(self):
        reader=Reader(catalog={},tasks=[{'id':str(i),'title':'工作'+str(i)} for i in range(20)])
        text='版本0.18.33，22.9万条，当前7项；'+reference('some-task')
        self.assertEqual(reader.text(text),text)
        self.assertEqual(reader.text(reader.text(text)),text)

    def test_same_named_tasks_and_ambiguous_reference(self):
        rows=[];prefixes={}
        for i in range(100):
            row={'id':'same-named-task-'+str(i),'title':'同名任务'}
            prefix=hashlib.sha256(row['id'].encode()).hexdigest()[0]
            if prefix in prefixes:
                rows=[prefixes[prefix],row];break
            prefixes[prefix]=row
        self.assertEqual(len(rows),2)
        self.assertNotEqual(reference(rows[0]['id']),reference(rows[1]['id']))
        for row in rows:self.assertEqual(resolve_reference(reference(row['id']),rows),row)
        with self.assertRaises(InputError) as rejected:resolve_reference('T:'+prefix,rows)
        self.assertEqual(rejected.exception.error_code,'reference_ambiguous')

    def test_new_and_legacy_native_messages_match_exact_notification(self):
        item={'id':'stage-'+('a'*64),'reference':'E:4f72faae7120'}
        for message in ['APM交接〔E:4f72faae7120〕\n任务：验收','APM阶段事件 '+item['id']+'：验收']:
            self.assertTrue(notification_in_input([{'type':'text','text':message}],item))
            self.assertFalse(notification_in_input([{'type':'text','text':'引用 '+message}],item))
        self.assertFalse(notification_in_input([{'type':'text','text':'APM交接〔E:555555555555〕'}],item))

    def test_path_and_machine_values_stay_in_structured_references(self):
        reader=Reader(catalog={})
        code='f'*40;path='X:/example/long-version/verification.json'
        text=reader.text('已采用'+code+'，原件'+path)
        self.assertNotIn(code,text);self.assertNotIn(path,text)
        self.assertIn('ffffffff',text);self.assertIn('verification.json',text)
        self.assertEqual({v['value'] for v in reader.references.values()},{code,path})

    def test_real_thread_titles_remain_provenance_instead_of_responsibility(self):
        item=json.loads((Path(__file__).parent/'fixtures/readable-handoff-title.json').read_text(encoding='utf-8'))
        original=deepcopy(item)
        catalog={row['value']:{'id':row['value'],'url':'codex://threads/'+row['value'],'title':row['label']} for row in item['readable']['references'].values() if row['kind']=='S'}
        change={**item['stage'],**item['current']}
        view=stage_view(item,change,catalog)
        responsibility=next(line for line in view['text'].splitlines() if line.startswith('负责：'))
        self.assertEqual(responsibility,'负责：执行窗口〔S:471bfe371dc8〕；接收：执行窗口〔S:e3e17f36e886〕')
        for row in catalog.values():self.assertNotIn(row['title'],view['text'])
        self.assertIn('当前：已交付',view['text'])
        self.assertEqual(view['metadata']['recipient'],item['recipient'])
        self.assertEqual(view['references']['S:471bfe371dc8']['source_title'],catalog[item['stage']['owner']]['title'])
        self.assertEqual(item,original)
        from apm.sessions import links
        link=links([('负责人',item['stage']['owner'])],catalog)[0]
        self.assertEqual(link['id'],item['stage']['owner'])
        self.assertEqual(link['readable_name'],'执行窗口〔S:471bfe371dc8〕')
        self.assertEqual(link['title'],catalog[link['id']]['title'])
        self.assertEqual(Reader(catalog=catalog).person('Root '+item['recipient']),'Root〔S:e3e17f36e886〕')
