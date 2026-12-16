//! One authenticated Iroh QUIC stream per foreground My Remote channel.
//! No IP forwarding, local TCP proxy, port mapping, public lookup or logging.
use iroh::{Endpoint, EndpointAddr, RelayUrl, RelayMode, SecretKey, EndpointId,
    endpoint::{presets, Connection, SendStream, RecvStream}};
use std::{collections::HashMap, sync::{Arc, OnceLock, Mutex, atomic::{AtomicI32,Ordering::*}}, time::Duration};
use tokio::{runtime::Runtime, sync::{Mutex as AsyncMutex, Notify}, time::timeout};
#[cfg(target_os="android")]
use zeroize::Zeroizing;
const ALPN: &[u8] = b"my-remote/desktop/1";
const MAX: usize = 2_097_200;

struct Link {
    status: AtomicI32, // 0 joining, 1 waiting, 2 authenticated, negative on failure
    direct: AtomicI32,
    stop: Notify,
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
    loop {
        timeout(Duration::from_secs(18),ep.online()).await.map_err(|_|-2)?;
        l.status.store(1,Release);
        let incoming=match timeout(Duration::from_secs(8),ep.accept()).await {
            Ok(Some(i))=>i,
            Ok(None)=>return Err(-2),
            Err(_)=>continue
        };
        if let Ok(Ok(c))=timeout(Duration::from_secs(6),incoming).await {
            if c.remote_id()==peer {return Ok(c)}
            c.close(1u32.into(),b"");
        }
    }
}
async fn session(ep:&Endpoint, peer:EndpointId, relay:RelayUrl, host:bool, l:&Link) -> Result<(),i32>{
    let connection=if host {
        accept(ep,peer,l).await?
    } else {
        timeout(Duration::from_secs(18),ep.connect(EndpointAddr::new(peer).with_relay_url(relay),ALPN))
            .await.map_err(|_|-3)?.map_err(|_|-3)?
    };
    if connection.remote_id()!=peer {return Err(-4)}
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
    loop {
        let direct=connection.paths().iter().any(|p|p.is_selected() && p.is_ip());
        l.direct.store(i32::from(direct),Release);
        tokio::select!{
            _=connection.closed()=>return Err(-5),
            _=tokio::time::sleep(Duration::from_millis(350))=>{}
        }
    }
}

async fn run(l:Arc<Link>, host:bool, key:SecretKey, peer:EndpointId) {
    // Only the paired device knows which peer to contact. Minimal does not
    // enable DNS/PKARR publishing. No UPnP/NAT-PMP feature is compiled in.
    let relay:RelayUrl=match "https://aps1-1.relay.n0.iroh.link./".parse() {
        Ok(v)=>v,Err(_)=>{l.status.store(-1,Release);return;}
    };
    let mut builder=Endpoint::builder(presets::Minimal).secret_key(key)
        .relay_mode(RelayMode::custom([relay.clone()]));
    if host {builder=builder.alpns(vec![ALPN.to_vec()]);}
    // The explicit WAN smoke test must exercise relaying even on the same LAN.
    #[cfg(any(test, feature="test-relay-only"))]
    { builder=builder.clear_ip_transports(); }
    let ep=tokio::select!{
        _=l.stop.notified()=>return,
        b=builder.bind()=>match b{Ok(v)=>v,Err(_)=>{l.status.store(-1,Release);return;}}
    };
    let result=tokio::select!{
        r=session(&ep,peer,relay,host,&l)=>r.err().unwrap_or(-5),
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

fn start(secret:&[u8;64], host:bool) -> i32 {
    static NEXT:AtomicI32=AtomicI32::new(1);
    let Some(runtime)=rt() else {return 0};
    let mut map=match table().lock(){Ok(m)=>m,Err(_)=>return 0};
    if map.len()>=4 || secret[..32]==secret[32..] {return 0}
    let a=SecretKey::from_bytes(secret[..32].try_into().unwrap());
    let b=SecretKey::from_bytes(secret[32..].try_into().unwrap());
    let (key,peer)=if host {(a,b.public())}else{(b,a.public())};
    let id=NEXT.fetch_add(1,Relaxed);
    let l=Arc::new(Link{status:AtomicI32::new(0),direct:AtomicI32::new(0),stop:Notify::new(),
        tx:AsyncMutex::new(None),rx:AsyncMutex::new(None)});
    map.insert(id,l.clone());
    runtime.spawn(run(l,host,key,peer));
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
    pub unsafe extern "C" fn mr_host(secret:*const u8, len:i32)->i32{
        if secret.is_null()||len!=64 {return 0}
        start(&*secret.cast::<[u8;64]>(),true)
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
    #[test]
    #[ignore="Contacts the public Iroh relay with ephemeral identities and synthetic bytes"]
    fn relay_only() {
        let mut keys=[0;64];
        keys[..32].copy_from_slice(&SecretKey::generate().to_bytes());
        keys[32..].copy_from_slice(&SecretKey::generate().to_bytes());
        fn wait(id:i32,state:i32) {
            for _ in 0..240 {
                let s=mr_status(id);
                if s==state {return}
                if s<0 {panic!("link failed ({s})")}
                std::thread::sleep(Duration::from_millis(100));
            }
            panic!("link timed out at state {}",mr_status(id))
        }
        let host=start(&keys,true);
        wait(host,1);
        let mut wrong=keys;
        wrong[32..].copy_from_slice(&SecretKey::generate().to_bytes());
        let denied=start(&wrong,false);
        for _ in 0..240 {
            assert_eq!(mr_status(host),1);
            if mr_status(denied)<0 {break}
            std::thread::sleep(Duration::from_millis(100));
        }
        assert!(mr_status(denied)<0);
        mr_stop(denied);
        let phone=start(&keys,false);
        wait(phone,2); wait(host,2);
        assert_eq!(mr_direct(host),0);
        for (src,dst) in [(host,phone),(phone,host)] {
            assert_eq!(write(src,b"test"),4);
            let mut data=[0;4];
            let mut n=0;
            while n<4 {let r=read(dst,&mut data[n..],5000);assert!(r>0);n+=r as usize;}
            assert_eq!(&data,b"test");
        }
        let start=std::time::Instant::now();
        let mut payload=vec![42u8;96*1024];
        assert_eq!(write(host,&payload),payload.len() as i32);
        let mut done=0;
        while done<payload.len(){
            let n=read(phone,&mut payload[done..],12000);assert!(n>0);done+=n as usize;
        }
        eprintln!("Synthetic 96 KiB in {:?}, {:.1} kbit/s",start.elapsed(), done as f64*0.008/start.elapsed().as_secs_f64());
        mr_stop(phone);mr_stop(host);
        assert!(mr_status(phone)<0&&mr_status(host)<0);
    }
}
