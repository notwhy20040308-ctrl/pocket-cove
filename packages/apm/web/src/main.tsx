import React, {useEffect,useLayoutEffect, useMemo, useState, useRef} from 'react';
import {createRoot} from 'react-dom/client';
import {ReactFlow, Background, Controls, Handle, Position, MarkerType, type Node, type Edge, type NodeProps} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import './style.css';
import {HistoryPanel} from './HistoryPanel';
import {OverviewPanel} from './OverviewPanel';
import {SessionGate} from './SessionGate';
import {api} from './api';
import {WorkFacts,workLabel} from './WorkFacts';
import {ThreadLinks,type SessionLink} from './ThreadLinks';

type Criterion={id:string;expected:string;required?:boolean};
type Evidence={status:string;path:string;sha256:string;candidate_sha256:string;candidate_round:number;criteria_revision:number;verifier:string};
type Change={readable?:Record<string,any>;last_action?:Record<string,any>;execution_status?:Record<string,any>;last_progress_at?:string;sync_registered?:boolean;sessions?:SessionLink[];id:string;project:string;title:string;state:string;revision:number;owner?:string;next_action:string;source_ref:string;write_root:string;mode?:string;review_at:string;resume_condition?:string;resume_state?:string;active_run_id?:string;last_progress_summary?:string;waiting_on?:string;receiver?:string;generation:number;resume_authorizations?:{ref:string;pause_generation:number}[];criteria?:Criterion[];candidate_round?:number;criteria_revision?:number;submitted_candidate?:{run_id:string;artifact:{path:string;sha256:string}};candidate_history?:unknown[];acceptance?:Record<string,Evidence>};
type Run={id:string;change_id:string;provider:string;instance:string;session:string;workspace:string;state:string};
type Snapshot={project_root:string;project_scopes?:{project:string;write_root:string;evidence_root:string}[];changes:Change[];runs:Run[];cursor:number;workflow:Record<string,string>;observations_needing_correlation:unknown[];coverage:{included:number;description:string}};
type Event={readable?:{summary:string};sequence:number;kind:string;created_at:string;payload:{request:Record<string,any>;result:Record<string,any>}};
function eventSummary(event:Event){
 if(event.readable)return event.readable.summary;
 const request=event.payload.request,result=event.payload.result;
 if(event.kind==='handoff')return request.handoff?.result||result.change?.handoff?.result||'阶段成果已保存';
 if(event.kind==='record_release'&&result.release)return `已采用 ${result.release.version} / ${String(result.release.commit||'').slice(0,12)}`;
 return result.observation?.tool_fact?.summary||request.summary||request.next_action||request.reason||request.source_ref||request.change?.title||'运行事实已保存';
}
const steps=['ready','active','waiting','done'];
const stateRank:Record<string,number>={failed:0,active:1,waiting:2,ready:3,paused:4,done:5,cancelled:6};
const labels:Record<string,string>={create:'接纳目标',start:'领取工作',wait:'登记等待',report_failure:'登记受阻',progress:'更新进展',submit:'提交待验',rework:'退回返工',assign:'分配责任',record_acceptance:'登记验收',complete:'确认交付',pause:'暂停',resume:'恢复',authorize_resume:'登记恢复依据',observe:'工具事实',handoff:'阶段交接',record_release:'发布回读',correlate_observation:'关联恢复',unresolved_observation:'等待关联',session_observation:'会话观察'};
const browserSession=sessionStorage.getItem('apm_work_session')||crypto.randomUUID();sessionStorage.setItem('apm_work_session',browserSession);
function StageNode({data}:NodeProps){return <><Handle type="target" position={Position.Left} id="in"/><Handle type="source" position={Position.Right} id="out"/><Handle type="source" position={Position.Bottom} id="return-out"/><Handle type="target" position={Position.Bottom} id="return-in"/>{data.label as React.ReactNode}</>;}
const nodeTypes={stage:StageNode};
function ToolObservation({sequence}:{sequence:number}){const [source,setSource]=useState<any>(null),[error,setError]=useState('');return <details className="tool-observation" onToggle={async e=>{if(e.currentTarget.open&&!source){try{setSource(await api('/api/observation/'+sequence));}catch(e){setError(String(e));}}}}><summary>原件与执行归属</summary>{error&&<p role="alert">{error}</p>}{source?<><p>{source.executor?.session} · {source.executor?.workspace}</p><pre>{source.preview}</pre><small>{source.preview_truncated?'原件预览前4096字节；全文位置：':'原件位置：'}{source.path}<br/>SHA256 {source.sha256}</small></>:<p>正在读取原件…</p>}</details>;}
function App(){
 const latestSnapshot=useRef<Snapshot|null>(null);
 const taskHeading=useRef<HTMLDivElement|null>(null),overviewReturn=useRef<{top:number;project:string;focus:HTMLElement|null}|null>(null);
 const [mode,setMode]=useState(new URLSearchParams(location.search).get('view')||'overview');
 function changeMode(next:string,project?:string,task?:string,entity?:string){if(mode==='overview'&&next!=='overview')overviewReturn.current={top:window.scrollY,project:new URLSearchParams(location.search).get('project')||'',focus:document.activeElement instanceof HTMLElement?document.activeElement:null};if(next==='overview'&&project===undefined&&overviewReturn.current)project=overviewReturn.current.project;setMode(next);const q=new URLSearchParams(location.search);q.set('view',next);if(entity)q.set('entity',entity);else q.delete('entity');if(task)q.set('task',task);else q.delete('task');if(project!==undefined){if(project)q.set('project',project);else q.delete('project');}history.replaceState(null,'',location.pathname+'?'+q.toString());}
 const [data,setData]=useState<Snapshot|null>(null),[selected,setSelected]=useState(new URLSearchParams(location.search).get('task')||''),[events,setEvents]=useState<Event[]>([]),[error,setError]=useState(''),[message,setMessage]=useState(''),[query,setQuery]=useState(''),[view,setView]=useState('all'),[connected,setConnected]=useState(false),[busy,setBusy]=useState(false),[action,setAction]=useState(''),[form,setForm]=useState<Record<string,string>>({}),[pending,setPending]=useState<Record<string,unknown>|null>(null);
 const [eventsLoading,setEventsLoading]=useState(false);
 useLayoutEffect(()=>{if(mode==='work'){taskHeading.current?.focus({preventScroll:true});taskHeading.current?.scrollIntoView({block:'start'});}else if(mode==='overview'&&overviewReturn.current){const saved=overviewReturn.current;const frame=requestAnimationFrame(()=>{if(saved.focus?.isConnected)saved.focus.focus({preventScroll:true});window.scrollTo(0,saved.top);});return()=>cancelAnimationFrame(frame);}},[mode,selected,!!data]);
 async function refresh(){const s:Snapshot=await api('/api/overview');if(latestSnapshot.current&&s.cursor<latestSnapshot.current.cursor)return latestSnapshot.current;latestSnapshot.current=s;setData(s);setSelected(old=>s.changes.some(c=>c.id===old)?old:s.changes.find(c=>c.state==='active')?.id||s.changes.find(c=>c.state==='waiting')?.id||s.changes.find(c=>c.mode==='real_feature')?.id||s.changes[0]?.id||'');return latestSnapshot.current;}
 useEffect(()=>{
  if(mode!=='work'||!data||!data.changes.some(c=>c.id===selected))return;
  let active=true;const cursor=data.cursor;setEventsLoading(true);
  api('/api/events?task='+encodeURIComponent(selected)+'&latest=true').then(page=>{
   if(active)setEvents(page.events.filter((event:Event)=>event.sequence<=cursor));
  }).catch(e=>{if(active)setError(String(e));}).finally(()=>{if(active)setEventsLoading(false);});
  return()=>{active=false;};
 },[selected,data?.cursor,mode]);
 useEffect(()=>{
  let stream:EventSource|undefined,cancelled=false,generation=0;
  async function init(){
   const attempt=++generation;
   try{
    const token=new URLSearchParams(location.hash.slice(1)).get('token');
    if(token){await api('/session',{token});if(cancelled||attempt!==generation)return;history.replaceState(null,'',location.pathname+location.search);}
    const snapshot=await refresh();if(cancelled||attempt!==generation)return;
    setError('');stream?.close();stream=new EventSource('/api/stream?after='+snapshot.cursor);
    stream.onopen=()=>setConnected(true);
    stream.addEventListener('changed',()=>{refresh().catch(e=>setError(String(e)));});
    stream.addEventListener('resync',()=>{stream?.close();setConnected(false);setError('状态库已恢复，请刷新工作台重新同步');});
    stream.onerror=()=>setConnected(false);
   }catch(e){if(!cancelled&&attempt===generation)setError(String(e));}
  }
  const onHash=()=>{if(new URLSearchParams(location.hash.slice(1)).has('token'))init();};
  window.addEventListener('hashchange',onHash);init();
  return()=>{cancelled=true;generation++;stream?.close();window.removeEventListener('hashchange',onHash);};
 },[]);
  const workProject=mode==='work'?(new URLSearchParams(location.search).get('project')||''):'';
  const projectChanges=data?.changes.filter(c=>!workProject||c.project.toLowerCase()===workProject.toLowerCase())||[];
  useLayoutEffect(()=>{
   if(mode!=='work'||!data||projectChanges.some(c=>c.id===selected))return;
   const next=projectChanges.find(c=>c.state==='active')||projectChanges.find(c=>c.state==='waiting')||projectChanges[0];
   setSelected(next?.id||'');
   const q=new URLSearchParams(location.search);if(next)q.set('task',next.id);else q.delete('task');
   history.replaceState(null,'',location.pathname+'?'+q.toString());
  },[mode,workProject,selected,data?.cursor]);
  const current=projectChanges.find(c=>c.id===selected);
 const run=data?.runs.find(r=>r.id===current?.active_run_id);
 const currentEvents=events.filter(e=>e.payload.request.change_id===selected||e.payload.request.change?.id===selected||e.payload.result.change?.id===selected||e.payload.result.run?.change_id===selected||e.payload.result.run_id&&data?.runs.find(r=>r.id===e.payload.result.run_id)?.change_id===selected);
 const currentState=current?.state;
 const currentStage=current&&workLabel(current,data?.workflow[current.state]||current.state);
 const graph=useMemo(()=>{
  const nodes:Node[]=steps.map((state,i)=>{
   const selected=currentState===state;
   const label=(selected&&currentStage)||(state==='waiting'?'验收与交付':data?.workflow[state]||state);
   return {id:state,type:'stage',position:{x:i*180,y:55},data:{label:<div><small>0{i+1}</small><strong>{label}</strong><span>{selected?'当前阶段':state==='waiting'?'固定候选 · 核验结果':state==='done'?'证据可回读':state==='active'?'负责人 · 下一步':'目标 · 原始依据'}</span></div>},className:selected?'stage selected':'stage'};
  });
  const edges:Edge[]=steps.slice(1).map((state,i)=>({id:'edge'+i,source:steps[i],target:state,sourceHandle:'out',targetHandle:'in',markerEnd:{type:MarkerType.ArrowClosed,color:'#657f6d'},animated:currentState===steps[i],style:{stroke:'#556c76',strokeWidth:2}}));
  edges.push({id:'rework',source:'waiting',target:'ready',sourceHandle:'return-out',targetHandle:'return-in',markerEnd:{type:MarkerType.ArrowClosed,color:'#bd8657'},label:'退回领取 · 保留旧候选',type:'smoothstep',style:{stroke:'#bd8657',strokeDasharray:'5 5'}});
  return {nodes,edges};
 },[currentState,currentStage,data?.workflow]);
  const visible=projectChanges.filter(c=>(view==='all'||view==='open'&&!['done','cancelled'].includes(c.state)||view==='waiting'&&c.state==='waiting'||view==='paused'&&c.state==='paused')&&(c.title+c.id+(c.owner||'')).toLowerCase().includes(query.toLowerCase())).sort((a,b)=>(stateRank[a.state]??4)-(stateRank[b.state]??4)||a.review_at.localeCompare(b.review_at));
  const counts={active:projectChanges.filter(c=>c.state==='active').length,waiting:projectChanges.filter(c=>c.state==='waiting').length,done:projectChanges.filter(c=>c.state==='done').length};
 function open(name:string){setAction(name);setForm({next:name==='resume'&&current?.resume_state==='waiting'?'':current?.next_action||'',source:name==='resume'?'':current?.source_ref||'',owner:current?.owner||'',criterion:current?.criteria?.[0]?.id||'',status:'pass'});setPending(null);setError('');setMessage('');}
 function field(name:string,label:string,required=true){return <label>{label}<input aria-label={label} required={required} value={form[name]||''} onChange={e=>{setPending(null);setForm({...form,[name]:e.target.value});}}/></label>;}
 async function submit(e:React.FormEvent){e.preventDefault();if(!current||!data)return;setBusy(true);setError('');try{let body:Record<string,any>=pending||{operation_id:'gui-'+crypto.randomUUID(),action,change_id:current.id,expected_revision:current.revision};if(!pending){if(['start','progress','submit'].includes(action)){if(action==='start')body.identity={provider:'apm-managed',instance:'gui-cli-1',session:browserSession,workspace:current.write_root};else{if(!run)throw Error('请先领取工作');body.identity={provider:run.provider,instance:run.instance,session:run.session,workspace:run.workspace};body.run_id=run.id;}}if(['progress','submit','rework','assign'].includes(action))body.next_action=form.next;if(['rework','record_acceptance','complete','pause','resume'].includes(action))body.source_ref=form.source;if(action==='progress')body.summary=form.summary;if(action==='assign')body.owner=form.owner;if(action==='submit'){Object.assign(body,{artifact:form.artifact,receiver:form.receiver,validation_ref:form.validation});if(current.sync_registered)body.handoff={result:form.result,validated_scope:form.validated,blockers:(form.blockers||'').split('；').map(x=>x.trim()).filter(Boolean),next_action:form.next,receiver:form.receiver};}if(action==='record_acceptance')Object.assign(body,{criterion_id:form.criterion,status:form.status,evidence_path:form.evidence,verifier:form.verifier});if(action==='pause')body.resume_condition=form.condition;if(action==='rework')body.initiator_session=browserSession;
 if(action==='resume'){
  Object.assign(body,{pause_generation:current.generation,source_kind:'human_record',evidence_ref:form.evidence,verified_by:form.verifier});
  if(form.resumeMode!=='stage'){
   body.claim=true;
   body.identity={provider:'apm-managed',instance:'gui-cli-1',session:browserSession,workspace:current.write_root};
   if(current.resume_state==='waiting')body.next_action=form.next;
  }
 }
 setPending(body);}await api('/api/command',body);await refresh();setMessage(action==='resume'&&body.claim?'已恢复并领取':'已记录 · '+(labels[action]||action));setAction('');setPending(null);}catch(e){setError(String(e));}finally{setBusy(false);}}
 async function create(e:React.FormEvent){e.preventDefault();setBusy(true);setError('');try{const id='feature-'+crypto.randomUUID().slice(0,8);const body=pending||{operation_id:'gui-'+crypto.randomUUID(),action:'create',change:{id,project:form.project||'AIProjectManager',title:form.title,owner:form.owner,next_action:form.next,source_ref:form.source,write_root:(data?.project_scopes?.find(x=>x.project===(form.project||'AIProjectManager')&&(!form.root||x.write_root===form.root))?.write_root)||data?.project_root,review_at:new Date(Date.now()+86400000).toISOString(),authorization:{status:'approved',ref:form.approval,scope:form.title},mode:'real_feature',criteria:[{id:'c1',expected:form.expected,required:true}]}};setPending(body);const r=await api('/api/command',body);await refresh();setSelected(r.change.id);setAction('');setPending(null);setMessage('目标已接纳');}catch(e){setError(String(e));}finally{setBusy(false);}}
 const actions=current?.mode==='real_feature'?(current.state==='ready'?['start','assign']:current.state==='active'?['progress','submit','pause','assign']:current.state==='waiting'?['record_acceptance','complete','rework','pause']:current.state==='paused'?['resume']:[]):[];
 if(error.includes('session_required'))return <SessionGate/>;
 if(!data)return <main className="session-gate"><section><div className="eyebrow">本机项目工作台</div><h1>正在连接项目账本…</h1>{error&&<p role="alert" className="error">{error}</p>}</section></main>;
 return <div className="shell"><aside className="sidebar"><div className="brand"><b>↗</b><span>项目推进<small>PROJECT WORKBENCH</small></span></div><div className="project"><span className="project-icon">A</span><div>本机项目工作台<small>目标、成果与接续</small></div></div><nav><button className={mode==='overview'?'nav-active':''} onClick={()=>changeMode('overview')}>◉<span>项目总览</span></button>{[['all','▦','全部事项'],['open','◷','开放事项'],['waiting','◇','等待与验收'],['paused','Ⅱ','已暂停']].map(([id,icon,label])=><button key={id} className={mode==='work'&&view===id?'nav-active':''} onClick={()=>{changeMode('work');setView(id);}}>{icon}<span>{label}</span></button>)}<button className={mode==='history'?'nav-active':''} onClick={()=>changeMode('history')}>◈<span>历史与全貌</span></button></nav><div className="sidebar-bottom"><span className={connected?'live':'offline'}>● {connected?'实时同步':'正在重连'}</span><p>GUI 与 AI CLI 共用同一账本</p></div></aside>
 <OverviewPanel active={mode==='overview'} pulse={data?.cursor||0} onWork={id=>{setSelected(id);setView('all');setAction('');setPending(null);changeMode('work',undefined,id);}} onHistory={(id,entity)=>changeMode('history',id,undefined,entity)}/>
 {mode==='overview'?null:mode==='history'?<HistoryPanel pulse={data?.cursor||0}/>:<main><header><div><div className="eyebrow">WORKSPACE / 本轮推进</div><h1>每一项工作，都有去向。</h1><p>从目标接纳到实际交付，沿阶段、责任和证据追踪。</p></div><button className="primary" onClick={()=>{setAction('create');setForm({});setPending(null);}}>＋ 接纳目标</button></header>
 <div className="metrics">{[[projectChanges.length,'已纳入事项'],[counts.active,'执行阶段'],[counts.waiting,'验收与交付'],[projectChanges.filter(c=>c.state==='paused').length,'已暂停'],[counts.done,'已交付']].map(([v,l])=><div key={l}><strong>{v}</strong><span>{l}</span></div>)}</div><div className="scope">{data?.coverage.description||'正在读取账本'}</div>
 {error&&<div role="alert" className="error">{error}{error.includes('session_required')&&<span> · 请通过本机启动入口打开工作台。</span>}</div>}{message&&<div role="status" className="success">{message}</div>}
 <section className="work-area"><div className="list-panel"><div className="section-title"><h2>{workProject?workProject+'事项':'全部事项'}</h2><span>{visible.length} 项</span></div><input className="search" aria-label="搜索事项" placeholder="搜索目标、负责人…" value={query} onChange={e=>setQuery(e.target.value)}/><div className="task-list">{visible.map(c=><button key={c.id} className={'task-card '+(c.id===selected?'chosen':'')} onClick={()=>{setSelected(c.id);changeMode('work',undefined,c.id);setAction('');setPending(null);}}><div><span className={'badge '+c.state}>{workLabel(c,data?.workflow[c.state]||c.state)}</span><small>{c.project}</small></div><h3>{c.title}</h3><p>{c.readable?.next_action||c.next_action}</p><footer><span>{c.readable?.owner||c.owner||'待安排'}</span><span>{c.readable?.reference}</span></footer></button>)}</div></div>
 <div className="detail-panel">{current?<><div className="detail-heading" ref={taskHeading} tabIndex={-1}><div><div className="eyebrow">{current.readable?.reference||'当前事项'}</div><h2>{current.title}</h2></div><div className="detail-heading-actions"><button onClick={()=>changeMode('overview')}>← 返回项目总览</button><span className={'badge '+current.state}>{workLabel(current,data?.workflow[current.state]||current.state)}</span></div></div>
 <div className="details"><div><label>当前负责人</label><strong>{current.readable?.owner||current.owner||'待安排'}</strong></div><div className="next"><label>下一步{current.readable?.next_owner&&current.readable.next_owner!==current.readable.owner&&` · ${current.readable.next_owner}`}</label><strong>{current.readable?.next_action||current.next_action}</strong></div></div>{current.last_progress_summary&&<div className="progress-note"><label>最近一次实质进展</label><p>{current.readable?.progress_summary||current.last_progress_summary}</p></div>}
 <WorkFacts task={current}/>{current.state==='paused'&&<div className="progress-note"><label>恢复条件</label><p>{current.readable?.resume_condition||current.readable?.next_action||current.resume_condition||current.next_action}</p></div>}<div className="actions">{actions.map(a=><button key={a} onClick={()=>open(a)}>{labels[a]||a}</button>)}</div>
 <div className="graph" aria-label="功能状态流转图"><ReactFlow nodeTypes={nodeTypes} key={selected} nodes={graph.nodes} edges={graph.edges} fitView nodesDraggable={false} nodesConnectable={false} minZoom={0.4} maxZoom={1.3}><Background gap={20} color="#e4e9e7"/><Controls showInteractive={false}/></ReactFlow></div>
 <section className="acceptance"><div className="section-title"><h3>验收与候选</h3><span>{current.criteria?.length||0} 条条件</span></div>{current.submitted_candidate?<div className="candidate"><b>候选 #{current.candidate_round||1}</b><details><summary>候选原件与校验</summary><code>{current.submitted_candidate.artifact.path}</code><small>SHA256 {current.submitted_candidate.artifact.sha256}</small></details></div>:<p className="muted">{current.mode==='real_feature'?'等待提交固定候选':'入口验证证据沿运行事件回读'}</p>}{current.criteria?.map(c=>{const e=current.acceptance?.[c.id];const valid=e&&e.candidate_sha256===current.submitted_candidate?.artifact.sha256&&e.candidate_round===current.candidate_round&&e.criteria_revision===(current.criteria_revision||1);return <div className="criterion" key={c.id}><span className={valid&&e.status==='pass'?'passed':'pending'}>{valid?(e.status==='pass'?'✓':'×'):'○'}</span><div><b>{c.expected}</b><small>{valid?`${current.readable?.acceptance?.[c.id]?.verifier||e.verifier} · ${e.status} · ${current.readable?.acceptance?.[c.id]?.filename||'验收原件'}`:'待核验当前候选'}</small></div></div>;})}{!!current.candidate_history?.length&&<p className="muted">已保留 {current.candidate_history.length} 个返工前候选，历史事件可追溯。</p>}</section>
 <ThreadLinks sessions={current.sessions}/><section className="history"><div className="section-title"><h3>实际流转</h3><span>{eventsLoading?'正在读取…':`${currentEvents.length} 条已读取 · 显示最近20条`}</span></div>{[...currentEvents].reverse().slice(0,20).map(e=><div className="event" key={e.sequence}><span className="event-dot"/><div><b>{labels[e.kind]||e.kind}</b><p>{eventSummary(e)}</p>{e.payload.result?.observation?.execution_fact&&<ToolObservation sequence={e.sequence}/>}</div><time>{new Date(e.created_at).toLocaleTimeString('zh-CN',{hour12:false})}<small>#{e.sequence}</small></time></div>)}</section><details className="source"><summary>原始依据与机器关联</summary><pre>{JSON.stringify({id:current.id,revision:current.revision,owner:current.owner,receiver:current.receiver,source_ref:current.source_ref,references:current.readable?.references,acceptance:current.acceptance},null,2)}</pre>{run&&<code>{run.id} · {run.session}</code>}</details></>:<div className="empty">接纳一个目标，开始追踪实际交付。</div>}</div></section>
 {!!data?.observations_needing_correlation.length&&<div className="error">{data.observations_needing_correlation.length} 条运行观察等待明确归属，请沿原件核对。</div>}
 </main>}{action&&<div className="modal-backdrop"><section className="modal"><div className="section-title"><h2>{action==='create'?'接纳目标':labels[action]||action}</h2><button onClick={()=>{setAction('');setPending(null);}}>关闭</button></div><form onSubmit={action==='create'?create:submit}>{action==='create'?<><label>项目<select aria-label="项目" value={(form.project||'AIProjectManager')+'|'+(form.root||data?.project_scopes?.[0]?.write_root||'')} onChange={e=>{const scope=data?.project_scopes?.find(x=>x.project+'|'+x.write_root===e.target.value);setPending(null);setForm({...form,project:scope?.project||'AIProjectManager',root:scope?.write_root||''});}}>{data?.project_scopes?.map(x=><option key={x.project+'|'+x.write_root} value={x.project+'|'+x.write_root}>{x.project} · {x.write_root}</option>)}</select></label>{field('title','目标与预期结果')}{field('owner','负责人')}{field('next','下一步')}{field('source','原始依据')}{field('approval','已核对的批准来源')}{field('expected','本次必选验收行为')}</>:<><p className="muted">{current?.title}</p>{['progress','submit','rework','assign'].includes(action)&&field('next','下一步')}{action==='progress'&&field('summary','本次实际进展')}{action==='assign'&&field('owner','负责人')}{action==='submit'&&<>{field('artifact','固定候选文件')}{field('receiver','验收接收人')}{field('validation','验收安排依据')}{current?.sync_registered&&<>{field('result','本次成果')}{field('validated','已验证范围')}{field('blockers','阻塞（留空表示无，多项用；分隔）',false)}</>}</>}{['rework','record_acceptance','complete','pause','resume'].includes(action)&&field('source','处理依据')}{action==='record_acceptance'&&<><label>验收条件<select aria-label="验收条件" value={form.criterion} onChange={e=>{setPending(null);setForm({...form,criterion:e.target.value});}}>{current?.criteria?.map(c=><option value={c.id} key={c.id}>{c.id} · {c.expected}</option>)}</select></label><label>验收结果<select aria-label="验收结果" value={form.status} onChange={e=>{setPending(null);setForm({...form,status:e.target.value});}}><option value="pass">通过</option><option value="fail">需返工</option></select></label>{field('evidence','验收证据文件')}{field('verifier','核验人')}</>}{action==='pause'&&field('condition','恢复条件')}{action==='resume'&&<>
 <label>恢复方式<select aria-label="恢复方式" value={form.resumeMode||'claim'} onChange={e=>{setPending(null);setForm({...form,resumeMode:e.target.value});}}>
  <option value="claim">恢复并领取</option>
  <option value="stage">恢复到暂停前阶段</option>
 </select></label>
 {form.resumeMode!=='stage'&&current?.resume_state==='waiting'&&field('next','已授权的下一步')}
 {field('evidence','人类恢复原件位置')}{field('verifier','原件核对人')}
 </>}{action==='start'&&<p>领取后建立本次工作会话与目标的关联。</p>}{action==='complete'&&<p>核对当前候选、全部必选条件及证据文件后，记录本次交付。</p>}</>}{error&&<div role="alert" className="error">{error}</div>}<button className="primary" disabled={busy}>{busy?'正在记录…':pending?'重试原操作':action==='resume'&&form.resumeMode!=='stage'?'恢复并领取':'确认记录'}</button></form></section></div>}</div>;
}
createRoot(document.getElementById('root')!).render(<App/>);
