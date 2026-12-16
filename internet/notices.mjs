// Assemble third-party license files locally from Cargo's locked source tree.
import {mkdirSync,readFileSync,readdirSync,statSync,writeFileSync} from 'node:fs';
import {dirname,join} from 'node:path';
const meta=JSON.parse(readFileSync(process.argv[2],'utf8').replace(/^\uFEFF/,''));
const items=meta.packages.filter(p=>p.source).sort((a,b)=>a.name.localeCompare(b.name));
const texts=new Map();
const rows=[`My Remote ${meta.packages.find(p=>p.name==='mrnet' && !p.source).version}  •  Internet transport dependencies`,
  'This inventory also covers build tools and platform-specific dependencies in Cargo.lock.',
  'Each entry lists its declared license and upstream source. Included license files follow.', ''];
for (const p of items) {
  const dir=dirname(p.manifest_path), name=p.name+' '+p.version;
  rows.push(name+'  |  '+(p.license || p.license_file || 'see upstream')+'  |  '+
    (p.repository||'https://crates.io/crates/'+p.name+'/'+p.version));
  for(const file of readdirSync(dir).filter(f=>/^(licen[cs]e|notice|copyright|copying)/i.test(f)).sort()) {
    const path=join(dir,file);
    if(!statSync(path).isFile())continue;
    let text=readFileSync(path,'utf8').replaceAll('\r\n','\n').trim();
    if(!text || text.includes('\0'))continue;
    if(!texts.has(text))texts.set(text,[]);
    texts.get(text).push(name+' ('+file+')');
  }
}
for(const [text,packages] of texts)rows.push('','='.repeat(76),...packages,'',text);
const out='dist/v'+meta.packages.find(p=>p.name==='mrnet'&&!p.source).version;
mkdirSync(out,{recursive:true});
writeFileSync(join(out,'ThirdPartyNotices.txt'),rows.join('\n')+'\n');
