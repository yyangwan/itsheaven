import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import './style.css';

const gates = ['内容审核队列', '隐私删除任务', '机构资质复核', '支付与对账异常'];
function App() {
  return <main><header><strong>宠它一生 · 运营后台</strong><span>高权限操作默认关闭</span></header><section><p className="eyebrow">平台治理</p><h1>先建立审计边界，再开放运营动作</h1><p>该应用将在各领域能力接入后提供审核、客服临时授权和双人复核。当前不展示虚构业务数字。</p><div className="list">{gates.map(item => <article key={item}><b>{item}</b><span>待对应领域实现</span><button disabled>尚未开放</button></article>)}</div></section></main>;
}
createRoot(document.getElementById('root')!).render(<StrictMode><App /></StrictMode>);

