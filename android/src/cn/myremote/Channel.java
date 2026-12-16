package cn.myremote;

import java.io.*;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;
import javax.net.ssl.*;

final class Channel implements Closeable {
    private static final SecureRandom RANDOM = new SecureRandom();
    static String code() { return String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100000000)); }
    private final Socket raw = new Socket();
    private Socket transport = raw;
    interface Link extends Closeable {
        void connect() throws Exception;
        void timeout(int ms);
        InputStream input();
        OutputStream output();
    }
    private volatile Link link;
    void connect(Link internet) throws Exception {
        synchronized(this){
            if(raw.isClosed()){internet.close();throw new IOException();}
            link=internet;
        }
        internet.connect();
        in=new DataInputStream(new BufferedInputStream(internet.input(),65536));
        out=new DataOutputStream(new BufferedOutputStream(internet.output(),8192));
    }
    private DataInputStream in;
    private DataOutputStream out;
    private SecretKeySpec tx, rx;
    private byte[] ticket;
    synchronized byte[] copyTicket() { return ticket.clone(); }
    static String resumeRoom(byte[] ticket) throws GeneralSecurityException {
        byte[] id=MessageDigest.getInstance("SHA-256").digest(ticket);
        StringBuilder room=new StringBuilder();
        for(int i=0;i<16;i++)room.append(String.format(Locale.US,"%02X",id[i]));
        return room.toString();
    }
    private long sent, received;
    private final byte[] scratch = new byte[262144];
    private Cipher decrypt;

    void connect(String address, String room) throws Exception {
        connect(address,room,44228);
    }
    void connect(String address, String room,int directPort) throws Exception {
        boolean relay = !room.isEmpty();
        URI uri = new URI("tcp://" + address);
        String host = uri.getHost();
        if (host == null || uri.getUserInfo() != null || !uri.getPath().isEmpty() ||
            uri.getQuery()!=null || uri.getFragment()!=null)
            throw new IOException("地址格式不正确");
        int port = uri.getPort() == -1 ? (relay ? 443 : directPort) : uri.getPort();
        raw.connect(new InetSocketAddress(host, port), 8000);
        raw.setSoTimeout(12000);
        raw.setTcpNoDelay(true);
        Socket pipe = raw;
        if (relay) {
            if (!room.matches("[A-F0-9]{10}|[A-F0-9]{16}|[A-F0-9]{32}")) throw new IOException("房间号无效");
            SSLSocket ssl = (SSLSocket)((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(raw, host, port, true);
            SSLParameters params = ssl.getSSLParameters();
            params.setEndpointIdentificationAlgorithm("HTTPS");
            params.setProtocols(Arrays.asList(ssl.getSupportedProtocols()).contains("TLSv1.3")?
                new String[]{"TLSv1.3","TLSv1.2"}:new String[]{"TLSv1.2"});
            ssl.setSSLParameters(params);
            ssl.startHandshake();
            pipe = ssl;
        }
        transport=pipe;
        in = new DataInputStream(new BufferedInputStream(pipe.getInputStream(), 65536));
        out = new DataOutputStream(new BufferedOutputStream(pipe.getOutputStream(), 8192));
        if (relay) {
            out.writeBytes("P " + room + "\n"); out.flush();
            if (in.read() != 1) throw new IOException("电脑或唤醒桥未就绪，请核对房间号");
        }
    }

    private static byte[] join(byte[]... parts) {
        int size = 0;
        for (byte[] part : parts) size += part.length;
        ByteBuffer b = ByteBuffer.allocate(size);
        for (byte[] part : parts) b.put(part);
        return b.array();
    }

    private byte[] packet(int limit) throws IOException {
        int len = in.readInt();
        if (len < 1 || len > limit) throw new IOException("无效的数据长度");
        byte[] b = new byte[len]; in.readFully(b); return b;
    }
    static byte[] hmac(byte[] key, byte[] data) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key, "HmacSHA256"));
        return m.doFinal(data);
    }
    void pair(String pc, String phone) throws Exception {
        handshake(pc+phone,null,null,"","");
    }
    void resume(byte[] prior,byte[] passwordKey) throws Exception {
        if(prior.length!=32||passwordKey.length!=32)throw new GeneralSecurityException();
        byte[] binding=hmac(prior,passwordKey);
        try {handshake("",binding,null,"","");} finally {Arrays.fill(binding,(byte)0);}
    }
    String peerIdentity,checkCode;
    static class IdentityMismatch extends GeneralSecurityException {}
    static String hex(byte[] value) {
        StringBuilder id=new StringBuilder();
        for(byte b:value)id.append(String.format(Locale.ROOT,"%02X",b));
        return id.toString();
    }
    void personal(byte[] key,KeyPair identity,String pin,String room) throws Exception {
        if(key.length!=32||identity==null)throw new GeneralSecurityException();
        byte[] binding=hmac(key,"MyRemote/personal/3".getBytes(StandardCharsets.US_ASCII));
        try {handshake("",binding,identity,pin,room);}
        finally {Arrays.fill(binding,(byte)0);}
    }
    void allowConfirmation(boolean pending) throws SocketException {
        int ms=pending?65000:12000;
        if(link!=null)link.timeout(ms);else transport.setSoTimeout(ms);
    }
    private void handshake(String codes,byte[] binding,KeyPair identity,String pin,String room) throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair dh = gen.generateKeyPair(), sign = identity!=null?identity:gen.generateKeyPair();
        byte[] hello = join((identity!=null?"MR03":binding==null?"MR01":"MR02").getBytes(StandardCharsets.US_ASCII),
                dh.getPublic().getEncoded(), sign.getPublic().getEncoded());
        byte[] peer = packet(186);
        if (hello.length != 186 || peer.length != 186 ||
            !Arrays.equals(Arrays.copyOf(peer,4), Arrays.copyOf(hello,4)))
            throw new IOException("版本不兼容");
        if(identity!=null){
            peerIdentity=hex(MessageDigest.getInstance("SHA-256").digest(Arrays.copyOfRange(peer,95,186)));
            if((!pin.isEmpty()&&!pin.equals(peerIdentity))||(!room.isEmpty()&&!room.equals(peerIdentity.substring(0,16))))
                throw new IdentityMismatch();
        }
        out.writeInt(hello.length); out.write(hello); out.flush();
        KeyFactory factory = KeyFactory.getInstance("EC");
        PublicKey remoteDh = factory.generatePublic(new X509EncodedKeySpec(Arrays.copyOfRange(peer,4,95)));
        PublicKey remoteSign = factory.generatePublic(new X509EncodedKeySpec(Arrays.copyOfRange(peer,95,186)));
        KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
        agreement.init(dh.getPrivate()); agreement.doPhase(remoteDh,true);
        byte[] secret = agreement.generateSecret();
        byte[] transcript = MessageDigest.getInstance("SHA-256").digest(join(peer,hello));
        checkCode=hex(Arrays.copyOf(transcript,4));
        checkCode=checkCode.substring(0,4)+" "+checkCode.substring(4);
        byte[] pass;
        if(binding==null){
            PBEKeySpec spec = new PBEKeySpec(codes.toCharArray(), transcript, 150000, 256);
            try { pass = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded(); }
            finally { spec.clearPassword(); }
        } else pass=hmac(binding,transcript);
        byte[] prk = hmac(pass, secret);
        byte[] info = "MyRemote/1".getBytes(StandardCharsets.US_ASCII);
        byte[] first = hmac(prk, join(info, new byte[]{1}));
        rx = new SecretKeySpec(first, "AES");
        byte[] second=hmac(prk,join(first,info,new byte[]{2}));
        tx = new SecretKeySpec(second, "AES");
        synchronized(this){ ticket=hmac(prk,join(second,info,new byte[]{3})); }
        for (byte[] k : new byte[][]{first,second,secret,pass,prk}) Arrays.fill(k, (byte)0);
        Signature proof = Signature.getInstance("SHA256withECDSA");
        proof.initSign(sign.getPrivate()); proof.update((byte)1); proof.update(transcript);
        send(join(new byte[]{1},proof.sign()));
        byte[] reply = receive();
        proof.initVerify(remoteSign); proof.update((byte)2); proof.update(transcript);
        if (reply[0] != 2 || !proof.verify(reply,1,reply.length-1)) throw new SignatureException();
    }
    private static GCMParameterSpec nonce(long i) {
        return new GCMParameterSpec(128,ByteBuffer.allocate(12).putInt(0).putLong(i).array());
    }
    void send(byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE,tx,nonce(sent++));
        byte[] packet = cipher.doFinal(plain);
        out.writeInt(packet.length); out.write(packet); out.flush();
    }
    byte[] receive() throws Exception {
        int length=in.readInt();
        if (length < 17 || length > 2097169) throw new IOException("数据受损");
        byte[] buffer=length<=scratch.length?scratch:new byte[length];
        in.readFully(buffer,0,length);
        if(decrypt==null)decrypt=Cipher.getInstance("AES/GCM/NoPadding");
        decrypt.init(Cipher.DECRYPT_MODE,rx,nonce(received++));
        return decrypt.doFinal(buffer,0,length);
    }
    void wakeBridge(byte[] key) throws Exception {
        byte[] nonce = new byte[32]; in.readFully(nonce);
        out.write(hmac(key,join(new byte[]{1},nonce))); out.flush();
        byte[] ok = new byte[32]; in.readFully(ok);
        if (!MessageDigest.isEqual(ok,hmac(key,join(new byte[]{2},nonce))))
            throw new IOException("唤醒桥未确认");
    }
    public synchronized void close() {
        if(link!=null)try{link.close();}catch(IOException ignored){}
        if(ticket!=null)Arrays.fill(ticket,(byte)0);
        try { raw.close(); } catch (IOException ignored) {}
    }
}
