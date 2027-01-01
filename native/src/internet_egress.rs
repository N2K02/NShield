//! Bounded userspace IPv4 TCP termination and connected UDP egress for a
//! mutually authenticated single client. No kernel forwarding, raw sockets
//! or unrestricted access to private/LAN/metadata destinations.
use smoltcp::{iface::{Config,Interface,SocketSet,SocketHandle},phy::{Device,DeviceCapabilities,Medium,RxToken,TxToken},
    socket::tcp, time::Instant as SmolInstant, wire::{HardwareAddress,IpAddress,IpCidr}};
use socket2::{Domain,Protocol,Socket,Type};
use std::{collections::{HashMap,VecDeque},hash::{BuildHasher,Hasher},io::{self,Read,Write},
    net::{Ipv4Addr,SocketAddr,SocketAddrV4,TcpStream,UdpSocket,Shutdown},os::unix::net::{UnixDatagram,UnixStream},
    sync::{Arc,atomic::{AtomicI32,Ordering}},
    time::{Duration,Instant}};
const CLIENT:[u8;4]=[10,77,0,2];
const MAX_TCP:usize=64;
const MAX_UDP:usize=128;
const BUFFER:usize=32768;
const QUEUE:usize=32;
const MTU:usize=1280;
pub(crate) const ALPN:&[u8]=b"nshield-ipv4/1";

pub(crate) fn public(ip:[u8;4])->bool{
    let [a,b,c,_]=ip;
    // Block local, shared NAT, multicast, reserved, special-use and
    // documentation prefixes. Public-IP traffic only, including public DNS.
    !(a==0||a==10||a==127||a>=224||a==169&&b==254||a==172&&(16..=31).contains(&b)
      ||a==192&&(b==168||b==0&&(c==0||c==2)||b==88&&c==99)
      ||a==100&&(64..=127).contains(&b)||a==198&&(b==18||b==19||b==51&&c==100)
      ||a==203&&b==0&&c==113)
}
fn checksum(p:&[u8])->u16{
    let mut s=0u32;
    for v in p.chunks(2){s+=u32::from(u16::from_be_bytes([v[0],*v.get(1).unwrap_or(&0)]))}
    while s>>16!=0{s=(s&65535)+(s>>16)} !(s as u16)
}
fn transport_checksum(src:[u8;4],dst:[u8;4],proto:u8,data:&[u8])->u16{
    let mut b=Vec::with_capacity(data.len()+12);
    b.extend_from_slice(&src);b.extend_from_slice(&dst);b.extend_from_slice(&[0,proto]);
    b.extend_from_slice(&(data.len()as u16).to_be_bytes());b.extend_from_slice(data);checksum(&b)
}
#[derive(Clone,Copy,Debug,Eq,PartialEq,Hash)]
struct Flow{dst:[u8;4],source:u16,port:u16}
impl Flow{fn addr(self)->SocketAddr{SocketAddrV4::new(Ipv4Addr::from(self.dst),self.port).into()}}
fn parse(p:&[u8])->Option<(u8,Flow)>{
    if p.len()<28||p.len()>MTU||p[0]!=0x45||p[12..16]!=CLIENT||checksum(&p[..20])!=0
        ||usize::from(u16::from_be_bytes([p[2],p[3]]))!=p.len()
        ||u16::from_be_bytes([p[6],p[7]])&0x3fff!=0{return None}
    let dst=p[16..20].try_into().ok()?;
    if !public(dst){return None}
    let flow=Flow{dst,source:u16::from_be_bytes([p[20],p[21]]),port:u16::from_be_bytes([p[22],p[23]])};
    if flow.source==0||flow.port==0{return None}
    match p[9]{
        6 if p.len()>=40&&usize::from(p[32]>>4)*4>=20&&20+usize::from(p[32]>>4)*4<=p.len()
            &&transport_checksum(CLIENT,dst,6,&p[20..])==0=>Some((6,flow)),
        17 if usize::from(u16::from_be_bytes([p[24],p[25]]))==p.len()-20
            &&(p[26..28]==[0,0]||transport_checksum(CLIENT,dst,17,&p[20..])==0)=>Some((17,flow)),
        _=>None
    }
}
fn udp_reply(f:Flow,data:&[u8])->Option<Vec<u8>>{
    if data.len()>MTU-28{return None}
    let mut p=vec![0;28];p[0]=0x45;p[8]=64;p[9]=17;
    p[12..16].copy_from_slice(&f.dst);p[16..20].copy_from_slice(&CLIENT);
    p[20..22].copy_from_slice(&f.port.to_be_bytes());p[22..24].copy_from_slice(&f.source.to_be_bytes());
    p.extend_from_slice(data);let n=p.len()as u16;p[2..4].copy_from_slice(&n.to_be_bytes());
    p[24..26].copy_from_slice(&(n-20).to_be_bytes());
    let c=transport_checksum(f.dst,CLIENT,17,&p[20..]);p[26..28].copy_from_slice(&(if c==0{65535}else{c}).to_be_bytes());
    let c=checksum(&p[..20]);p[10..12].copy_from_slice(&c.to_be_bytes());Some(p)
}
#[derive(Default)]
struct Dev{rx:VecDeque<Vec<u8>>,tx:VecDeque<Vec<u8>>}
struct Rx(Vec<u8>);
struct Tx<'a>(&'a mut VecDeque<Vec<u8>>);
impl RxToken for Rx{fn consume<R,F:FnOnce(&[u8])->R>(self,f:F)->R{f(&self.0)}}
impl TxToken for Tx<'_>{fn consume<R,F:FnOnce(&mut[u8])->R>(self,len:usize,f:F)->R{
    let mut p=vec![0;len];let r=f(&mut p);if self.0.len()<QUEUE{self.0.push_back(p)}r
}}
impl Device for Dev{
    type RxToken<'a>=Rx;
    type TxToken<'a>=Tx<'a>;
    fn receive(&mut self,_:SmolInstant)->Option<(Rx,Tx<'_>)>{
        if self.tx.len()>=QUEUE{return None}
        self.rx.pop_front().map(|p|(Rx(p),Tx(&mut self.tx)))
    }
    fn transmit(&mut self,_:SmolInstant)->Option<Tx<'_>>{if self.tx.len()<QUEUE{Some(Tx(&mut self.tx))}else{None}}
    fn capabilities(&self)->DeviceCapabilities{
        let mut c=DeviceCapabilities::default();c.medium=Medium::Ip;c.max_transmission_unit=MTU;c
    }
}
fn nonblocking_tcp(addr:SocketAddr)->io::Result<(TcpStream,bool)>{
    let s=Socket::new(Domain::IPV4,Type::STREAM,Some(Protocol::TCP))?;
    s.set_nonblocking(true)?;
    let ready=match s.connect(&addr.into()){
        Ok(())=>true,
        Err(e) if e.raw_os_error()==Some(libc::EINPROGRESS)||e.kind()==io::ErrorKind::WouldBlock=>false,
        Err(e)=>return Err(e),
    };
    let tcp:TcpStream=s.into();
    tcp.set_nodelay(true)?;
    Ok((tcp,ready))
}
// Both legacy TCP egress and the client-side QUIC split use the same
// smoltcp termination, bounded buffers and half-close handling.
enum Upstream{
    Tcp(TcpStream),
    Quic{socket:UnixStream,state:Arc<AtomicI32>,task:tokio::task::JoinHandle<()>},
}
impl Read for Upstream{
    fn read(&mut self,b:&mut[u8])->io::Result<usize>{match self{Self::Tcp(s)=>s.read(b),Self::Quic{socket,..}=>socket.read(b)}}
}
impl Write for Upstream{
    fn write(&mut self,b:&[u8])->io::Result<usize>{match self{Self::Tcp(s)=>s.write(b),Self::Quic{socket,..}=>socket.write(b)}}
    fn flush(&mut self)->io::Result<()>{Ok(())}
}
impl Upstream{
    fn ready(&self)->io::Result<bool>{
        match self{
            Self::Tcp(s)=>match s.take_error()?{Some(e)=>Err(e),None=>Ok(s.peer_addr().is_ok())},
            Self::Quic{state,..}=>match state.load(Ordering::Acquire){1=>Ok(true),0=>Ok(false),_=>Err(io::Error::other("QUIC upstream rejected"))},
        }
    }
    fn shutdown(&self,how:Shutdown)->io::Result<()>{
        match self{Self::Tcp(s)=>s.shutdown(how),Self::Quic{socket,..}=>socket.shutdown(how)}
    }
}
impl Drop for Upstream{
    fn drop(&mut self){if let Self::Quic{task,..}=self{task.abort()}}
}
struct TcpFlow{
    dev:Dev,iface:Interface,sockets:SocketSet<'static>,handle:SocketHandle,up:Upstream,connected:bool,
    created:Instant,last:Instant,write_closed:bool,read_closed:bool,down:Vec<u8>,offset:usize,
}
impl TcpFlow{
    fn new(f:Flow,now:Instant,t:SmolInstant)->io::Result<Self>{
        let (up,connected)=nonblocking_tcp(f.addr())?;
        Self::with_upstream(f,now,t,up,connected)
    }
    fn with_upstream(f:Flow,now:Instant,t:SmolInstant,up:TcpStream,connected:bool)->io::Result<Self>{
        Self::with_backend(f,now,t,Upstream::Tcp(up),connected)
    }
    fn with_backend(f:Flow,now:Instant,t:SmolInstant,up:Upstream,connected:bool)->io::Result<Self>{
        let mut dev=Dev::default();
        let mut config=Config::new(HardwareAddress::Ip);
        config.random_seed=std::collections::hash_map::RandomState::new().build_hasher().finish();
        let mut iface=Interface::new(config,&mut dev,t);
        let [a,b,c,d]=f.dst;let addr=IpAddress::v4(a,b,c,d);
        // A per-flow virtual interface owns the destination address. A
        // default route via the virtual peer permits return packets to CLIENT.
        iface.update_ip_addrs(|addrs|{let _=addrs.push(IpCidr::new(addr,0));});
        let mut socket=tcp::Socket::new(tcp::SocketBuffer::new(vec![0;BUFFER]),tcp::SocketBuffer::new(vec![0;BUFFER]));
        socket.set_congestion_control(tcp::CongestionControl::Cubic);
        socket.set_timeout(Some(smoltcp::time::Duration::from_secs(60)));
        socket.listen((addr,f.port)).map_err(|_|io::Error::other("TCP listen"))?;
        let mut sockets=SocketSet::new(vec![]);let handle=sockets.add(socket);
        Ok(Self{dev,iface,sockets,handle,up,connected,created:now,last:now,write_closed:false,read_closed:false,down:Vec::new(),offset:0})
    }
    fn tick(&mut self,now:Instant,t:SmolInstant,out:&UnixDatagram)->bool{
        self.iface.poll(t,&mut self.dev,&mut self.sockets);
        {
            let s=self.sockets.get_mut::<tcp::Socket>(self.handle);
            if !self.connected{
                match self.up.ready(){
                    Ok(true)=>self.connected=true,
                    Ok(false) if now.duration_since(self.created)<=Duration::from_secs(15)=>{},
                    _=>s.abort(),
                }
            }
            if self.connected{
                if s.can_recv()&&!self.write_closed{
                    // Only dequeue bytes actually accepted by the kernel.
                    let mut failed=false;
                    let n=s.recv(|buf|match self.up.write(buf){
                        Ok(n)=>(n,n),
                        Err(e) if e.kind()==io::ErrorKind::WouldBlock||e.kind()==io::ErrorKind::Interrupted=>(0,0),
                        Err(_)=>{failed=true;(0,0)}
                    }).unwrap_or(0);
                    if failed{s.abort()}
                    if n>0{self.last=now}
                }
                if !s.may_recv()&&matches!(s.state(),tcp::State::CloseWait|tcp::State::Closing|tcp::State::LastAck|tcp::State::TimeWait)&&!self.write_closed{
                    let _=self.up.shutdown(Shutdown::Write);self.write_closed=true;
                }
                if s.can_send(){
                    if self.offset==self.down.len()&&!self.read_closed{
                        self.down.resize(8192,0);
                        match self.up.read(&mut self.down){
                            Ok(0)=>{self.down.clear();self.read_closed=true},
                            Ok(n)=>{self.down.truncate(n);self.last=now},
                            Err(e) if e.kind()==io::ErrorKind::WouldBlock||e.kind()==io::ErrorKind::Interrupted=>self.down.clear(),
                            Err(_)=>{self.down.clear();s.abort()},
                        }
                        self.offset=0;
                    }
                    if self.offset<self.down.len(){
                        self.offset+=s.send_slice(&self.down[self.offset..]).unwrap_or(0);
                    }
                    if self.read_closed&&self.offset==self.down.len(){s.close()}
                }
            }
            if now.duration_since(self.last)>Duration::from_secs(180){s.abort()}
        }
        self.iface.poll(t,&mut self.dev,&mut self.sockets);
        while let Some(p)=self.dev.tx.front(){
            if out.send(p).is_err(){break}
            self.dev.tx.pop_front();
        }
        self.sockets.get::<tcp::Socket>(self.handle).is_open()||!self.dev.tx.is_empty()
    }
}
struct UdpFlow{socket:UdpSocket,last:Instant}
pub(crate) struct Egress{tcp:HashMap<Flow,TcpFlow>,udp:HashMap<Flow,UdpFlow>,started:Instant,relay_ip:Option<[u8;4]>}
impl Egress{
    pub(crate) fn new(relay_ip:Option<[u8;4]>)->Self{Self{tcp:HashMap::new(),udp:HashMap::new(),started:Instant::now(),relay_ip}}
    fn timestamp(&self,now:Instant)->SmolInstant{SmolInstant::from_millis(now.saturating_duration_since(self.started).as_millis().min(i64::MAX as u128)as i64)}
    pub(crate) fn ingest(&mut self,p:&[u8],now:Instant){
        let Some((proto,f))=parse(p)else{return};
        if self.relay_ip==Some(f.dst){return}
        let t=self.timestamp(now);
        if proto==6{
            if !self.tcp.contains_key(&f){
                if self.tcp.len()>=MAX_TCP||p[33]&0x17!=0x02{return}
                if let Ok(flow)=TcpFlow::new(f,now,t){self.tcp.insert(f,flow);}else{return}
            }
            if let Some(flow)=self.tcp.get_mut(&f){
                if flow.dev.rx.len()<QUEUE{flow.dev.rx.push_back(p.to_vec());flow.last=now}
            }
        }else{
            if !self.udp.contains_key(&f){
                if self.udp.len()>=MAX_UDP{return}
                let Ok(s)=UdpSocket::bind("0.0.0.0:0")else{return};
                if s.set_nonblocking(true).is_err()||s.connect(f.addr()).is_err(){return}
                self.udp.insert(f,UdpFlow{socket:s,last:now});
            }
            if let Some(flow)=self.udp.get_mut(&f){if flow.socket.send(&p[28..]).is_ok(){flow.last=now}}
        }
    }
    pub(crate) fn tick(&mut self,now:Instant,out:&UnixDatagram){
        let t=self.timestamp(now);
        self.tcp.retain(|_,flow|flow.tick(now,t,out));
        let mut buf=[0;65536];
        self.udp.retain(|key,flow|{
            for _ in 0..8{
                match flow.socket.recv(&mut buf){
                    Ok(n)=>{flow.last=now;if let Some(p)=udp_reply(*key,&buf[..n]){let _=out.send(&p);}},
                    Err(e) if e.kind()==io::ErrorKind::WouldBlock||e.kind()==io::ErrorKind::Interrupted=>break,
                    Err(_)=>return false,
                }
            }
            now.duration_since(flow.last)<Duration::from_secs(60)
        });
    }
}
/// Client-side TCP Boost: each approved TCP flow gets a separate reliable
/// QUIC byte stream over the same multipath connection. Raw TCP packets do
/// not traverse the packet tunnel; UDP continues through the packet stream.
pub(crate) struct TcpBoost{
    flows:HashMap<Flow,TcpFlow>,started:Instant,connection:noq::Connection,
}
impl TcpBoost{
    pub(crate) fn new(connection:noq::Connection)->Self{Self{flows:HashMap::new(),started:Instant::now(),connection}}
    fn timestamp(&self,now:Instant)->SmolInstant{SmolInstant::from_millis(now.saturating_duration_since(self.started).as_millis().min(i64::MAX as u128)as i64)}
    /// Return true for every IPv4 TCP packet, even rejected packets. They
    /// must not be accidentally sent through a second transport.
    pub(crate) fn ingest(&mut self,p:&[u8],now:Instant)->bool{
        if p.get(9)!=Some(&6){return false}
        let Some((6,f))=parse(p)else{return true};
        let t=self.timestamp(now);
        if !self.flows.contains_key(&f){
            if self.flows.len()>=MAX_TCP-2||p[33]&0x17!=0x02{return true}
            let Ok((local,remote))=UnixStream::pair()else{return true};
            if local.set_nonblocking(true).is_err()||remote.set_nonblocking(true).is_err(){return true}
            let Ok(remote)=tokio::net::UnixStream::from_std(remote)else{return true};
            let state=Arc::new(AtomicI32::new(0));let signal=state.clone();let conn=self.connection.clone();
            let task=tokio::spawn(async move{
                if crate::quic_transport::open_tcp(conn,f.addr(),remote,&signal).await.is_err(){signal.store(-1,Ordering::Release);}
            });
            let up=Upstream::Quic{socket:local,state,task};
            if let Ok(flow)=TcpFlow::with_backend(f,now,t,up,false){self.flows.insert(f,flow);}else{return true}
        }
        if let Some(flow)=self.flows.get_mut(&f){
            if flow.dev.rx.len()<QUEUE{flow.dev.rx.push_back(p.to_vec());flow.last=now}
        }
        true
    }
    pub(crate) fn tick(&mut self,now:Instant,out:&UnixDatagram){
        let t=self.timestamp(now);self.flows.retain(|_,flow|flow.tick(now,t,out));
    }
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn destination_policy(){
        for ip in [[10,0,0,1],[192,168,0,1],[127,0,0,1],[169,254,169,254],[100,64,0,1],[172,31,0,1],[224,0,0,1],[198,51,100,1],[0,1,2,3]]{assert!(!public(ip))}
        assert!(public([1,1,1,1]));assert!(public([8,8,8,8]));
    }
    #[test]fn udp_reply_has_valid_checksums_and_ports(){
        let f=Flow{dst:[1,1,1,1],source:43210,port:53};
        let p=udp_reply(f,b"test").unwrap();
        assert_eq!(checksum(&p[..20]),0);assert_eq!(transport_checksum(f.dst,CLIENT,17,&p[20..]),0);
        assert_eq!(&p[28..],b"test");assert!(udp_reply(f,&vec![0;MTU]).is_none());
    }
    #[test]fn malformed_packets_rejected(){
        assert!(parse(&[0;28]).is_none());
        let f=Flow{dst:[1,1,1,1],source:43210,port:53};
        let mut p=udp_reply(f,b"test").unwrap();assert!(parse(&p).is_none());
        p[12..16].copy_from_slice(&CLIENT);p[16..20].copy_from_slice(&f.dst);
        p[26..28].fill(0);p[10..12].fill(0);let c=checksum(&p[..20]);p[10..12].copy_from_slice(&c.to_be_bytes());
        assert!(parse(&p).is_some());p[6]=0x20;assert!(parse(&p).is_none());
    }
    #[test]fn tcp_split_transfers_bytes_in_both_directions(){
        use std::net::TcpListener;
        let listener=TcpListener::bind("127.0.0.1:0").unwrap();
        let host=TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (mut origin,_)=listener.accept().unwrap();
        origin.set_nonblocking(true).unwrap();host.set_nonblocking(true).unwrap();
        let f=Flow{dst:[1,1,1,1],source:43210,port:443};
        let now=Instant::now();let t=SmolInstant::from_millis(0);
        let mut flow=TcpFlow::with_upstream(f,now,t,host,true).unwrap();
        let (send,recv)=UnixDatagram::pair().unwrap();
        send.set_nonblocking(true).unwrap();recv.set_nonblocking(true).unwrap();
        let mut client_dev=Dev::default();
        let mut client_iface=Interface::new(Config::new(HardwareAddress::Ip),&mut client_dev,t);
        let source=IpAddress::v4(10,77,0,2);
        client_iface.update_ip_addrs(|a|{let _=a.push(IpCidr::new(source,0));});
        let client_socket=tcp::Socket::new(tcp::SocketBuffer::new(vec![0;4096]),tcp::SocketBuffer::new(vec![0;4096]));
        let mut client_set=SocketSet::new(vec![]);let h=client_set.add(client_socket);
        client_set.get_mut::<tcp::Socket>(h).connect(client_iface.context(),(IpAddress::v4(1,1,1,1),443),43210).unwrap();
        let mut written=false;let mut got=Vec::new();let mut upstream=Vec::new();let mut returned=0;
        let mut buf=[0;2048];
        for tick in 0..1000i64{
            let t=SmolInstant::from_millis(tick*5);
            let real=now+Duration::from_millis((tick*5)as u64);
            client_iface.poll(t,&mut client_dev,&mut client_set);
            while let Some(p)=client_dev.tx.pop_front(){flow.dev.rx.push_back(p)}
            assert!(flow.tick(real,t,&send));
            while let Ok(n)=recv.recv(&mut buf){client_dev.rx.push_back(buf[..n].to_vec());}
            let c=client_set.get_mut::<tcp::Socket>(h);
            if c.can_send()&&!written{assert_eq!(c.send_slice(b"request").unwrap(),7);written=true;}
            if c.can_recv(){let n=c.recv_slice(&mut buf).unwrap();got.extend_from_slice(&buf[..n]);}
            if let Ok(n)=origin.read(&mut buf){upstream.extend_from_slice(&buf[..n]);}
            if upstream==b"request"&&returned<8{
                if let Ok(n)=origin.write(&b"response"[returned..]){returned+=n}
            }
            if got==b"response"{break}
            std::thread::sleep(Duration::from_millis(1));
        }
        assert_eq!(upstream,b"request");assert_eq!(got,b"response");
    }

}
