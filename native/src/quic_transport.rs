//! A bounded authenticated IPv4 packet tunnel on a single multipath QUIC
//! connection. Separate from legacy TLS lanes; no unauthenticated downgrade.
use crate::{embedded_relay, internet_egress};
use noq::{Connection,Endpoint,SendStream,RecvStream};
use std::{fs::File,io::{self,Read,Write},net::{IpAddr,Ipv4Addr,Ipv6Addr,SocketAddr,UdpSocket},os::unix::net::UnixDatagram,
    sync::{Arc,Mutex,atomic::{AtomicBool,AtomicI32,AtomicI64,Ordering}},thread,time::{Duration,Instant}};
use tokio::{sync::mpsc,time::{sleep,timeout},io::AsyncReadExt};
type Result<T>=std::result::Result<T,Box<dyn std::error::Error+Send+Sync>>;
pub const ALPN:&[u8]=b"nshield-mpquic-dual/4";
pub const PORT:u16=8443;
const HELLO:&[u8;4]=b"NQP1";
const READY:&[u8;4]=b"NQA4";
const TCP_HELLO:&[u8;4]=b"NQT1";
const TCP_READY:&[u8;4]=b"NTA1";
const MTU:usize=1280;
const QUEUE:usize=64;
fn invalid(s:&str)->io::Error{io::Error::new(io::ErrorKind::InvalidData,s)}
fn valid_packet(p:&[u8])->bool{
    p.len()<=MTU&&match p.first().map(|b|b>>4){
        Some(4)=>p.len()>=20&&usize::from(u16::from_be_bytes([p[2],p[3]]))==p.len(),
        Some(6)=>p.len()>=40&&40+usize::from(u16::from_be_bytes([p[4],p[5]]))==p.len(),
        _=>false
    }
}
fn would_block(e:&io::Error)->bool{matches!(e.kind(),io::ErrorKind::WouldBlock|io::ErrorKind::Interrupted)}
async fn cancelled(stop:&AtomicBool){while !stop.load(Ordering::Acquire){sleep(Duration::from_millis(100)).await}}
async fn send_frames(mut stream:SendStream,mut rx:mpsc::Receiver<Vec<u8>>,conn:Connection)->Result<()>{
    let mut fec=crate::udp_fec::Encoder::default();
    let mut protected=false;
    let mut sample=conn.stats();
    let mut sample_at=Instant::now();
    while let Some(p)=rx.recv().await{
        if !valid_packet(&p){continue}
        if sample_at.elapsed()>=Duration::from_secs(2){
            let now=conn.stats();
            protected=crate::udp_fec::protection(protected,now.sent_packets.saturating_sub(sample.sent_packets),now.lost_packets.saturating_sub(sample.lost_packets));
            sample=now;sample_at=Instant::now();
        }
        if let Some(max)=conn.max_datagram_size(){
            if crate::udp_fec::Encoder::fits(&p,max){
                let (data,parity)=fec.push(p,protected,max);
                // Do not congest the connection with extra queued parity.
                // UDP loss is permitted; never duplicate it via stream fallback.
                if conn.datagram_send_buffer_space()>=data.len(){let _=conn.send_datagram(data.into());}
                if let Some(parity)=parity{
                    if conn.datagram_send_buffer_space()>=parity.len(){let _=conn.send_datagram(parity.into());}
                }
                continue
            }
        }
        // Oversize packets and ICMP retain the reliable packet framing.
        stream.write_all(&(p.len() as u16).to_be_bytes()).await?;
        stream.write_all(&p).await?;
    }
    stream.finish()?;Ok(())
}
async fn recv_frames(mut stream:RecvStream,tx:mpsc::Sender<Vec<u8>>)->Result<()>{
    loop{
        let mut header=[0u8;2];stream.read_exact(&mut header).await?;
        let len=u16::from_be_bytes(header)as usize;
        if !(20..=MTU).contains(&len){return Err(invalid("packet length").into())}
        let mut p=vec![0;len];stream.read_exact(&mut p).await?;
        if !valid_packet(&p){return Err(invalid("packet framing").into())}
        tx.send(p).await.map_err(|_|io::Error::other("packet consumer stopped"))?;
    }
}
async fn recv_datagrams(conn:Connection,tx:mpsc::Sender<Vec<u8>>)->Result<()>{
    let mut fec=crate::udp_fec::Decoder::default();
    loop{
        let frame=conn.read_datagram().await?;
        for p in fec.ingest(&frame){let _=tx.try_send(p);}
    }
}
async fn relay_packets(mut incoming:mpsc::Receiver<Vec<u8>>,outgoing:mpsc::Sender<Vec<u8>>,relay_ip:Ipv4Addr)->Result<()>{
    let mut egress=internet_egress::Egress::dual_stack(Some(relay_ip.octets()));
    let (out,read)=UnixDatagram::pair()?;
    out.set_nonblocking(true)?;read.set_nonblocking(true)?;
    let mut buf=[0u8;MTU];
    loop{
        for _ in 0..32{
            match incoming.try_recv(){
                Ok(packet)=>{
                    if let Some(reply)=embedded_relay::reply(&packet){let _=outgoing.try_send(reply);}
                    else{egress.ingest(&packet,Instant::now());}
                }
                Err(mpsc::error::TryRecvError::Empty)=>break,
                Err(mpsc::error::TryRecvError::Disconnected)=>return Ok(()),
            }
        }
        egress.tick(Instant::now(),&out);
        for _ in 0..32{
            match read.recv(&mut buf){
                Ok(n)=>{let _=outgoing.try_send(buf[..n].to_vec());}
                Err(e) if would_block(&e)=>break,
                Err(e)=>return Err(e.into()),
            }
        }
        sleep(Duration::from_millis(2)).await;
    }
}
fn expected_client(conn:&Connection,cert:&[u8])->bool{
    conn.peer_identity().and_then(|p|p.downcast::<Vec<rustls::pki_types::CertificateDer<'static>>>().ok())
        .and_then(|chain|chain.first().map(|leaf|leaf.as_ref()==cert)).unwrap_or(false)
}
fn tcp_destination(header:&[u8;23],relay:Ipv4Addr)->Option<SocketAddr>{
    if &header[..4]!=TCP_HELLO{return None}
    let ip=match header[4]{
        4 if header[9..21].iter().all(|&b|b==0)=>IpAddr::V4(Ipv4Addr::new(header[5],header[6],header[7],header[8])),
        6=>{let octets:[u8;16]=header[5..21].try_into().ok()?;IpAddr::V6(Ipv6Addr::from(octets))},
        _=>return None,
    };
    let port=u16::from_be_bytes([header[21],header[22]]);
    if port==0||!internet_egress::public_ip(ip)||ip==IpAddr::V4(relay)||internet_egress::local_destination(ip){return None}
    Some(SocketAddr::new(ip,port))
}
fn tcp_header(target:SocketAddr)->[u8;23]{
    let mut header=[0u8;23];header[..4].copy_from_slice(TCP_HELLO);
    match target.ip(){
        IpAddr::V4(ip)=>{header[4]=4;header[5..9].copy_from_slice(&ip.octets());}
        IpAddr::V6(ip)=>{header[4]=6;header[5..21].copy_from_slice(&ip.octets());}
    }
    header[21..23].copy_from_slice(&target.port().to_be_bytes());header
}
async fn server_tcp(mut send:SendStream,mut recv:RecvStream,relay:Ipv4Addr)->Result<()>{
    let mut header=[0u8;23];timeout(Duration::from_secs(5),recv.read_exact(&mut header)).await??;
    let target=tcp_destination(&header,relay).ok_or_else(||invalid("TCP destination denied"))?;
    let socket=timeout(Duration::from_secs(10),tokio::net::TcpStream::connect(target)).await??;
    socket.set_nodelay(true)?;
    send.write_all(TCP_READY).await?;
    nshield_quic_lab::bridge_tcp(send,recv,socket).await?;
    Ok(())
}
async fn accept_tcp(conn:Connection,relay:Ipv4Addr)->Result<()>{
    let mut tasks=tokio::task::JoinSet::new();
    loop{
        tokio::select!{
            next=conn.accept_bi(),if tasks.len()<62=>{
                let (send,recv)=next?;
                tasks.spawn(async move{let _=server_tcp(send,recv,relay).await;});
            }
            _=tasks.join_next(),if !tasks.is_empty()=>{},
            _=conn.closed()=>return Ok(()),
        }
    }
}
/// A client-side Unix stream feeds bytes from the local smoltcp endpoint.
/// The remote relay connects to the numeric destination, then acknowledges.
/// No origin socket is opened on the Android client; app TLS stays opaque.
pub(crate) async fn open_tcp(conn:Connection,target:SocketAddr,local:tokio::net::UnixStream,state:&AtomicI32)->Result<()>{
    use tokio::io::AsyncWriteExt;
    if !internet_egress::public_ip(target.ip())||target.port()==0{return Err(invalid("TCP destination denied").into())}
    let (mut send,mut recv)=timeout(Duration::from_secs(5),conn.open_bi()).await??;
    let header=tcp_header(target);
    send.write_all(&header).await?;
    let mut reply=[0u8;4];timeout(Duration::from_secs(12),recv.read_exact(&mut reply)).await??;
    if &reply!=TCP_READY{return Err(invalid("TCP relay rejected").into())}
    state.store(1,Ordering::Release);
    let(mut rd,mut wr)=local.into_split();
    let upload=async{
        tokio::io::copy(&mut rd,&mut send).await?;
        send.finish().map_err(io::Error::other)?;
        Ok::<(),io::Error>(())
    };
    let download=async{
        tokio::io::copy(&mut recv,&mut wr).await?;wr.shutdown().await?;
        Ok::<(),io::Error>(())
    };
    tokio::try_join!(upload,download)?;Ok(())
}

async fn server_session(conn:Connection,cert:&[u8],relay_ip:Ipv4Addr,stop:&AtomicBool)->Result<()>{
    if !expected_client(&conn,cert)||!conn.is_multipath_enabled(){
        conn.close(1u32.into(),b"unauthorized");return Err(invalid("unauthorized client").into())
    }
    let (mut send,mut recv)=timeout(Duration::from_secs(15),conn.accept_bi()).await??;
    let mut hello=[0u8;4];timeout(Duration::from_secs(5),recv.read_exact(&mut hello)).await??;
    if &hello!=HELLO{return Err(invalid("tunnel protocol").into())}
    send.write_all(READY).await?;
    let (input_tx,input_rx)=mpsc::channel(QUEUE);
    let (output_tx,output_rx)=mpsc::channel(QUEUE);
    let result=tokio::select!{
        r=recv_frames(recv,input_tx.clone())=>r,
        r=recv_datagrams(conn.clone(),input_tx)=>r,
        r=send_frames(send,output_rx,conn.clone())=>r,
        r=relay_packets(input_rx,output_tx,relay_ip)=>r,
        r=accept_tcp(conn.clone(),relay_ip)=>r,
        _=cancelled(stop)=>Ok(()),
        _=conn.closed()=>Ok(()),
    };
    conn.close(0u32.into(),b"tunnel ended");result
}
/// Start the server on the already selected interface. Guard owns shutdown and
/// joins the worker on every legacy-relay exit path.
pub struct ServerGuard{stop:Arc<AtomicBool>,worker:Option<thread::JoinHandle<()>>}
impl Drop for ServerGuard{
    fn drop(&mut self){self.stop.store(true,Ordering::Release);if let Some(w)=self.worker.take(){let _=w.join();}}
}
pub fn start_server(host:Ipv4Addr,tls:Arc<rustls::ServerConfig>,expected:Vec<u8>)->Result<ServerGuard>{
    let socket=UdpSocket::bind((host,PORT))?;
    socket.set_nonblocking(true)?;
    let cfg=nshield_quic_lab::server_config_for((*tls).clone(),ALPN)?;
    let stop=Arc::new(AtomicBool::new(false));let signal=stop.clone();
    let runtime=tokio::runtime::Builder::new_current_thread().enable_all().build()?;
    let worker=thread::Builder::new().name("nshield-quic-relay".into()).spawn(move||{
        runtime.block_on(async move{
            let endpoint=match Endpoint::new(noq::EndpointConfig::default(),Some(cfg),socket,Arc::new(noq::TokioRuntime)){
                Ok(e)=>e,Err(_)=>return,
            };
            loop{
                let incoming=tokio::select!{i=endpoint.accept()=>i,_=cancelled(&signal)=>None};
                let Some(incoming)=incoming else{break};
                let connected=tokio::select!{r=timeout(Duration::from_secs(10),incoming)=>r.ok().and_then(|r|r.ok()),_=cancelled(&signal)=>None};
                if let Some(conn)=connected{
                    let _=tokio::select!{r=server_session(conn,&expected,host,&signal)=>r,_=cancelled(&signal)=>Ok(())};
                }
                if signal.load(Ordering::Acquire){break}
            }
            endpoint.close(0u32.into(),b"relay stopped");
        });
    })?;
    Ok(ServerGuard{stop,worker:Some(worker)})
}
struct ClientControl{stop:AtomicBool,status:AtomicI32,tun:Mutex<Option<File>>,traffic:Mutex<[u64;4]>,replacement:Mutex<[Option<UdpSocket>;2]>}
static NEXT:AtomicI64=AtomicI64::new(1);
static CLIENT:Mutex<Option<(i64,Arc<ClientControl>)>>=Mutex::new(None);
pub fn reserve()->i64{
    let Ok(mut g)=CLIENT.lock()else{return 0};if g.is_some(){return 0}
    let id=NEXT.fetch_add(1,Ordering::Relaxed);
    *g=Some((id,Arc::new(ClientControl{stop:AtomicBool::new(false),status:AtomicI32::new(0),tun:Mutex::new(None),traffic:Mutex::new([0;4]),replacement:Mutex::new([None,None])})));id
}
fn get(id:i64)->Option<Arc<ClientControl>>{CLIENT.lock().ok()?.as_ref().filter(|(i,_)|*i==id).map(|(_,c)|c.clone())}
pub fn stop(id:i64){if let Some(c)=get(id){c.stop.store(true,Ordering::Release)}}
pub fn status(id:i64)->i32{get(id).map_or(-1,|c|c.status.load(Ordering::Acquire))}
pub fn traffic(id:i64)->Option<[u64;4]>{let c=get(id)?;let snapshot=*c.traffic.lock().ok()?;Some(snapshot)}
pub fn replace_socket(id:i64,lane:usize,socket:UdpSocket)->bool{
    let Some(c)=get(id)else{return false};
    if lane>=2||c.stop.load(Ordering::Acquire)||c.status.load(Ordering::Acquire)<2{return false}
    if !socket.local_addr().is_ok_and(|a|a.is_ipv4()&&!a.ip().is_unspecified()){return false}
    let Ok(mut pending)=c.replacement.lock()else{return false};
    pending[lane]=Some(socket);true
}
pub fn release(id:i64){if let Ok(mut g)=CLIENT.lock(){if g.as_ref().is_some_and(|(i,_)|*i==id){*g=None}}}
pub fn attach(id:i64,tun:File)->bool{
    let Some(c)=get(id)else{return false};
    if c.stop.load(Ordering::Acquire)||c.status.load(Ordering::Acquire)!=1{return false}
    let Ok(mut g)=c.tun.lock()else{return false};
    if g.is_some(){return false}
    *g=Some(tun);true
}
async fn client_packets(mut tun:File,mut incoming:mpsc::Receiver<Vec<u8>>,outgoing:mpsc::Sender<Vec<u8>>,conn:Connection)->Result<()>{
    let mut boost=internet_egress::TcpBoost::new(conn);
    let (out,read)=UnixDatagram::pair()?;out.set_nonblocking(true)?;read.set_nonblocking(true)?;
    let mut buf=[0u8;65536];let mut pending=None;
    loop{
        // Do not discard unsent packets simply because the QUIC window is
        // full. Back-pressure the TUN instead. A bounded queue limits memory.
        if let Some(p)=pending.take(){
            match outgoing.try_send(p){
                Ok(())=>{},
                Err(mpsc::error::TrySendError::Full(p))=>pending=Some(p),
                Err(mpsc::error::TrySendError::Closed(_))=>return Ok(()),
            }
        }
        if pending.is_none(){
            for _ in 0..32{
                match tun.read(&mut buf){
                    Ok(0)=>return Err(io::Error::new(io::ErrorKind::UnexpectedEof,"TUN closed").into()),
                    Ok(n) if valid_packet(&buf[..n])=>{
                        if boost.ingest(&buf[..n],Instant::now()){continue}
                        match outgoing.try_send(buf[..n].to_vec()){
                        Ok(())=>{},
                        Err(mpsc::error::TrySendError::Full(p))=>{pending=Some(p);break},
                        Err(mpsc::error::TrySendError::Closed(_))=>return Ok(()),
                        }
                    },
                    Ok(_)=>{},
                    Err(e) if would_block(&e)=>break,
                    Err(e)=>return Err(e.into()),
                }
            }
        }
        boost.tick(Instant::now(),&out);
        for _ in 0..32{
            match read.recv(&mut buf){
                Ok(n)=>match tun.write(&buf[..n]){Ok(w) if w==n=>{},Ok(_)=>return Err(invalid("partial TCP TUN write").into()),Err(e) if would_block(&e)=>{},Err(e)=>return Err(e.into())},
                Err(e) if would_block(&e)=>break,
                Err(e)=>return Err(e.into()),
            }
        }
        for _ in 0..32{
            match incoming.try_recv(){
                Ok(p)=>match tun.write(&p){Ok(n) if n==p.len()=>{},Ok(_)=>return Err(invalid("partial TUN write").into()),Err(e) if would_block(&e)=>{},Err(e)=>return Err(e.into())},
                Err(mpsc::error::TryRecvError::Empty)=>break,
                Err(mpsc::error::TryRecvError::Disconnected)=>return Ok(()),
            }
        }
        sleep(Duration::from_millis(2)).await;
    }
}
/// Reopen a closed path on its original protected socket when reachable.
/// A new IP/network handle requires a new Android socket.
async fn monitor_paths(conn:Connection,remote:SocketAddr,mut ips:[std::net::IpAddr;2],sockets:nshield_quic_lab::dual_socket::SocketControl,initial:noq::Path,second:noq::Path,c:Arc<ClientControl>)->Result<()>{
    let mut paths=[Some(initial),Some(second)];
    let mut totals=[0u64;4];
    let mut previous=[[0u64;2];2];
    let mut next_retry=[Instant::now();2];
    loop{
        let replacement={let mut pending=c.replacement.lock().map_err(|_|invalid("socket replacement state"))?;std::mem::take(&mut *pending)};
        for (i,socket) in replacement.into_iter().enumerate(){
            if let Some(socket)=socket{
                if let Ok(address)=sockets.replace(i,socket){
                    // Keep the connection and TCP streams; retire only this
                    // lane's obsolete path, then validate a new source IP.
                    if let Some(path)=paths[i].take(){
                        let stats=path.stats();let current=[stats.udp_tx.bytes,stats.udp_rx.bytes];
                        for d in 0..2{totals[2*i+d]=totals[2*i+d].saturating_add(current[d].saturating_sub(previous[i][d]));}
                        let _=path.close();
                    }
                    ips[i]=address.ip();previous[i]=[0;2];next_retry[i]=Instant::now();
                }
            }
        }
        for i in 0..2{
            if let Some(path)=paths[i].as_ref(){
                let stats=path.stats();
                let current=[stats.udp_tx.bytes,stats.udp_rx.bytes];
                for d in 0..2{
                    totals[2*i+d]=totals[2*i+d].saturating_add(current[d].saturating_sub(previous[i][d]));
                }
                previous[i]=current;
                if path.status().is_err(){paths[i]=None;previous[i]=[0;2]}
            }
        }
        if let Ok(mut snapshot)=c.traffic.lock(){*snapshot=totals}
        c.status.store(if paths.iter().all(Option::is_some){2}else{3},Ordering::Release);
        for i in 0..2{
            if paths[i].is_none()&&Instant::now()>=next_retry[i]{
                next_retry[i]=Instant::now()+Duration::from_secs(5);
                if let Ok(Ok(path))=timeout(Duration::from_secs(3),
                    conn.open_path_ensure(noq::FourTuple::new(remote,Some(ips[i])),noq::PathStatus::Available)).await{
                    paths[i]=Some(path);
                }
            }
        }
        sleep(Duration::from_secs(1)).await;
    }
}

pub fn run_client(id:i64,sockets:[UdpSocket;2],remote:SocketAddr,host:String,tls:rustls::ClientConfig)->Result<()>{
    let c=get(id).ok_or_else(||invalid("client reservation"))?;
    let ips=[sockets[0].local_addr()?.ip(),sockets[1].local_addr()?.ip()];
    let runtime=tokio::runtime::Builder::new_current_thread().enable_all().build()?;
    runtime.block_on(async move{
        let cfg=nshield_quic_lab::client_config_for(tls,ALPN)?;
        let (endpoint,socket_control)=nshield_quic_lab::dual_socket::replaceable_endpoint(sockets)?;
        endpoint.set_default_client_config(cfg);
        let result=tokio::select!{
            result=async{
                let conn=timeout(Duration::from_secs(8),endpoint.connect(remote,&host)?).await??;
                timeout(Duration::from_secs(5),conn.handshake_confirmed()).await??;
                let first=conn.path(noq::PathId::ZERO).ok_or_else(||invalid("initial QUIC path missing"))?;
                let second=nshield_quic_lab::add_path(&conn,remote,ips[1]).await?;
                let (mut send,mut recv)=conn.open_bi().await?;
                send.write_all(HELLO).await?;
                let mut ready=[0u8;4];timeout(Duration::from_secs(5),recv.read_exact(&mut ready)).await??;
                if &ready!=READY{return Err(invalid("relay capability").into())}
                c.status.store(1,Ordering::Release);
                let tun=timeout(Duration::from_secs(15),async{
                    loop{
                        if let Some(tun)=c.tun.lock().map_err(|_|invalid("TUN state"))?.take(){return Ok::<File,io::Error>(tun)}
                        sleep(Duration::from_millis(20)).await;
                    }
                }).await??;
                c.status.store(2,Ordering::Release);
                let (input_tx,input_rx)=mpsc::channel(QUEUE);
                let (output_tx,output_rx)=mpsc::channel(QUEUE);
                let r=tokio::select!{
                    r=recv_frames(recv,input_tx.clone())=>r,
        r=recv_datagrams(conn.clone(),input_tx)=>r,
                    r=send_frames(send,output_rx,conn.clone())=>r,
                    r=client_packets(tun,input_rx,output_tx,conn.clone())=>r,
                    r=monitor_paths(conn.clone(),remote,ips,socket_control,first,second,c.clone())=>r,
                    _=conn.closed()=>Err(io::Error::other("QUIC tunnel ended").into()),
                };
                conn.close(0u32.into(),b"client ended");r
            }=>result,
            _=cancelled(&c.stop)=>Ok(()),
        };
        endpoint.close(0u32.into(),b"client stopped");result
    })
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn rejects_invalid_framing(){
        let mut p=vec![0;20];p[0]=0x45;p[3]=20;assert!(valid_packet(&p));
        p[3]=19;assert!(!valid_packet(&p));p[3]=20;p[0]=0x65;assert!(!valid_packet(&p));
    }
    #[test]fn tcp_relay_destination_policy(){
        let relay=Ipv4Addr::new(192,0,2,1);
        for addr in ["1.1.1.1:443","[2606:4700:4700::1111]:443"]{
            let target=addr.parse().unwrap();assert_eq!(tcp_destination(&tcp_header(target),relay),Some(target));
        }
        for addr in ["127.0.0.1:443","[::1]:443","[fd77::1]:443","8.8.8.8:0","192.0.2.1:443"]{
            assert!(tcp_destination(&tcp_header(addr.parse().unwrap()),relay).is_none());
        }

    }
    #[test]fn client_reservation_lifecycle(){
        let id=reserve();assert!(id>0);assert_eq!(reserve(),0);assert_eq!(status(id),0);
        assert!(!attach(id,File::open("/dev/null").unwrap()));stop(id);release(id);assert_eq!(status(id),-1);
    }
}
