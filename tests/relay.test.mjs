import test from 'node:test';
import assert from 'node:assert/strict';
import { once } from 'node:events';
import tls from 'node:tls';
import { readFileSync } from 'node:fs';
import { randomBytes, createHmac, createHash } from 'node:crypto';
import { createRelay } from '../relay/relay.mjs';
import { execFile } from 'node:child_process';
import { promisify } from 'node:util';
import { delimiter } from 'node:path';
import { listenOnce, magicPacket } from '../relay/wake-bridge.mjs';

const cert = readFileSync('.work/test.crt');
const key = readFileSync('.work/test.key');

test('resume through TLS with both application channels', {timeout: 30000}, async t => {
  const access=randomBytes(32);
  const server=createRelay({cert,key},access);
  const data=[], sockets=[];
  server.on('secureConnection',socket=>{
    sockets.push(socket);
    socket.on('data', chunk=>data.push(chunk));
  });
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  const port=String(server.address().port);
  const host=execFile('tests/bin/Release/net10.0-windows/Tests.exe',['relay-resume',port],
    {env:{...process.env,MR_TEST_ACCESS:access.toString('hex')},timeout:22000});
  t.after(()=>{
    if(host.exitCode===null)host.kill();
    for(const s of sockets)s.destroy();
    server.close();
  });
  let output='';
  host.stdout.on('data',chunk=>{output+=chunk;});
  const done=once(host,'exit');
  const step=await Promise.race([once(host.stdout,'data'),done]);
  assert.match(String(step[0]),/Registered/);
  const cp=['.work/probe',process.env.MR_ANDROID_JAR].join(delimiter);
  const phone=await promisify(execFile)('java',['-cp',cp,'cn.myremote.RecoveryProbe','relay',port],{timeout:18000});
  assert.match(phone.stdout,/PASS/);
  assert.equal((await done)[0],0);
  assert.match(output,/PASS/);
  const wire=Buffer.concat(data);
  const ticket=Buffer.from(Array.from({length:32},(_,i)=>i));
  const room=createHash('sha256').update(ticket).digest('hex').slice(0,32).toUpperCase();
  assert.ok(wire.includes('H '+room+'\n') && wire.includes('P '+room+'\n'));
  assert.ok(wire.includes('MR02'));
  for(const value of [ticket,access,Buffer.from('春天 🌱 ABC-900'),Buffer.from('ktSGb9TzjhW9gs7B1S6jqUXSseeknsAB4AoI/jsBwcA=','base64')])
    assert.equal(wire.includes(value),false,'Secret marker visible to relay');
});

test('TLS rendezvous and wake authorization', {timeout: 12000}, async t => {
  const access=randomBytes(32);
  assert.throws(()=>createRelay({cert,key}));
  const server = createRelay({ cert, key },access);
  server.listen(0, '127.0.0.1');
  await once(server,'listening');
  const opts = {host:'127.0.0.1', port:server.address().port, servername:'localhost',ca:cert};
  const sockets = [];
  t.after(() => { for (const s of sockets) s.destroy(); server.close(); });
  const jvm = await promisify(execFile)('java',['-cp','.work/probe','cn.myremote.Probe','invalidtls',String(opts.port)]);
  assert.match(jvm.stdout,/PASS/);
  const pc = await promisify(execFile)('tests/bin/Release/net10.0-windows/Tests.exe',['invalidtls',String(opts.port)]);
  assert.match(pc.stdout,/PASS/);
  t.diagnostic(jvm.stdout.trim());
  t.diagnostic(pc.stdout.trim());
  async function peer(header) {
    const s = tls.connect(opts);
    sockets.push(s);
    await once(s,'secureConnect');
    s.write(header+'\n');
    return s;
  }
  const untrusted = tls.connect({...opts,ca:[]});
  sockets.push(untrusted);
  await assert.rejects(once(untrusted,'secureConnect'));
  const wrongName = tls.connect({...opts,servername:'incorrect.invalid'});
  sockets.push(wrongName);
  await assert.rejects(once(wrongName,'secureConnect'),{code:'ERR_TLS_CERT_ALTNAME_INVALID'});

  const rejected=await peer('H FFFFFFFF01');
  await once(rejected,'data');
  rejected.write(Buffer.alloc(32));
  assert.deepEqual((await once(rejected,'data'))[0],Buffer.of(0));
  const unknown=await peer('P FFFFFFFF01');
  assert.deepEqual((await once(unknown,'data'))[0],Buffer.of(0));

  const host = await peer('H 0123ABCDEF');
  const nonce = (await once(host,'data'))[0];
  const registration = createHmac('sha256',access).update('MR-host/0123ABCDEF').update(nonce).digest();
  host.write(registration.subarray(0,9));
  host.write(registration.subarray(9));
  assert.deepEqual((await once(host,'data'))[0], Buffer.of(2));
  const accepted = once(host,'data');
  const phone = await peer('P 0123ABCDEF');
  assert.deepEqual((await once(phone,'data'))[0], Buffer.of(1));
  assert.deepEqual((await accepted)[0], Buffer.of(1));
  phone.write('phone-to-host');
  assert.equal((await once(host,'data'))[0].toString(),'phone-to-host');
  host.write('host-to-phone');
  assert.equal((await once(phone,'data'))[0].toString(),'host-to-phone');
  const third=await peer('P 0123ABCDEF');
  assert.deepEqual((await once(third,'data'))[0],Buffer.of(0));
  const reuse=await peer('H 0123ABCDEF');
  assert.notDeepEqual((await once(reuse,'data'))[0],nonce);
  reuse.write(registration);
  assert.deepEqual((await once(reuse,'data'))[0],Buffer.of(0));

  const secret=randomBytes(32);
  const id=createHash('sha256').update(secret).digest('hex').slice(0,32).toUpperCase();
  let count=0;
  async function challenge(){
    const bridge=listenOnce(opts,access,secret,async()=>{count++;});
    sockets.push(bridge);
    await once(bridge,'registered');
    const client=await peer('P '+id);
    const reader=client[Symbol.asyncIterator]();
    let data=Buffer.alloc(0);
    while(data.length<33) data=Buffer.concat([data,(await reader.next()).value]);
    assert.equal(data[0],1);
    return {client,reader,nonce:data.subarray(1)};
  }
  const valid=await challenge();
  const proof=i=>createHmac('sha256',secret).update(Buffer.of(i)).update(valid.nonce).digest();
  valid.client.write(proof(1));
  assert.deepEqual((await valid.reader.next()).value,proof(2));
  assert.equal(count,1);
  const replay=await challenge();
  replay.client.write(proof(1));
  assert.equal((await replay.reader.next()).done,true);
  assert.equal(count,1);
  assert.deepEqual(magicPacket('01:23:45:67:89:ab'),Buffer.from('ff'.repeat(6)+'0123456789ab'.repeat(16),'hex'));
  assert.throws(()=>magicPacket('invalid'));
});
