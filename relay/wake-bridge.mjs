// Run on an always-on device in the target LAN. Destinations are local configuration only.
import { createHash, createHmac, randomBytes, timingSafeEqual } from 'node:crypto';
import tls from 'node:tls';
import dgram from 'node:dgram';
import { isIPv4 } from 'node:net';
import { pathToFileURL } from 'node:url';

export function magicPacket(mac) {
  const digits = mac.replace(/[:-]/g, '');
  if (!/^[a-f0-9]{12}$/i.test(digits)) throw new Error('Invalid WAKE_MAC');
  return Buffer.concat([Buffer.alloc(6, 255), Buffer.from(digits.repeat(16), 'hex')]);
}

export function listenOnce(options, access, key, deliver) {
  const room = createHash('sha256').update(key).digest('hex').slice(0, 32).toUpperCase();
  const socket = tls.connect({ ...options, minVersion: 'TLSv1.2' }, () => {
    socket.write('H ' + room + '\n');
  });
  const challenge = randomBytes(32);
  const proof = tag => createHmac('sha256', key).update(Buffer.of(tag)).update(challenge).digest();
  socket.setTimeout(115000, () => socket.destroy());
  let phase = 0;
  socket.on('readable', function read() {
    if (phase === 0) {
      const nonce = socket.read(32);
      if (!nonce) return;
      phase++;
      socket.write(createHmac('sha256', access).update('MR-host/' + room).update(nonce).digest());
    }
    if (phase === 1) {
      const ack = socket.read(1);
      if (!ack) return;
      if (ack[0] !== 2) return socket.destroy();
      phase++;
      socket.emit('registered');
    }
    if (phase === 2) {
      const ack = socket.read(1);
      if (!ack) return;
      if (ack[0] !== 1) return socket.destroy();
      phase++;
      socket.setTimeout(6000);
      socket.write(challenge);
    }
    const reply = socket.read(32);
    if (!reply) return;
    socket.removeListener('readable', read);
    if (reply.length !== 32 || !timingSafeEqual(reply, proof(1))) return socket.destroy();
    deliver().then(() => socket.end(proof(2)), () => socket.destroy());
  });
  return socket;
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const { HOST, PORT = '443', WAKE_KEY = '', WAKE_MAC = '', BROADCAST = '', RELAY_KEY = '' } = process.env;
  if (!/^[a-f0-9]{64}$/i.test(RELAY_KEY) || WAKE_KEY.toLowerCase() === RELAY_KEY.toLowerCase())
    throw new Error('Set a separate 64-digit hex RELAY_KEY');
  if (!HOST || !isIPv4(BROADCAST) || !/^[a-f0-9]{64}$/i.test(WAKE_KEY))
    throw new Error('Set HOST, BROADCAST, WAKE_MAC and WAKE_KEY');
  const packet = magicPacket(WAKE_MAC);
  const deliver = () => new Promise((resolve, reject) => {
    const socket = dgram.createSocket('udp4');
    socket.on('error', reject);
    socket.bind(() => {
      socket.setBroadcast(true);
      socket.send(packet, 9, BROADCAST, error => {
        socket.close();
        if (error) reject(error); else resolve();
      });
    });
  });
  function connect() {
    const channel = listenOnce({host: HOST, port: Number(PORT), servername: HOST},
      Buffer.from(RELAY_KEY, 'hex'), Buffer.from(WAKE_KEY, 'hex'), deliver);
    channel.on('error', e => console.error('Bridge connection failed:', e.code));
    channel.once('close', () => setTimeout(connect, 2000));
  }
  connect();
}
