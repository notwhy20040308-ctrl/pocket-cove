import React,{useState} from 'react';
import './panorama.css';
import {api} from './api';

export type SessionLink={id:string;title:string;url:string;roles:string[];readable_name?:string};
export function ThreadLinks({sessions=[]}:{sessions?:SessionLink[]}){
 const [message,setMessage]=useState('');
 async function open(event:React.MouseEvent,id:string){event.preventDefault();try{await api('/api/session/open',{thread_id:id});setMessage('已向 Codex 发送打开请求');}catch(e){setMessage(String(e));}}
 return <section className="thread-links" aria-label="关联 Agent 会话"><h4>Agent 会话</h4>{sessions.length?sessions.map(s=><a key={s.id} href={s.url} onClick={e=>open(e,s.id)} title={s.id}><span>{s.roles.join(' · ')}</span><b>{s.readable_name||s.roles.join(' / ')+'窗口'}</b><small>在 Codex 中打开 ↗</small></a>):<p className="muted">会话待关联，可先使用接续摘要。</p>}{message&&<p role="status">{message}</p>}</section>;
}
