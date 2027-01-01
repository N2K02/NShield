//! Bounded userspace IPv4 TCP termination and connected UDP egress for a
//! mutually authenticated single client. No kernel forwarding, raw sockets
//! or unrestricted access to private/LAN/metadata destinations.
use smoltcp::{iface::{Config,Interface,SocketSet,SocketHandle},phy::{Device,DeviceCapabilities,Medium,RxToken,TxToken},
    socket::tcp, time::Instant as SmolInstant, wire::{HardwareAddress,IpAddress,IpCidr}};
use socket2::{Domain,Protocol,Socket,Type};
use std::{collections::{HashMap,VecDeque},hash::{BuildHasher,Hasher},io::{self,Read,Write},
    net::{IpAddr,Ipv4Addr,Ipv6Addr,SocketAddr,TcpStream,UdpSocket,Shutdown},os::unix::net::{UnixDatagram,UnixStream},
    sync::{Arc,atomic::{AtomicI32,Ordering}},
    time::{Duration,Instant}};
const CLIENT:[u8;4]=[10,77,0,2];
const CLIENT6:Ipv6Addr=Ipv6Addr::new(0xfd77,0,0,0,0,0,0,2);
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
pub(crate) fn public_ip(ip:IpAddr)->bool{
    match ip{
        IpAddr::V4(v)=>public(v.octets()),
        IpAddr::V6(v)=>{
            // Only global unicast, not mapped, NAT64, ULA, link-local,
            // documentation, transition or special-purpose space.
            let s=v.segments();
            s[0]&0xe000==0x2000&&!(s[0]==0x2001&&(s[1]<0x200||s[1]==0xdb8))
                &&s[0]!=0x2002&&s[0]!=0x3fff
        }
    }
}
pub(crate) fn local_destination(ip:IpAddr)->bool{
    // Do not permit a paired client to use this relay to access its own
    // globally addressed local services. Fail closed if enumeration fails.
    let mut list: *mut libc::ifaddrs=std::ptr::null_mut();
    if unsafe{libc::getifaddrs(&mut list)}!=0{return true}
    let mut cursor=list;let mut found=false;
    while !cursor.is_null(){
        let addr=unsafe{(*cursor).ifa_addr};
        if !addr.is_null(){
            let family=unsafe{(*addr).sa_family} as i32;
            let value=match family{
                libc::AF_INET=>Some(IpAddr::V4(Ipv4Addr::from(unsafe{(*(addr as *const libc::sockaddr_in)).sin_addr.s_addr}.to_ne_bytes()))),
                libc::AF_INET6=>Some(IpAddr::V6(Ipv6Addr::from(unsafe{(*(addr as *const libc::sockaddr_in6)).sin6_addr.s6_addr}))),
                _=>None,
            };
            if value==Some(ip){found=true;break}
        }
        cursor=unsafe{(*cursor).ifa_next};
    }
    unsafe{libc::freeifaddrs(list)};found
}
fn transport_sum(src:IpAddr,dst:IpAddr,proto:u8,data:&[u8])->u16{
    match (src,dst){
        (IpAddr::V4(s),IpAddr::V4(d))=>transport_checksum(s.octets(),d.octets(),proto,data),
        (IpAddr::V6(s),IpAddr::V6(d))=>{
            let mut b=Vec::with_capacity(data.len()+40);
            b.extend_from_slice(&s.octets());b.extend_from_slice(&d.octets());
            b.extend_from_slice(&(data.len() as u32).to_be_bytes());
            b.extend_from_slice(&[0,0,0,proto]);b.extend_from_slice(data);checksum(&b)
        }
        _=>1
    }
}
#[derive(Clone,Copy,Debug,Eq,PartialEq,Hash)]
struct Flow{dst:IpAddr,source:u16,port:u16}
impl Flow{
    fn addr(self)->SocketAddr{SocketAddr::new(self.dst,self.port)}
    fn client(self)->IpAddr{if self.dst.is_ipv4(){Ipv4Addr::from(CLIENT).into()}else{CLIENT6.into()}}
}
fn header(p:&[u8])->Option<(u8,usize,IpAddr,IpAddr)>{
    if p.len()>MTU{return None}
    match p.first()?>>4{
        4 if p.len()>=20&&p[0]==0x45&&checksum(&p[..20])==0
            &&usize::from(u16::from_be_bytes([p[2],p[3]]))==p.len()
            &&u16::from_be_bytes([p[6],p[7]])&0x3fff==0=>{
                let s:[u8;4]=p[12..16].try_into().ok()?;let d:[u8;4]=p[16..20].try_into().ok()?;
                Some((p[9],20,Ipv4Addr::from(s).into(),Ipv4Addr::from(d).into()))
            }
        6 if p.len()>=40&&40+usize::from(u16::from_be_bytes([p[4],p[5]]))==p.len()=>{
                // Direct TCP/UDP only. Extension headers and fragmentation
                // are rejected instead of accidentally bypassing policy.
                let s:[u8;16]=p[8..24].try_into().ok()?;let d:[u8;16]=p[24..40].try_into().ok()?;
                Some((p[6],40,Ipv6Addr::from(s).into(),Ipv6Addr::from(d).into()))
            }
        _=>None,
    }
}
fn parse(p:&[u8])->Option<(u8,Flow,usize)>{
    let (proto,offset,src,dst)=header(p)?;
    if !public_ip(dst){return None}
    let data=p.get(offset..)?;
    if data.len()<8{return None}
    let flow=Flow{dst,source:u16::from_be_bytes([data[0],data[1]]),port:u16::from_be_bytes([data[2],data[3]])};
    if src!=flow.client()||flow.source==0||flow.port==0{return None}
    match proto{
        6 if data.len()>=20&&usize::from(data[12]>>4)*4>=20&&usize::from(data[12]>>4)*4<=data.len()
            &&transport_sum(src,dst,6,data)==0=>Some((6,flow,offset)),
        17 if usize::from(u16::from_be_bytes([data[4],data[5]]))==data.len()
            &&((src.is_ipv4()&&data[6..8]==[0,0])||(data[6..8]!=[0,0]&&transport_sum(src,dst,17,data)==0))=>Some((17,flow,offset)),
        _=>None,
    }
}
fn udp_reply(f:Flow,data:&[u8])->Option<Vec<u8>>{
    let offset=if f.dst.is_ipv4(){20}else{40};
    if data.len()>MTU-offset-8{return None}
    let mut p=vec![0;offset+8];let length=(data.len()+8)as u16;
    match f.dst{
        IpAddr::V4(v)=>{
            p[0]=0x45;p[8]=64;p[9]=17;p[12..16].copy_from_slice(&v.octets());p[16..20].copy_from_slice(&CLIENT);
            p[2..4].copy_from_slice(&(length+20).to_be_bytes());
            let c=checksum(&p[..20]);p[10..12].copy_from_slice(&c.to_be_bytes());
        }
        IpAddr::V6(v)=>{
            p[0]=0x60;p[6]=17;p[7]=64;p[4..6].copy_from_slice(&length.to_be_bytes());
            p[8..24].copy_from_slice(&v.octets());p[24..40].copy_from_slice(&CLIENT6.octets());
        }
    }
    p[offset..offset+2].copy_from_slice(&f.port.to_be_bytes());
    p[offset+2..offset+4].copy_from_slice(&f.source.to_be_bytes());
    p[offset+4..offset+6].copy_from_slice(&length.to_be_bytes());p.extend_from_slice(data);
    let c=transport_sum(f.dst,f.client(),17,&p[offset..]);
    p[offset+6..offset+8].copy_from_slice(&(if c==0{65535}else{c}).to_be_bytes());Some(p)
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
    let s=Socket::new(if addr.is_ipv4(){Domain::IPV4}else{Domain::IPV6},Type::STREAM,Some(Protocol::TCP))?;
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
        let addr=IpAddress::from(f.dst);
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
pub(crate) struct Egress{tcp:HashMap<Flow,TcpFlow>,udp:HashMap<Flow,UdpFlow>,started:Instant,relay_ip:Option<[u8;4]>,dual_stack:bool}
impl Egress{
    pub(crate) fn new(relay_ip:Option<[u8;4]>)->Self{Self{tcp:HashMap::new(),udp:HashMap::new(),started:Instant::now(),relay_ip,dual_stack:false}}
    pub(crate) fn dual_stack(relay_ip:Option<[u8;4]>)->Self{Self{dual_stack:true,..Self::new(relay_ip)}}
    fn timestamp(&self,now:Instant)->SmolInstant{SmolInstant::from_millis(now.saturating_duration_since(self.started).as_millis().min(i64::MAX as u128)as i64)}
    pub(crate) fn ingest(&mut self,p:&[u8],now:Instant){
        let Some((proto,f,offset))=parse(p)else{return};
        if (!self.dual_stack&&f.dst.is_ipv6())||self.relay_ip.map(|v|IpAddr::V4(v.into()))==Some(f.dst){return}
        let t=self.timestamp(now);
        if proto==6{
            if !self.tcp.contains_key(&f){
                if self.tcp.len()>=MAX_TCP||p[offset+13]&0x17!=0x02||local_destination(f.dst){return}
                if let Ok(flow)=TcpFlow::new(f,now,t){self.tcp.insert(f,flow);}else{return}
            }
            if let Some(flow)=self.tcp.get_mut(&f){
                if flow.dev.rx.len()<QUEUE{flow.dev.rx.push_back(p.to_vec());flow.last=now}
            }
        }else{
            if !self.udp.contains_key(&f){
                if self.udp.len()>=MAX_UDP||local_destination(f.dst){return}
                let Ok(s)=UdpSocket::bind(if f.dst.is_ipv4(){"0.0.0.0:0"}else{"[::]:0"})else{return};
                if s.set_nonblocking(true).is_err()||s.connect(f.addr()).is_err(){return}
                self.udp.insert(f,UdpFlow{socket:s,last:now});
            }
            if let Some(flow)=self.udp.get_mut(&f){if flow.socket.send(&p[offset+8..]).is_ok(){flow.last=now}}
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
        if !matches!(header(p),Some((6,_,_,_))){return false}
        let Some((6,f,offset))=parse(p)else{return true};
        let t=self.timestamp(now);
        if !self.flows.contains_key(&f){
            if self.flows.len()>=MAX_TCP-2||p[offset+13]&0x17!=0x02{return true}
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
        let f=Flow{dst:Ipv4Addr::new(1,1,1,1).into(),source:43210,port:53};
        let p=udp_reply(f,b"test").unwrap();
        assert_eq!(checksum(&p[..20]),0);assert_eq!(transport_sum(f.dst,f.client(),17,&p[20..]),0);
        assert_eq!(&p[28..],b"test");assert!(udp_reply(f,&vec![0;MTU]).is_none());
    }
    #[test]fn ipv6_udp_round_trip_and_policy(){
        let f=Flow{dst:"2606:4700:4700::1111".parse().unwrap(),source:43210,port:53};
        let mut p=udp_reply(f,b"test").unwrap();
        assert_eq!(transport_sum(f.dst,f.client(),17,&p[40..]),0);
        assert_eq!(&p[48..],b"test");
        let IpAddr::V6(dst)=f.dst else{panic!()};
        p[8..24].copy_from_slice(&CLIENT6.octets());p[24..40].copy_from_slice(&dst.octets());
        p[40..42].copy_from_slice(&f.source.to_be_bytes());p[42..44].copy_from_slice(&f.port.to_be_bytes());
        p[46..48].fill(0);
        let c=transport_sum(f.client(),f.dst,17,&p[40..]);p[46..48].copy_from_slice(&(if c==0{65535}else{c}).to_be_bytes());
        assert_eq!(parse(&p),Some((17,f,40)));
        p[46..48].fill(0);assert!(parse(&p).is_none());
        for ip in ["::1","::ffff:127.0.0.1","fd00::1","fe80::1","ff02::1","2001:db8::1","2002::1","64:ff9b::1"]{assert!(!public_ip(ip.parse().unwrap()))}
        assert!(public_ip(f.dst));
    }
    #[test]fn malformed_packets_rejected(){
        assert!(parse(&[0;28]).is_none());
        let f=Flow{dst:Ipv4Addr::new(1,1,1,1).into(),source:43210,port:53};
        let mut p=udp_reply(f,b"test").unwrap();assert!(parse(&p).is_none());
        p[12..16].copy_from_slice(&CLIENT);p[16..20].copy_from_slice(&[1,1,1,1]);
        p[26..28].fill(0);p[10..12].fill(0);let c=checksum(&p[..20]);p[10..12].copy_from_slice(&c.to_be_bytes());
        assert!(parse(&p).is_some());p[6]=0x20;assert!(parse(&p).is_none());
    }
    #[test]fn tcp_split_transfers_bytes_in_both_directions(){
        test_tcp_split("1.1.1.1".parse().unwrap());
    }
    #[test]fn ipv6_tcp_split_transfers_bytes_in_both_directions(){
        test_tcp_split("2606:4700:4700::1111".parse().unwrap());
    }
    fn test_tcp_split(destination:IpAddr){
        use std::net::TcpListener;
        let listener=TcpListener::bind("127.0.0.1:0").unwrap();
        let host=TcpStream::connect(listener.local_addr().unwrap()).unwrap();
        let (mut origin,_)=listener.accept().unwrap();
        origin.set_nonblocking(true).unwrap();host.set_nonblocking(true).unwrap();
        let f=Flow{dst:destination,source:43210,port:443};
        let now=Instant::now();let t=SmolInstant::from_millis(0);
        let mut flow=TcpFlow::with_upstream(f,now,t,host,true).unwrap();
        let (send,recv)=UnixDatagram::pair().unwrap();
        send.set_nonblocking(true).unwrap();recv.set_nonblocking(true).unwrap();
        let mut client_dev=Dev::default();
        let mut client_iface=Interface::new(Config::new(HardwareAddress::Ip),&mut client_dev,t);
        let source=IpAddress::from(f.client());
        client_iface.update_ip_addrs(|a|{let _=a.push(IpCidr::new(source,0));});
        let client_socket=tcp::Socket::new(tcp::SocketBuffer::new(vec![0;4096]),tcp::SocketBuffer::new(vec![0;4096]));
        let mut client_set=SocketSet::new(vec![]);let h=client_set.add(client_socket);
        client_set.get_mut::<tcp::Socket>(h).connect(client_iface.context(),(IpAddress::from(destination),443),43210).unwrap();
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
