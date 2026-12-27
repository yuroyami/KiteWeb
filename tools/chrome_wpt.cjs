// What Chrome says to the tests that our results list, to tell our faults from those of a test. It needs Playwright:
// RES=wpt/results node tools/chrome_wpt.cjs <checkout of wpt> <folder for the answers> <folders of the tests...>
const http=require('http'),fs=require('fs'),path=require('path');const {chromium}=require('playwright');
const [root,out,...folders]=process.argv.slice(2);
const types={html:'text/html',htm:'text/html',xhtml:'application/xhtml+xml',xht:'application/xhtml+xml',js:'text/javascript',css:'text/css',svg:'image/svg+xml',png:'image/png',gif:'image/gif',jpg:'image/jpeg',json:'application/json',xml:'text/xml',woff:'font/woff',woff2:'font/woff2',ttf:'font/ttf',otf:'font/otf',webm:'video/webm',mp4:'video/mp4'};
const report="setup({output:false});add_completion_callback((tests,status)=>{window.__done={status:status.status,tests:tests.map(t=>[t.name.replace(/[\\n\\r]/g,' '),t.status])}});";
function wrapper(f,p){const meta=fs.readFileSync(f,'utf8').split('\n').filter(l=>l.startsWith('// META:')).map(l=>l.slice(8).trim());return '<!DOCTYPE html><meta charset=utf-8><script src=/resources/testharness.js></script><script src=/resources/testharnessreport.js></script>'+meta.filter(m=>m.startsWith('script=')).map(m=>`<script src="${m.slice(7)}"></script>`).join('')+`<div id=log></div><script src="/${p}"></script>`}
const server=http.createServer((q,r)=>{let p=decodeURIComponent(q.url.split('?')[0]).slice(1);const f=path.join(root,p);
 if(p==='resources/testharnessreport.js'){r.writeHead(200,{'content-type':'text/javascript'});return r.end(report)}
 if(fs.existsSync(f)&&fs.statSync(f).isFile()){r.writeHead(200,{'content-type':(types[p.split('.').pop()]||'application/octet-stream')});return r.end(fs.readFileSync(f))}
 for(const k of['.any','.window'])if(p.endsWith(k+'.html')){const j=path.join(root,p.slice(0,-5)+'.js');if(fs.existsSync(j)){r.writeHead(200,{'content-type':'text/html'});return r.end(wrapper(j,p.slice(0,-5)+'.js'))}}
 r.writeHead(404);r.end()});
server.listen(8000,async()=>{
 const b=await chromium.launch({args:['--no-proxy-server','--host-resolver-rules=MAP * 127.0.0.1']});
 for(const folder of folders){
  // the files that our own run lists
  const list=fs.readFileSync(path.join(process.env.RES,folder.replaceAll('/','-')+'.txt'),'utf8').split('\n').filter(l=>/^\S/.test(l)&&l[0]!=='#').map(l=>l.split(' ')[0]);
  const res={};let i=0;
  await Promise.all(Array.from({length:8},async()=>{const c=await b.newContext({viewport:{width:800,height:600}});while(i<list.length){const f=list[i++];const p=await c.newPage();try{await p.goto('http://web-platform.test:8000/'+f,{waitUntil:'commit',timeout:8000});await p.waitForFunction('window.__done',null,{timeout:12000,polling:50});res[f]=await p.evaluate('window.__done')}catch(e){res[f]=null}await p.close()}}));
  fs.writeFileSync(path.join(out,folder.replaceAll('/','-')+'.json'),JSON.stringify(res));console.log(folder,list.length,Object.values(res).filter(x=>!x).length+' without result');
 }
 await b.close();server.close();process.exit(0)});
