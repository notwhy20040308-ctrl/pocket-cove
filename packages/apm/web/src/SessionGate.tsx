import React, {useState} from 'react';

export function SessionGate(){
 const [copied,setCopied]=useState(false);
 const launcher='OPEN.cmd';
 async function copy(){try{await navigator.clipboard.writeText(launcher);setCopied(true);}catch{setCopied(false);}}
 return <main className="session-gate"><section>
  <div className="eyebrow">本机项目工作台</div>
  <h1>请通过本机入口建立连接</h1>
  <p>当前浏览器需要建立本机会话。双击下面的启动文件，它会打开已连接的工作台。</p>
  <label htmlFor="launcher-path">本机启动文件</label>
  <input id="launcher-path" aria-label="本机启动文件" readOnly value={launcher} onFocus={e=>e.target.select()}/>
  <div className="session-gate-actions"><button className="primary" onClick={copy}>{copied?'已复制路径':'复制启动文件路径'}</button><button onClick={()=>location.reload()}>重新检查连接</button></div>
  <p className="muted">可将路径粘贴到资源管理器地址栏后按回车。连接成功后，当前浏览器可通过本机网址返回工作台。</p>
  <small role="status">{copied?'路径已复制，可直接粘贴到资源管理器。':'原有项目和进度保存在本机账本中。'}</small>
 </section></main>;
}
