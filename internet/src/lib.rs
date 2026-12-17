//! One authenticated Iroh QUIC stream per foreground My Remote channel.
//! No IP forwarding, local TCP proxy, port mapping, public lookup or logging.
use iroh::{Endpoint, EndpointAddr, RelayMode, SecretKey, EndpointId,
    endpoint::{presets, Connection, SendStream, RecvStream}};
use std::{net::{IpAddr,Ipv6Addr,SocketAddr}, collections::HashMap, sync::{Arc, OnceLock, Mutex, atomic::{AtomicI32,Ordering::*}}, time::Duration};
use tokio::{runtime::Runtime, sync::{Mutex as AsyncMutex, Notify}, time::timeout};
#[cfg(target_os="android")]
use zeroize::Zeroizing;
const ALPN: &[u8] = b"my-remote/desktop/direct/2";
const MAX: usize = 2_097_200;

struct Link {
    status: AtomicI32, // 0 joining, 1 waiting, 2 authenticated, negative on failure
    direct: AtomicI32,
    stop: Notify,
    hint: Mutex<Option<(SocketAddr,tokio::time::Instant)>>,
    changed: Notify,
    tx: AsyncMutex<Option<SendStream>>,
    rx: AsyncMutex<Option<RecvStream>>,
}
fn table() -> &'static Mutex<HashMap<i32,Arc<Link>>> {
    static ALL: OnceLock<Mutex<HashMap<i32, Arc<Link>>>> = OnceLock::new();
    ALL.get_or_init(Default::default)
}
fn rt() -> Option<&'static Runtime> {
    static RT: OnceLock<Option<Runtime>> = OnceLock::new();
    RT.get_or_init(||tokio::runtime::Builder::new_multi_thread().worker_threads(3)
        .enable_all().thread_name("mr-internet").build().ok()).as_ref()
}
fn get(id:i32)->Option<Arc<Link>> {table().lock().ok()?.get(&id).cloned()}

async fn accept(ep:&Endpoint, peer:EndpointId, l:&Link) -> Result<Connection,i32> {
    l.status.store(1,Release);
    loop {
        let incoming=ep.accept().await.ok_or(-2)?;
        // The QUIC client proves its pinned transport identity before MR03.
        // Do not allow an unknown endpoint to occupy the only application slot.
        if let Ok(Ok(c))=timeout(Duration::from_secs(3),incoming).await {
            if c.remote_id()==peer {return Ok(c)}
            c.close(1u32.into(),b"");
        }
    }
}
// A paired phone has explicitly supplied a short-lived return address. Both
// parties send from their real QUIC sockets. The phone still initiates the
// only data stream. No remote discovery, forwarding or anonymous listener.
async fn prepare_path(ep:&Endpoint, peer:EndpointId, l:&Link, assist:Option<(SocketAddr,u32)>) {
    let initial=assist.map(|(addr,s)|(addr,tokio::time::Instant::now()+Duration::from_secs(s as u64)));
    loop {
        let hint=l.hint.lock().ok().and_then(|entry|*entry).or(initial);
        if let Some((addr,_))=hint.filter(|(_,until)|tokio::time::Instant::now()<*until) {
            let target=EndpointAddr::new(peer).with_ip_addr(addr);
            // Only a connection attempt. This ALPN cannot open a desktop session.
            if let Ok(Ok(c))=timeout(Duration::from_millis(240),
                ep.connect(target,b"my-remote/path/1")).await {c.close(0u32.into(),b"");}
            tokio::select! {
                _=tokio::time::sleep(Duration::from_secs(3))=>{},
                _=l.changed.notified()=>{}
            }
        } else {l.changed.notified().await;}
    }
}
async fn session(ep:&Endpoint, peer:EndpointId, addresses:&[SocketAddr], host:bool, l:&Link,assist:Option<(SocketAddr,u32)>) -> Result<(),i32>{
    let connection=if host {
        tokio::select! {
            c=accept(ep,peer,l)=>c?,
            _=prepare_path(ep,peer,l,assist)=>return Err(-3)
        }
    } else {
        let mut target=EndpointAddr::new(peer);
        for addr in addresses {target=target.with_ip_addr(*addr);}
        timeout(Duration::from_secs(10),ep.connect(target,ALPN))
            .await.map_err(|_|-3)?.map_err(|_|-3)?
    };
    if connection.remote_id()!=peer {return Err(-4)}
    if !connection.paths().iter().any(|p|p.is_selected() && p.is_ip()){return Err(-4)}
    l.direct.store(1,Release);
    let (tx,rx)=timeout(Duration::from_secs(7),async {
        if host {
            let (tx,mut rx)=connection.accept_bi().await.map_err(|_|-3)?;
            let mut marker=[0;1];
            rx.read_exact(&mut marker).await.map_err(|_|-3)?;
            if marker!=[1] {return Err(-4)}
            Ok((tx,rx))
        } else {
            let (mut tx,rx)=connection.open_bi().await.map_err(|_|-3)?;
            tx.write_all(&[1]).await.map_err(|_|-3)?;
            Ok((tx,rx))
        }
    }).await.map_err(|_|-3)??;
    *l.tx.lock().await=Some(tx);
    *l.rx.lock().await=Some(rx);
    l.status.store(2,Release);
    connection.closed().await;
    Err(-5)
}

const PORT:u16=44230;
fn addresses(raw:&[u8])->Option<Vec<SocketAddr>> {
    if raw.is_empty() || raw.len()>64 || raw.len()%16!=0 {return None}
    let mut out=Vec::new();
    for chunk in raw.chunks_exact(16) {
        let ip=IpAddr::V6(Ipv6Addr::from(<[u8;16]>::try_from(chunk).ok()?)).to_canonical();
        if ip.is_unspecified() || ip.is_multicast() ||
            matches!(ip,IpAddr::V4(v) if v.is_broadcast() || v.is_link_local()) ||
            matches!(ip,IpAddr::V6(v) if v.is_unicast_link_local()) {return None}
        let addr=SocketAddr::new(ip,PORT);
        if !out.contains(&addr){out.push(addr);}
    }
    Some(out)
}

async fn run(l:Arc<Link>, host:bool, key:SecretKey, peer:EndpointId, targets:Vec<SocketAddr>,assist:Option<(SocketAddr,u32)>) {
    // No relay, address lookup, discovery publishing or automatic router mapping.
    // Bounded unacknowledged data limits video backlog when the uplink slows.
    let config=iroh::endpoint::QuicTransportConfig::builder().send_window(256*1024).build();
    let mut builder=Endpoint::builder(presets::Minimal).secret_key(key)
        .relay_mode(RelayMode::Disabled).clear_relay_transports().clear_address_lookup()
        .portmapper_config(iroh::endpoint::PortmapperConfig::Disabled)
        .net_report_config(iroh::endpoint::NetReportConfig::minimal())
        .transport_config(config);
    if host {
        builder=builder.alpns(vec![ALPN.to_vec()]).clear_ip_transports();
        for addr in &targets {
            builder=match builder.bind_addr(*addr) {
                Ok(b)=>b,Err(_)=>{l.status.store(-1,Release);return;}
            };
        }
    } else if let Some((local,_))=assist {
        // Explicit source and stable port only for the opted-in phone. No ALPN
        // is registered: incoming handshakes cannot create an application stream.
        builder=builder.clear_ip_transports();
        builder=match builder.bind_addr(local) {
            Ok(b)=>b,Err(_)=>{l.status.store(-1,Release);return;}
        };
        if targets.iter().any(SocketAddr::is_ipv4) {
            builder=match builder.bind_addr(SocketAddr::from(([0,0,0,0],0))) {
                Ok(b)=>b,Err(_)=>{l.status.store(-1,Release);return;}
            };
        }
    }
    let ep=tokio::select!{
        _=l.stop.notified()=>return,
        b=builder.bind()=>match b{Ok(v)=>v,Err(_)=>{l.status.store(-1,Release);return;}}
    };
    let result=tokio::select!{
        r=session(&ep,peer,&targets,host,&l,assist)=>r.err().unwrap_or(-5),
        _=l.stop.notified()=>{
            // Flush a final authenticated disconnect where possible.
            let _=timeout(Duration::from_millis(350),async {
                if let Some(mut s)=l.tx.lock().await.take() {
                    let _=s.finish();
                    let _=s.stopped().await;
                }
            }).await;
            -5
        }
    };
    l.status.store(result,Release);
    ep.close().await;
}

fn start(secret:&[u8;64], host:bool, raw:&[u8]) -> i32 {
    start_with_path(secret,host,raw,None)
}
fn public_v6(raw:&[u8])->Option<SocketAddr> {
    let ip=Ipv6Addr::from(<[u8;16]>::try_from(raw).ok()?);
    if raw[0]&0xe0!=0x20 || raw[..4]==[0x20,1,0x0d,0xb8]{return None}
    Some(SocketAddr::new(ip.into(),PORT))
}
fn start_with_path(secret:&[u8;64], host:bool, raw:&[u8], assist:Option<(SocketAddr,u32)>) -> i32 {
    let Some(targets)=addresses(raw) else{return 0};
    static NEXT:AtomicI32=AtomicI32::new(1);
    let Some(runtime)=rt() else {return 0};
    let mut map=match table().lock(){Ok(m)=>m,Err(_)=>return 0};
    if map.len()>=4 || secret[..32]==secret[32..] {return 0}
    // Keep direct-mode endpoints unlinkable to their old public rendezvous IDs.
    let a=SecretKey::from_bytes(&blake3::derive_key("My Remote Direct v2 PC",&secret[..32]));
    let b=SecretKey::from_bytes(&blake3::derive_key("My Remote Direct v2 phone",&secret[32..]));
    let (key,peer)=if host {(a,b.public())}else{(b,a.public())};
    let id=NEXT.fetch_add(1,Relaxed);
    let l=Arc::new(Link{status:AtomicI32::new(0),direct:AtomicI32::new(0),stop:Notify::new(),
        hint:Mutex::new(None),changed:Notify::new(),
        tx:AsyncMutex::new(None),rx:AsyncMutex::new(None)});
    map.insert(id,l.clone());
    runtime.spawn(run(l,host,key,peer,targets,assist));
    id
}

#[no_mangle]
pub extern "C" fn mr_status(id:i32)->i32 {
    get(id).map(|l|l.status.load(Acquire)).unwrap_or(-1)
}
#[no_mangle]
pub extern "C" fn mr_direct(id:i32)->i32 {
    get(id).map(|l|l.direct.load(Acquire)).unwrap_or(0)
}
#[no_mangle]
pub extern "C" fn mr_stop(id:i32){
    if let Some(l)=table().lock().ok().and_then(|mut m|m.remove(&id)){ l.stop.notify_one(); }
}
fn read(id:i32, buf:&mut [u8], ms:i32)->i32 {
    let (Some(l),Some(runtime))=(get(id),rt()) else{return -1};
    runtime.block_on(async {
        let mut rx=l.rx.lock().await;
        let Some(rx)=rx.as_mut() else{return -1};
        match timeout(Duration::from_millis(ms.clamp(1,70000) as u64),rx.read(buf)).await {
            Ok(Ok(Some(n)))=>n as i32,Ok(Ok(None))=>0,Err(_)=>-2,_=>-1
        }
    })
}
fn write(id:i32, buf:&[u8])->i32 {
    let (Some(l),Some(runtime))=(get(id),rt()) else{return -1};
    runtime.block_on(async {
        let mut tx=l.tx.lock().await;
        let Some(tx)=tx.as_mut() else{return -1};
        match timeout(Duration::from_secs(8),tx.write_all(buf)).await {
            Ok(Ok(()))=>buf.len() as i32,_=>-1
        }
    })
}

#[cfg(windows)]
mod win {
    use super::*;
    // All buffers are pinned by the managed caller only for the duration of each call.
    #[no_mangle]
    pub unsafe extern "C" fn mr_host(secret:*const u8, len:i32,raw:*const u8,n:i32)->i32{
        if secret.is_null()||len!=64||raw.is_null()||!(16..=64).contains(&n) {return 0}
        start(&*secret.cast::<[u8;64]>(),true,std::slice::from_raw_parts(raw,n as usize))
    }
    #[no_mangle]
    pub unsafe extern "C" fn mr_assisted(secret:*const u8,len:i32,raw:*const u8,n:i32,
        phone:*const u8,size:i32,seconds:i32)->i32{
        if secret.is_null()||len!=64||raw.is_null()||!(16..=64).contains(&n)||
            phone.is_null()||size!=16||!(1..=43200).contains(&seconds){return 0}
        let Some(addr)=public_v6(std::slice::from_raw_parts(phone,16)) else{return 0};
        start_with_path(&*secret.cast::<[u8;64]>(),true,std::slice::from_raw_parts(raw,n as usize),
            Some((addr,seconds as u32)))
    }
    #[no_mangle]
    pub unsafe extern "C" fn mr_hint(id:i32,phone:*const u8,size:i32){
        if phone.is_null() || size!=16 {return}
        let Some(l)=get(id) else{return};
        if l.status.load(Acquire)!=1{return}
        let Some(addr)=public_v6(std::slice::from_raw_parts(phone,16)) else{return};
        if let Ok(mut entry)=l.hint.lock(){
            *entry=Some((addr,tokio::time::Instant::now()+Duration::from_secs(18)));
            l.changed.notify_one();
        };
    }
    #[no_mangle]
    pub unsafe extern "C" fn mr_read(id:i32,b:*mut u8,n:i32)->i32{
        if b.is_null() || n<1 || n as usize>MAX {return -1}
        read(id,std::slice::from_raw_parts_mut(b,n as usize),68000)
    }
    #[no_mangle]
    pub unsafe extern "C" fn mr_write(id:i32,b:*const u8,n:i32)->i32{
        if b.is_null() || n<1 || n as usize>MAX {return -1}
        write(id,std::slice::from_raw_parts(b,n as usize))
    }
}

#[cfg(target_os="android")]
mod android;


#[cfg(test)]
mod tests {
    use super::*;
    fn wait(id:i32, goal:i32) {
        for _ in 0..160 {
            let state=mr_status(id);
            if state==goal{return;}
            assert!(state>=0,"failed with state {state}");
            std::thread::sleep(Duration::from_millis(100));
        }
        panic!("deadline: {}",mr_status(id));
    }
    #[test]
    fn only_numeric_unicast(){
        assert!(addresses(&[]).is_none());
        assert!(addresses(&[0;15]).is_none());
        assert!(addresses(&[0;16]).is_none());
        assert!(addresses(&[255;16]).is_none());
        assert!(addresses(&[1;80]).is_none());
    }
    #[test]
    fn direct_only() {
        let mut keys=[0;64];
        keys[..32].copy_from_slice(&SecretKey::generate().to_bytes());
        keys[32..].copy_from_slice(&SecretKey::generate().to_bytes());
        let v4=std::net::Ipv4Addr::LOCALHOST.to_ipv6_mapped().octets();
        let v6=Ipv6Addr::LOCALHOST.octets();
        let binds=[v4,v6].concat();
        for addr in [v6,v4] {
            let host=start(&keys,true,&binds);
            wait(host,1);
            let mut wrong=keys;
            wrong[32..].copy_from_slice(&SecretKey::generate().to_bytes());
            let stranger=start(&wrong,false,&addr);
            for _ in 0..120 {
                assert_eq!(mr_status(host),1);
                if mr_status(stranger)<0 {break}
                std::thread::sleep(Duration::from_millis(100));
            }
            assert!(mr_status(stranger)<0);
            mr_stop(stranger);
            let phone=start(&keys,false,&addr);
            wait(phone,2); wait(host,2);
            assert_eq!(mr_direct(host),1);
            for (src,dst) in [(host,phone),(phone,host)] {
                assert_eq!(write(src,b"test"),4);
                let mut data=[0;4];let mut n=0;
                while n<4 {let r=read(dst,&mut data[n..],5000);assert!(r>0);n+=r as usize;}
                assert_eq!(&data,b"test");
            }
            let payload=vec![42u8;1024*1024];
            let send=std::thread::spawn(move||write(host,&payload));
            let mut data=vec![0u8;1024*1024];let mut n=0;
            while n<data.len(){let r=read(phone,&mut data[n..],3000);assert!(r>0);n+=r as usize;}
            assert_eq!(send.join().unwrap(),data.len() as i32);
            assert!(data.iter().all(|b|*b==42));
            mr_stop(phone);mr_stop(host);
            assert!(mr_status(phone)<0&&mr_status(host)<0);
            std::thread::sleep(Duration::from_millis(600));
        }
    }
}
