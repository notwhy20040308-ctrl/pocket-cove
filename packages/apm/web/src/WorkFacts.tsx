import React from 'react';
type Row=Record<string,any>;
const actions:Record<string,string>={create:'已登记',start:'已领取',progress:'进展已回传',wait:'已登记等待',report_failure:'已登记受阻',handoff:'已交接',submit:'已提交候选',record_acceptance:'验收已回传',complete:'已交付',pause:'已暂停',resume:'已恢复',record_release:'采用回执已登记',observe:'工具动作',register_session:'执行会话已登记',assign:'责任已更新',map_criteria:'验收条件已更新',rework:'已退回返工',authorize_resume:'恢复依据已登记',inbox_ack:'回传已接收'};
const layers:Record<string,string>={tool_before_process:'工具启动前拦截',apm_business:'APM业务拒绝',execution:'实际执行失败'};
export const stamp=(v:string)=>new Date(v).toLocaleString('zh-CN',{hour12:false});
export function workLabel(t:Row,fallback:string){
 return t.readable?.state||(t.state==='active'&&t.execution_status?(t.execution_status.kind==='wait'?'执行等待':'执行受阻'):fallback);
}
export function WorkFacts({task:t}:{task:Row}){
 const e=t.execution_status,a=t.last_action,r=t.readable;
 const next=t.next_owner||(t.state==='waiting'?t.receiver:a?.kind==='handoff'?t.receiver:t.owner);
 const detail=a?.summary!==a?.kind&&a?.summary!==t.last_progress_summary&&a?.summary!==t.next_action?a?.summary:'';
 return <div className="work-facts">
  {t.state==='ready'&&<p><b>领取情况</b>等待领取</p>}
  {t.state==='active'&&<p><b>领取情况</b>{t.active_run_id?'已领取':'等待领取'}{t.current_executor?.session&&t.current_executor.session!==t.owner&&` · 执行会话 ${r?.executor||t.current_executor.session}`}</p>}
  {e&&t.state==='active'&&<p className="attention-reasons"><b>{workLabel(t,'')}{e.failure_layer&&` · ${layers[e.failure_layer]||e.failure_layer}`}</b>{r?.execution?.summary||e.summary}<br/>等待 {r?.execution?.waiting_on||e.waiting_on} · 下一责任者 {r?.execution?.next_owner||e.next_owner}</p>}
  {r?.continuation&&<p><b>接续安排</b>{r.continuation}</p>}
  {next&&next!==t.owner&&t.state!=='waiting'&&<p><b>下一责任者</b>{r?.next_owner||next}</p>}
  {t.continuation_review&&<p className="attention-reasons"><b>按当前采用核对接续</b>
    项目已采用 {t.continuation_review.adopted_version} · {t.continuation_review.adopted_commit.slice(0,12)}
    <br/>原记录引用 {t.continuation_review.recorded_versions.join('、')}，请核对剩余工作与责任。
  </p>}
  {a&&<p><b>最近动作</b>{a.kind==='observe'?(a.execution_fact?'工具结果回传':'工具观察'):actions[a.kind]||a.kind} · {stamp(a.at)}{detail&&<span>{(r?.last_action_summary||detail).slice(0,180)}</span>}</p>}
 </div>;
}
export function ReleaseFacts({project:p}:{project:Row}){
 return <div className="release-facts">{[['source_adoption','源码采用回执'],['runtime_release','部署回执'],['runtime_observation','运行采样']].map(([key,label])=>p[key]&&<p key={key}><b>{label}</b>v{p[key].version} · {String(p[key].commit||'').slice(0,8)}<br/><small>{stamp(p[key].verified_at||p[key].at)} · {String(p[key].adoption?.path||p[key].deployment?.path||p[key].source_ref||'').split(/[\\/]/).pop()}</small></p>)}<details><summary>采用原件与机器关联</summary><pre>{JSON.stringify({source_adoption:p.source_adoption,runtime_release:p.runtime_release,runtime_observation:p.runtime_observation},null,2)}</pre></details>{p.formal_version&&<p><b>历史登记</b>v{p.formal_version} · 版本依据时间 {p.formal_recorded_at?stamp(p.formal_recorded_at):'见原件'}</p>}</div>;
}
