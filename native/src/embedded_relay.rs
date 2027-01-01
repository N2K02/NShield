//! Authenticated embedded Android relay. The initial packet endpoint answers
//! only ICMP echo and UDP echo on the private test address. It does not proxy
//! arbitrary Internet destinations or require root/TUN on the relay phone.
use crate::{bonding, relay_identity, internet_egress};
use rustls::{ServerConnection, StreamOwned};
use std::{
    fs, io::{self, Read, Write}, net::{Ipv4Addr, TcpListener, TcpStream, Shutdown},
    os::unix::net::{UnixStream, UnixDatagram}, path::Path, sync::{Arc, Mutex, atomic::{AtomicBool,AtomicI64,AtomicI32,Ordering}},
    thread, time::{Duration,Instant},
};

const WIFI:u16=8443;
const MOBILE:u16=8444;
const CLIENT:[u8;4]=[10,77,0,2];
const SERVER:[u8;4]=[10,77,0,1];
const UDP_ECHO:u16=7007;
static NEXT:AtomicI64=AtomicI64::new(1);
static CONTROL:Mutex<Option<(i64,Arc<Control>)>>=Mutex::new(None);
struct Control { stop:AtomicBool,status:AtomicI32 }
pub(crate) fn reserve()->i64{
    let Ok(mut guard)=CONTROL.lock() else{return 0};
    if guard.is_some(){return 0}
    let id=NEXT.fetch_add(1,Ordering::Relaxed);
    *guard=Some((id,Arc::new(Control{stop:AtomicBool::new(false),status:AtomicI32::new(0)})));
    id
}
fn get(id:i64)->Option<Arc<Control>>{
    CONTROL.lock().ok()?.as_ref().filter(|(token,_)|*token==id).map(|(_,c)|c.clone())
}
pub(crate) fn stop(id:i64){if let Some(c)=get(id){c.stop.store(true,Ordering::Release)}}
pub(crate) fn status(id:i64)->i32{get(id).map_or(-1,|c|c.status.load(Ordering::Acquire))}
pub(crate) fn release(id:i64){if let Ok(mut g)=CONTROL.lock(){if g.as_ref().is_some_and(|(token,_)|*token==id){*g=None}}}
fn stopped(c:&Control)->bool{c.stop.load(Ordering::Acquire)}
fn invalid(s:&str)->io::Error{io::Error::new(io::ErrorKind::InvalidData,s)}
fn checksum(p:&[u8])->u16{
    let mut sum=0u32;
    for pair in p.chunks(2){sum+=u32::from(u16::from_be_bytes([pair[0],*pair.get(1).unwrap_or(&0)]))}
    while sum>>16!=0{sum=(sum&65535)+(sum>>16)}
    !(sum as u16)
}
fn udp_checksum(src:&[u8],dst:&[u8],udp:&[u8])->u16{
    let mut pseudo=Vec::with_capacity(12+udp.len());
    pseudo.extend_from_slice(src);pseudo.extend_from_slice(dst);
    pseudo.extend_from_slice(&[0,17]);pseudo.extend_from_slice(&(udp.len()as u16).to_be_bytes());
    pseudo.extend_from_slice(udp);checksum(&pseudo)
}
pub(crate) fn reply(p:&[u8])->Option<Vec<u8>>{
    if p.len()<28||p.len()>1280||p[0]!=0x45||usize::from(u16::from_be_bytes([p[2],p[3]]))!=p.len()
        ||p[12..16]!=CLIENT||p[16..20]!=SERVER||u16::from_be_bytes([p[6],p[7]])&0x3fff!=0
        ||checksum(&p[..20])!=0{return None}
    let mut out=p.to_vec();
    match p[9]{
        1=>{
            if p[20]!=8||p[21]!=0||checksum(&p[20..])!=0{return None}
            out[20]=0;out[22]=0;out[23]=0;
            let c=checksum(&out[20..]);out[22..24].copy_from_slice(&c.to_be_bytes());
        }
        17=>{
            let len=usize::from(u16::from_be_bytes([p[24],p[25]]));
            if len!=p.len()-20||u16::from_be_bytes([p[22],p[23]])!=UDP_ECHO
                ||p[20..22]==[0,0]||((p[26]!=0||p[27]!=0)&&udp_checksum(&CLIENT,&SERVER,&p[20..])!=0){return None}
            out[20..22].copy_from_slice(&UDP_ECHO.to_be_bytes());
            out[22..24].copy_from_slice(&p[20..22]);
            out[26..28].fill(0);
            let c=udp_checksum(&SERVER,&CLIENT,&out[20..]);out[26..28].copy_from_slice(&(if c==0{65535}else{c}).to_be_bytes());
        }
        _=>return None,
    }
    out[12..16].copy_from_slice(&SERVER);out[16..20].copy_from_slice(&CLIENT);
    out[8]=64;out[10..12].fill(0);
    let c=checksum(&out[..20]);out[10..12].copy_from_slice(&c.to_be_bytes());
    Some(out)
}
struct PacketDevice(UnixDatagram);
impl Read for PacketDevice{fn read(&mut self,b:&mut[u8])->io::Result<usize>{self.0.recv(b)}}
impl Write for PacketDevice{
    fn write(&mut self,b:&[u8])->io::Result<usize>{self.0.send(b)}
    fn flush(&mut self)->io::Result<()>{Ok(())}
}
fn temporary(e:&io::Error)->bool{matches!(e.kind(),io::ErrorKind::WouldBlock|io::ErrorKind::TimedOut|io::ErrorKind::Interrupted)}
// TLS is driven by one bounded blocking worker per lane. Timeouts allow
// cancellation checks. Plaintext is exchanged through an in-process socket.
fn lane_bridge(mut tls:StreamOwned<ServerConnection,TcpStream>,mut local:UnixStream,c:Arc<Control>,session:Arc<AtomicBool>)->io::Result<()>{
    local.set_nonblocking(true)?;
    tls.sock.set_read_timeout(Some(Duration::from_millis(40)))?;
    tls.sock.set_write_timeout(Some(Duration::from_millis(250)))?;
    let mut in_buf=[0u8;16384];let mut out_buf=[0u8;16384];
    let mut pending=0usize;let mut offset=0usize;
    let mut last=Instant::now();
    while !stopped(&c)&&!session.load(Ordering::Acquire){
        let mut progress=false;
        if pending==0{
            match tls.read(&mut in_buf){
                Ok(0)=>break,
                Ok(n)=>{pending=n;offset=0;progress=true},
                Err(e) if temporary(&e)=>{},
                Err(e)=>return Err(e),
            }
        }
        if pending>0{
            match local.write(&in_buf[offset..pending]){
                Ok(0)=>break,
                Ok(n)=>{offset+=n;progress=true;if offset==pending{pending=0;offset=0}},
                Err(e) if temporary(&e)=>{},
                Err(e)=>return Err(e),
            }
        }
        match local.read(&mut out_buf){
            Ok(0)=>break,
            Ok(n)=>{tls.write_all(&out_buf[..n])?;tls.flush()?;progress=true},
            Err(e) if temporary(&e)=>{},
            Err(e)=>return Err(e),
        }
        if progress{last=Instant::now()}else{
            // Bounded lifetime for a stalled peer or an unconsumed lane.
            if pending>0&&last.elapsed()>Duration::from_secs(10){break}
            thread::sleep(Duration::from_millis(2));
        }
    }
    let _=local.shutdown(Shutdown::Both);let _=tls.sock.shutdown(Shutdown::Both);
    Ok(())
}
fn accept_one(listener:&TcpListener,cfg:&Arc<rustls::ServerConfig>,client:&[u8],c:&Control)->io::Result<Option<StreamOwned<ServerConnection,TcpStream>>>{
    let (mut sock,_)=match listener.accept(){Ok(v)=>v,Err(e) if temporary(&e)=>return Ok(None),Err(e)=>return Err(e)};
    sock.set_read_timeout(Some(Duration::from_millis(250)))?;
    sock.set_write_timeout(Some(Duration::from_millis(250)))?;
    let mut conn=ServerConnection::new(cfg.clone()).map_err(|_|invalid("TLS configuration"))?;
    let deadline=Instant::now()+Duration::from_secs(5);
    while conn.is_handshaking()&&!stopped(c)&&Instant::now()<deadline{
        match conn.complete_io(&mut sock){Ok(_)=>{},Err(e) if temporary(&e)=>{},Err(_)=>return Ok(None)}
    }
    if conn.is_handshaking()||stopped(c){return Ok(None)}
    if conn.peer_certificates().and_then(|v|v.first()).is_none_or(|v|v.as_ref()!=client){return Ok(None)}
    Ok(Some(StreamOwned::new(conn,sock)))
}
fn session(w:StreamOwned<ServerConnection,TcpStream>,m:StreamOwned<ServerConnection,TcpStream>,c:Arc<Control>)->io::Result<()>{
    let relay_ip=w.sock.local_addr().ok().and_then(|a|match a.ip(){std::net::IpAddr::V4(ip)=>Some(ip.octets()),_=>None});
    let internet=w.conn.alpn_protocol()==Some(internet_egress::ALPN)&&m.conn.alpn_protocol()==Some(internet_egress::ALPN);
    let(a,aa)=UnixStream::pair()?;let(b,bb)=UnixStream::pair()?;
    let (packet,echo)=UnixDatagram::pair()?;packet.set_nonblocking(true)?;echo.set_nonblocking(true)?;
    let ended=Arc::new(AtomicBool::new(false));
    let worker=thread::spawn(move||bonding::forward(PacketDevice(packet),[a,b],[1,1]));
    let wc=c.clone();let we=ended.clone();let w=thread::spawn(move||lane_bridge(w,aa,wc,we));
    let mc=c.clone();let me=ended.clone();let m=thread::spawn(move||lane_bridge(m,bb,mc,me));
    let mut buf=[0u8;1500];
    let mut egress=internet.then(||internet_egress::Egress::new(relay_ip));
    while !stopped(&c)&&!worker.is_finished(){
        for _ in 0..32{
            match echo.recv(&mut buf){
                Ok(n)=>{if let Some(p)=reply(&buf[..n]){let _=echo.send(&p);}else if let Some(engine)=egress.as_mut(){engine.ingest(&buf[..n],Instant::now());}},
                Err(e) if temporary(&e)=>break,
                Err(_)=>{ended.store(true,Ordering::Release);break},
            }
        }
        if ended.load(Ordering::Acquire){break}
        if let Some(engine)=egress.as_mut(){engine.tick(Instant::now(),&echo)}
        thread::sleep(Duration::from_millis(2));
    }
    ended.store(true,Ordering::Release);
    let _=w.join();let _=m.join();let _=worker.join();
    Ok(())
}
pub(crate) fn run(id:i64,dir:&Path,host:&str)->io::Result<()>{
    let c=get(id).ok_or_else(||invalid("invalid relay reservation"))?;
    if stopped(&c){return Ok(())}
    let host:Ipv4Addr=host.parse().map_err(|_|invalid("IPv4 required"))?;
    if !relay_identity::valid_host(&host.to_string()){return Err(invalid("invalid relay address"))}
    let _=rustls::crypto::ring::default_provider().install_default();
    if !dir.exists(){
        // Identity directories are scoped to the chosen address and stored only
        // in app-private storage. The same address reuses existing pairing.
        let parent=dir.parent().ok_or_else(||invalid("identity parent"))?;
        let staging=parent.join(format!(".relay-stage-{}-{}",std::process::id(),id));
        let created=relay_identity::initialize(&staging,&host.to_string()).map_err(|_|invalid("credential generation"));
        if created.is_err(){let _=fs::remove_dir_all(&staging);return created}
        if let Err(e)=fs::rename(&staging,dir){let _=fs::remove_dir_all(&staging);return Err(e)}
    }
    let (mut cfg,client)=relay_identity::configuration(dir).map_err(|_|invalid("relay identity"))?;
    Arc::get_mut(&mut cfg).ok_or_else(||invalid("TLS config ownership"))?.alpn_protocols=vec![internet_egress::ALPN.to_vec()];
    let wifi=TcpListener::bind((host,WIFI))?;let mobile=TcpListener::bind((host,MOBILE))?;
    wifi.set_nonblocking(true)?;mobile.set_nonblocking(true)?;
    // Legacy TLS stays available if UDP is blocked; the QUIC server has its own lifecycle guard.
    let _quic=crate::quic_transport::start_server(host,cfg.clone(),client.clone()).ok();
    c.status.store(1,Ordering::Release);
    let mut first=None;let mut second=None;let mut since=Instant::now();
    while !stopped(&c){
        if first.is_none(){first=accept_one(&wifi,&cfg,&client,&c)?}
        if second.is_none(){second=accept_one(&mobile,&cfg,&client,&c)?}
        if first.is_some()&&second.is_some(){
            c.status.store(2,Ordering::Release);
            session(first.take().unwrap(),second.take().unwrap(),c.clone())?;
            c.status.store(1,Ordering::Release);since=Instant::now();
        }else if first.is_none()&&second.is_none(){since=Instant::now()}
        else if since.elapsed()>Duration::from_secs(120){first=None;second=None;since=Instant::now()}
        thread::sleep(Duration::from_millis(25));
    }
    Ok(())
}

#[cfg(test)]
mod tests{
    use super::*;
    fn packet(proto:u8,payload:&[u8])->Vec<u8>{
        let mut p=vec![0;20];p[0]=0x45;p[8]=64;p[9]=proto;
        p[12..16].copy_from_slice(&CLIENT);p[16..20].copy_from_slice(&SERVER);
        p.extend_from_slice(payload);let n=p.len()as u16;p[2..4].copy_from_slice(&n.to_be_bytes());
        let c=checksum(&p[..20]);p[10..12].copy_from_slice(&c.to_be_bytes());p
    }
    #[test]fn private_icmp_echo(){
        let mut data=vec![8,0,0,0,1,2,3,4,5];
        let c=checksum(&data);data[2..4].copy_from_slice(&c.to_be_bytes());
        let p=packet(1,&data);let r=reply(&p).unwrap();
        assert_eq!(&r[12..16],&SERVER);assert_eq!(&r[16..20],&CLIENT);
        assert_eq!(r[20],0);assert_eq!(checksum(&r[..20]),0);assert_eq!(checksum(&r[20..]),0);
        let mut wrong=p.clone();wrong[16]=8;assert!(reply(&wrong).is_none());
        let mut wrong=p;wrong[28]^=1;assert!(reply(&wrong).is_none());
    }
    #[test]fn private_udp_echo_and_rejections(){
        let p=packet(17,&[0x12,0x34,0x1b,0x5f,0,11,0,0,1,2,3]);
        let r=reply(&p).unwrap();assert_eq!(&r[20..24],&[0x1b,0x5f,0x12,0x34]);
        assert_eq!(&r[28..],&[1,2,3]);assert_eq!(udp_checksum(&SERVER,&CLIENT,&r[20..]),0);
        let mut wrong=p.clone();wrong[23]=0;assert!(reply(&wrong).is_none());
        let mut wrong=p;wrong[24]=255;assert!(reply(&wrong).is_none());
        assert!(reply(&packet(6,&[0;20])).is_none());
        assert!(reply(&[0;19]).is_none());
    }
    #[test]fn reservation_cancel_and_release(){
        let id=reserve();assert!(id>0);assert_eq!(reserve(),0);
        assert_eq!(status(id),0);stop(id);assert!(stopped(&get(id).unwrap()));
        release(id);assert_eq!(status(id),-1);
    }
    #[test]
    fn authenticated_dual_lane_echo_and_stop(){
        use base64::{Engine as _,engine::general_purpose::STANDARD};
        use rustls::{ClientConfig,ClientConnection,RootCertStore,pki_types::{CertificateDer,PrivateKeyDer,PrivatePkcs8KeyDer,ServerName}};
        let _=rustls::crypto::ring::default_provider().install_default();
        let dir=std::env::temp_dir().join(format!("nshield-embedded-test-{}-{:?}",std::process::id(),thread::current().id()));
        relay_identity::initialize(&dir,"192.0.2.1").unwrap();
        let (cfg,client)=relay_identity::configuration(&dir).unwrap();
        let profile:serde_json::Value=serde_json::from_slice(&fs::read(dir.join("android.nshield-pairing.json")).unwrap()).unwrap();
        let ca=CertificateDer::from(STANDARD.decode(profile["ca"].as_str().unwrap()).unwrap());
        let cert=CertificateDer::from(STANDARD.decode(profile["client_cert"].as_str().unwrap()).unwrap());
        let key=PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(STANDARD.decode(profile["client_key"].as_str().unwrap()).unwrap()));
        let mut roots=RootCertStore::empty();roots.add(ca.clone()).unwrap();
        let cc=Arc::new(ClientConfig::builder().with_root_certificates(roots).with_client_auth_cert(vec![cert,ca],key).unwrap());
        let control=Arc::new(Control{stop:AtomicBool::new(false),status:AtomicI32::new(0)});
        let a=TcpListener::bind("127.0.0.1:0").unwrap();let b=TcpListener::bind("127.0.0.1:0").unwrap();
        let (aa,bb)=(a.local_addr().unwrap(),b.local_addr().unwrap());
        a.set_nonblocking(true).unwrap();b.set_nonblocking(true).unwrap();
        let c=control.clone();
        let server=thread::spawn(move||{
            let deadline=Instant::now()+Duration::from_secs(10);
            let mut accept=|listener:&TcpListener|loop{
                if stopped(&c)||Instant::now()>=deadline{return None}
                if let Some(lane)=accept_one(listener,&cfg,&client,&c).unwrap(){return Some(lane)}
                thread::sleep(Duration::from_millis(10));
            };
            let w=accept(&a).expect("first TLS lane");let m=accept(&b).expect("second TLS lane");
            session(w,m,c).unwrap();
        });
        fn connect(addr:std::net::SocketAddr,config:Arc<ClientConfig>)->StreamOwned<ClientConnection,TcpStream>{
            let mut socket=TcpStream::connect_timeout(&addr,Duration::from_secs(3)).unwrap();
            socket.set_read_timeout(Some(Duration::from_secs(5))).unwrap();
            socket.set_write_timeout(Some(Duration::from_secs(5))).unwrap();
            let mut conn=ClientConnection::new(config,ServerName::try_from("192.0.2.1").unwrap()).unwrap();
            while conn.is_handshaking(){conn.complete_io(&mut socket).unwrap();}
            StreamOwned::new(conn,socket)
        }
        let result=std::panic::catch_unwind(std::panic::AssertUnwindSafe(||{
            let mut w=connect(aa,cc.clone());let mut m=connect(bb,cc);
            fn send(t:&mut impl Write,seq:u64,p:&[u8]){
                t.write_all(b"NSB1").unwrap();t.write_all(&seq.to_be_bytes()).unwrap();
                t.write_all(&(p.len()as u16).to_be_bytes()).unwrap();t.write_all(p).unwrap();t.flush().unwrap();
            }
            fn recv(t:&mut impl Read)->(u64,Vec<u8>){
                let mut h=[0u8;14];t.read_exact(&mut h).unwrap();assert_eq!(&h[..4],b"NSB1");
                let mut p=vec![0;usize::from(u16::from_be_bytes([h[12],h[13]]))];t.read_exact(&mut p).unwrap();
                (u64::from_be_bytes(h[4..12].try_into().unwrap()),p)
            }
            let p=packet(17,&[0x12,0x34,0x1b,0x5f,0,11,0,0,1,2,3]);
            let q=packet(17,&[0x12,0x35,0x1b,0x5f,0,11,0,0,4,5,6]);
            send(&mut w,0,&p);send(&mut m,1,&q);
            let first=recv(&mut w);let second=recv(&mut m);
            assert_eq!(first,(0,reply(&p).unwrap()));assert_eq!(second,(1,reply(&q).unwrap()));
            // Drop one lane, allow the server to notice, then verify the other
            // lane still carries data without opening a fresh session.
            w.sock.shutdown(Shutdown::Both).unwrap();
            thread::sleep(Duration::from_millis(300));
            send(&mut m,2,&p);assert_eq!(recv(&mut m),(2,reply(&p).unwrap()));
        }));
        control.stop.store(true,Ordering::Release);
        server.join().unwrap();
        fs::remove_dir_all(dir).unwrap();
        result.unwrap();
    }

}
