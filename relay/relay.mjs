// Node 20+ TLS rendezvous. The pairing codes and the stream keys never enter this service.
import tls from 'node:tls';
import { createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

export function createRelay(options, access) {
  if (!Buffer.isBuffer(access) || access.length !== 32) throw new Error('A 32-byte RELAY_KEY is required');
  const waiting = new Map();
  const server = tls.createServer({ ...options, minVersion: 'TLSv1.2', handshakeTimeout: 8000 }, socket => {
    socket.on('error', () => socket.destroy());
    socket.setNoDelay(true);
    socket.setTimeout(8000, () => socket.destroy());
    const deadline = setTimeout(() => socket.destroy(), 10000);
    socket.once('close', () => clearTimeout(deadline));
    let header = '';
    function join(chunk) {
      if (header.length + chunk.length > 35) return socket.destroy();
      header += chunk.toString('latin1');
      if (!header.includes('\n')) return;
      socket.removeListener('data', join);
      const match = /^([HP]) ([A-F0-9]{10}|[A-F0-9]{16}|[A-F0-9]{32})\n$/.exec(header);
      if (!match || header.length !== match[0].length) return socket.destroy();
      const [, role, id] = match;
      if (role === 'H') {
        const nonce = randomBytes(32);
        const expected = createHmac('sha256', access).update('MR-host/' + id).update(nonce).digest();
        let proof = Buffer.alloc(0);
        socket.on('data', function verify(part) {
          if (proof.length + part.length > 32) return socket.destroy();
          proof = Buffer.concat([proof, part]);
          if (proof.length < 32) return;
          socket.removeListener('data', verify);
          if (!timingSafeEqual(proof, expected) || waiting.has(id) || waiting.size >= 128)
            return socket.end(Buffer.of(0));
          clearTimeout(deadline);
          waiting.set(id, { socket, rejectEarly });
          socket.setTimeout(125000);
          socket.once('close', () => { if (waiting.get(id)?.socket === socket) waiting.delete(id); });
          socket.once('data', rejectEarly);
          socket.write(Buffer.of(2));
        });
        socket.write(nonce);
        return;
      }
      clearTimeout(deadline);
      const pending = waiting.get(id);
      if (!pending || pending.socket.destroyed) return socket.end(Buffer.of(0));
      const host = pending.socket;
      waiting.delete(id);
      host.removeListener('data', pending.rejectEarly);
      socket.once('close', () => host.end());
      host.once('close', () => socket.end());
      // The first personal connection requires local confirmation on Windows.
      host.setTimeout(id.length===16 ? 70000 : 20000);
      socket.setTimeout(id.length===16 ? 70000 : 20000);
      host.write(Buffer.of(1));
      socket.write(Buffer.of(1));
      host.pipe(socket).pipe(host);
    }
    function rejectEarly() { socket.destroy(); }
    socket.on('data', join);
  });
  server.maxConnections = 256;
  return server;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const { TLS_CERT, TLS_KEY, PORT = '443', BIND = '0.0.0.0' } = process.env;
  if (!TLS_CERT || !TLS_KEY) throw new Error('Set TLS_CERT and TLS_KEY to PEM file paths');
  if (!/^[a-f0-9]{64}$/i.test(process.env.RELAY_KEY || '')) throw new Error('Set a 64-digit hex RELAY_KEY');
  const server = createRelay({ cert: readFileSync(TLS_CERT), key: readFileSync(TLS_KEY) },
    Buffer.from(process.env.RELAY_KEY, 'hex'));
  server.listen(Number(PORT), BIND, () => console.log('My Remote TLS relay ready on port', server.address().port));
}
