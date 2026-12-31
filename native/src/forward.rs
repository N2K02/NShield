//! Experimental Android local forwarding. Android VPN includes this process for health checks;
//! every outbound socket is also protected and bound before connecting.
//! No remote relay, payload logging or TLS interception.
use crate::flow_policy::{Links,Quality,candidates,effective_capacity};
use futures::{SinkExt,StreamExt};
use jni::{JNIEnv,JavaVM,objects::GlobalRef};
use std::{collections::HashMap,io,net::SocketAddr,os::fd::{AsRawFd,FromRawFd,OwnedFd},sync::{Arc,Mutex,OnceLock,atomic::{AtomicU64,Ordering}},time::{Duration,Instant}};
use tokio::{io::{AsyncRead,AsyncReadExt,AsyncWrite,AsyncWriteExt,unix::AsyncFd},net::{TcpSocket,TcpStream,UdpSocket},sync::{mpsc,Semaphore},time::timeout};
use tokio_util::sync::CancellationToken;

#[link(name="android")]
extern "C" {fn android_setsocknetwork(network:u64,fd:libc::c_int)->libc::c_int;}
fn bad()->io::Error{io::Error::other("forwarding operation unavailable")}
const MTU:usize=1500;
const UDP_MAX:usize=256;
const TCP_MAX:usize=256;
struct Session{
    id:i64,links:Mutex<Links>,cancel:CancellationToken,ticket:AtomicU64,
    wifi:Arc<LinkStats>,mobile:Arc<LinkStats>,flows:AtomicU64,failed:AtomicU64,
}
#[derive(Default)]
struct LinkStats {
    up:AtomicU64,down:AtomicU64,active:AtomicU64,connect_ms:AtomicU64,failures:AtomicU64,
}
impl LinkStats{
    fn quality(&self)->Quality{
        Quality{active:self.active.load(Ordering::Relaxed),connect_ms:self.connect_ms.load(Ordering::Relaxed),failures:self.failures.load(Ordering::Relaxed)}
    }
    fn connected(&self,ms:u64){
        let old=self.connect_ms.load(Ordering::Relaxed);
        self.connect_ms.store(if old==0{ms.max(1)}else{(old*3+ms.max(1))/4},Ordering::Relaxed);
        self.failures.store(0,Ordering::Relaxed);
    }
    fn failure(&self){let _=self.failures.fetch_update(Ordering::Relaxed,Ordering::Relaxed,|n|Some((n+1).min(5)));}
    fn sum(&self)->u64{self.up.load(Ordering::Relaxed).saturating_add(self.down.load(Ordering::Relaxed))}
    fn add(&self,n:usize,up:bool){(if up{&self.up}else{&self.down}).fetch_add(n as u64,Ordering::Relaxed);}
}
struct FlowLease(Arc<LinkStats>);
impl FlowLease{
    fn new(stats:Arc<LinkStats>)->Self{stats.active.fetch_add(1,Ordering::Relaxed);Self(stats)}
}
impl Drop for FlowLease{fn drop(&mut self){self.0.active.fetch_sub(1,Ordering::Relaxed);}}
static CURRENT:OnceLock<Mutex<Option<Arc<Session>>>>=OnceLock::new();
fn current()->&'static Mutex<Option<Arc<Session>>>{CURRENT.get_or_init(||Mutex::new(None))}
fn find(id:i64)->Option<Arc<Session>>{current().lock().ok()?.as_ref().filter(|s|s.id==id).cloned()}
pub fn prepare(id:i64)->bool{
    let Ok(mut c)=current().lock()else{return false};
    if let Some(old)=c.take(){old.cancel.cancel();}
    *c=Some(Arc::new(Session{id,links:Mutex::new(Links::default()),cancel:CancellationToken::new(),ticket:AtomicU64::new(0),wifi:Arc::new(LinkStats::default()),mobile:Arc::new(LinkStats::default()),flows:AtomicU64::new(0),failed:AtomicU64::new(0)}));true
}
pub fn update(id:i64,w:i64,m:i64,wk:i32,mk:i32){
    if let Some(s)=find(id){if let Ok(mut l)=s.links.lock(){*l=Links{wifi:w as u64,mobile:m as u64,wifi_kbps:wk.max(0)as u32,mobile_kbps:mk.max(0)as u32};}}
}
pub fn stop(id:i64){if let Some(s)=find(id){s.cancel.cancel();}}
pub fn stats(id:i64)->[i64;13]{find(id).map(|s|{
    let v=|a:&AtomicU64|a.load(Ordering::Relaxed).min(i64::MAX as u64)as i64;
    [s.wifi.sum().min(i64::MAX as u64)as i64,s.mobile.sum().min(i64::MAX as u64)as i64,v(&s.flows),
    v(&s.wifi.down),v(&s.wifi.up),v(&s.mobile.down),v(&s.mobile.up),v(&s.wifi.active),v(&s.mobile.active),
    v(&s.wifi.connect_ms),v(&s.mobile.connect_ms),v(&s.failed),v(&s.wifi.failures)+v(&s.mobile.failures)]
}).unwrap_or_default()}
struct Protector{vm:JavaVM,service:GlobalRef}
impl Protector{
    fn protect(&self,fd:i32,handle:u64)->io::Result<()>{
        if handle==0{return Err(bad());}
        let mut e=self.vm.attach_current_thread().map_err(|_|bad())?;
        let result=e.call_method(self.service.as_obj(),"protect","(I)Z",&[jni::objects::JValue::Int(fd)]).and_then(|v|v.z());
        if e.exception_check().unwrap_or(false){let _=e.exception_clear();return Err(bad());}
        if !result.unwrap_or(false){return Err(bad());}
        if unsafe{android_setsocknetwork(handle,fd)}!=0{return Err(io::Error::last_os_error());}
        Ok(())
    }
}
impl Session{
    fn routes(&self,dst:SocketAddr)->[u64;2]{
        let mut l=self.links.lock().map(|x|*x).unwrap_or_default();
        l.wifi_kbps=effective_capacity(l.wifi_kbps,self.wifi.quality());
        l.mobile_kbps=effective_capacity(l.mobile_kbps,self.mobile.quality());
        candidates(l,self.ticket.fetch_add(1,Ordering::Relaxed),dst.ip())
    }
    fn metrics(&self,h:u64)->Option<Arc<LinkStats>>{
        let l=self.links.lock().ok()?;
        if h!=0&&h==l.wifi{Some(self.wifi.clone())}else if h!=0&&h==l.mobile{Some(self.mobile.clone())}else{None}
    }
    fn valid(&self,h:u64)->bool{self.links.lock().map(|l|h!=0&&(h==l.wifi||h==l.mobile)).unwrap_or(false)}
}
async fn connect_tcp(s:&Session,p:&Protector,dst:SocketAddr)->io::Result<(TcpStream,u64,FlowLease)>{
    for h in s.routes(dst){
        if !s.valid(h){continue;}
        let Some(metrics)=s.metrics(h)else{continue};let lease=FlowLease::new(metrics.clone());let started=Instant::now();
        let sock=match if dst.is_ipv4(){TcpSocket::new_v4()}else{TcpSocket::new_v6()}{Ok(s)=>s,Err(_)=>{metrics.failure();continue}};
        if p.protect(sock.as_raw_fd(),h).is_err(){metrics.failure();continue;}
        let _=sock.set_nodelay(true);
        if let Ok(Ok(stream))=timeout(Duration::from_secs(6),sock.connect(dst)).await{
            if s.valid(h){metrics.connected(started.elapsed().as_millis().min(60_000)as u64);return Ok((stream,h,lease));}
        }
        metrics.failure();
    }s.failed.fetch_add(1,Ordering::Relaxed);Err(bad())
}
async fn connect_udp(s:&Session,p:&Protector,dst:SocketAddr)->io::Result<(UdpSocket,u64,FlowLease)>{
    for h in s.routes(dst){
        if !s.valid(h){continue;}
        let Some(metrics)=s.metrics(h)else{continue};let lease=FlowLease::new(metrics.clone());
        let domain=if dst.is_ipv4(){socket2::Domain::IPV4}else{socket2::Domain::IPV6};
        let sock=match socket2::Socket::new(domain,socket2::Type::DGRAM,Some(socket2::Protocol::UDP)){Ok(s)=>s,Err(_)=>{metrics.failure();continue}};
        if p.protect(sock.as_raw_fd(),h).is_err(){metrics.failure();continue;}
        if sock.set_nonblocking(true).is_err(){metrics.failure();continue;}
        let Ok(udp)=UdpSocket::from_std(sock.into())else{metrics.failure();continue};
        if udp.connect(dst).await.is_ok()&&s.valid(h){return Ok((udp,h,lease));}
        metrics.failure();
    }s.failed.fetch_add(1,Ordering::Relaxed);Err(bad())
}
async fn pump<R:AsyncRead+Unpin,W:AsyncWrite+Unpin>(mut r:R,mut w:W,metrics:&LinkStats,up:bool)->io::Result<()>{
    let mut b=vec![0;16*1024];
    loop{let n=r.read(&mut b).await?;if n==0{w.shutdown().await?;return Ok(());}
        w.write_all(&b[..n]).await?;metrics.add(n,up);}
}
async fn tun_read(t:&AsyncFd<OwnedFd>,b:&mut[u8])->io::Result<usize>{
    loop{let mut ready=t.readable().await?;match ready.try_io(|inner|{
        let n=unsafe{libc::read(inner.get_ref().as_raw_fd(),b.as_mut_ptr().cast(),b.len())};
        if n<0{Err(io::Error::last_os_error())}else{Ok(n as usize)}
    }){Ok(Err(e)) if e.kind()==io::ErrorKind::Interrupted=>continue,Ok(r)=>return r,Err(_)=>continue}}
}
async fn tun_write(t:&AsyncFd<OwnedFd>,b:&[u8])->io::Result<()>{
    loop{let mut ready=t.writable().await?;match ready.try_io(|inner|{
        let n=unsafe{libc::write(inner.get_ref().as_raw_fd(),b.as_ptr().cast(),b.len())};
        if n<0{Err(io::Error::last_os_error())}else if n as usize!=b.len(){Err(io::Error::other("partial TUN write"))}else{Ok(())}
    }){Ok(Err(e)) if e.kind()==io::ErrorKind::Interrupted=>continue,Ok(r)=>return r,Err(_)=>continue}}
}
async fn run(fd:OwnedFd,s:Arc<Session>,p:Arc<Protector>)->io::Result<()>{
    let tun=Arc::new(AsyncFd::new(fd)?);
    let (stack,runner,udp,tcp)=netstack_smoltcp::StackBuilder::default().enable_tcp(true).enable_udp(true).enable_icmp(false).mtu(MTU).stack_buffer_size(512).tcp_buffer_size(512).udp_buffer_size(256).build()?;
    let mut tcp=tcp.ok_or_else(bad)?;let (mut ur,mut uw)=udp.ok_or_else(bad)?.split();
    let runner=runner.ok_or_else(bad)?;
    let (mut sink,mut stream)=stack.split();
    let (rtx,mut rrx)=mpsc::channel::<(Vec<u8>,SocketAddr,SocketAddr)>(256);
    let t=tun.clone();
    let ingress=async move{let mut b=vec![0;MTU];loop{
        let n=tun_read(&t,&mut b).await?;if n==0{return Err::<(),_>(bad());}
        if let Err(e)=sink.send(b[..n].to_vec()).await{if e.kind()!=io::ErrorKind::InvalidInput{return Err(e);}}
    }};
    let egress=async move{while let Some(pkt)=stream.next().await{let pkt=pkt?;if pkt.len()<=MTU{tun_write(&tun,&pkt).await?;}}Err::<(),_>(bad())};
    let tcp_s=s.clone();let tcp_p=p.clone();
    let tcp_loop=async move{
        let permits=Arc::new(Semaphore::new(TCP_MAX));
        while let Some((mut client,_src,dst))=tcp.next().await{
            let Ok(permit)=permits.clone().try_acquire_owned()else{continue};
            let s=tcp_s.clone();let p=tcp_p.clone();
            tokio::spawn(async move{
                let _permit=permit;
                if let Ok((mut remote,h,lease))=connect_tcp(&s,&p,dst).await{
                    s.flows.fetch_add(1,Ordering::Relaxed);
                    let (cr,cw)=tokio::io::split(&mut client);let (rr,rw)=remote.split();
                    let relay=async{tokio::try_join!(pump(cr,rw,&lease.0,true),pump(rr,cw,&lease.0,false))};
                    let invalid=async{while s.valid(h){tokio::time::sleep(Duration::from_secs(2)).await;}};
                    tokio::select!{_=s.cancel.cancelled()=>{},_=invalid=>{},_=relay=>{}}
                }
            });
        }Err::<(),_>(bad())
    };
    let udp_s=s.clone();let udp_p=p.clone();
    let udp_loop=async move{
        let mut flows:HashMap<(SocketAddr,SocketAddr),mpsc::Sender<Vec<u8>>>=HashMap::new();
        while let Some((data,src,dst))=ur.next().await{
            let key=(src,dst);
            if let Some(tx)=flows.get(&key){
                match tx.try_send(data.clone()){Ok(())=>continue,Err(mpsc::error::TrySendError::Full(_))=>continue,Err(mpsc::error::TrySendError::Closed(_))=>{}}
            }
            flows.retain(|_,tx|!tx.is_closed());
            if flows.len()>=UDP_MAX{continue;}
            let (tx,mut rx)=mpsc::channel::<Vec<u8>>(32);if tx.try_send(data).is_err(){continue;}
            flows.insert(key,tx);
            let s=udp_s.clone();let p=udp_p.clone();let out=rtx.clone();
            tokio::spawn(async move{
                let Ok((sock,h,lease))=connect_udp(&s,&p,dst).await else{return};
                s.flows.fetch_add(1,Ordering::Relaxed);
                let mut b=vec![0;MTU+1];
                loop{
                    if !s.valid(h){break;}
                    let step=timeout(Duration::from_secs(90),async{
                        tokio::select!{
                            data=rx.recv()=>{let Some(data)=data else{return Err(bad())};let n=sock.send(&data).await?;lease.0.add(n,true);},
                            result=sock.recv(&mut b)=>{let n=result?;lease.0.add(n,false);let overhead=if dst.is_ipv4(){28}else{48};if n<=MTU-overhead{out.send((b[..n].to_vec(),dst,src)).await.map_err(|_|bad())?;}}
                        }Ok::<(),io::Error>(())
                    }).await;
                    if !matches!(step,Ok(Ok(()))){break;}
                }
            });
        }Err::<(),_>(bad())
    };
    let udp_reply=async move{while let Some(msg)=rrx.recv().await{uw.send(msg).await?;}Err::<(),_>(bad())};
    // Dropping the single-thread runtime cancels all child tasks and closes sockets.
    tokio::select!{_=s.cancel.cancelled()=>Ok(()),r=ingress=>r,r=egress=>r,r=tcp_loop=>r,r=udp_loop=>r,r=udp_reply=>r,_=runner=>Err(bad())}
}
pub fn start(env:&mut JNIEnv,service:jni::objects::JObject,fd:i32,id:i64)->i32{
    let Some(s)=find(id)else{return -1};if s.cancel.is_cancelled(){return -1;}
    let Ok(vm)=env.get_java_vm()else{return -1};let Ok(service)=env.new_global_ref(service)else{return -1};
    let copy=unsafe{libc::fcntl(fd,libc::F_DUPFD_CLOEXEC,0)};if copy<0{return -1;}
    let owned=unsafe{OwnedFd::from_raw_fd(copy)};
    let Ok(rt)=tokio::runtime::Builder::new_current_thread().enable_all().build()else{return -1};
    let result=rt.block_on(run(owned,s.clone(),Arc::new(Protector{vm,service})));
    s.cancel.cancel();drop(rt);if result.is_ok(){0}else{-1}
}
