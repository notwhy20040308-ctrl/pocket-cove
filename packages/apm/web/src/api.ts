export async function api(route:string, body?:unknown) {
 const response=await fetch(route,{method:body===undefined?'GET':'POST',headers:body===undefined?{}:{'Content-Type':'application/json'},body:body===undefined?undefined:JSON.stringify(body)});
 let value;
 try {value=await response.json();}
 catch {throw Error(`工作台响应异常（HTTP ${response.status}），请刷新状态后重试。`);}
 if(!response.ok) {
  if(response.status===401)throw Error('本机会话已过期，请通过 OPEN.cmd 打开工作台后重试。');
  throw Error(value?.detail||value?.error||`工作台请求失败（HTTP ${response.status}），请刷新状态后重试。`);
 }
 return value;
}
