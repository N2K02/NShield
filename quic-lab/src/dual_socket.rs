//! One QUIC endpoint with independently bound, replaceable physical sockets.
//! Each lane owns its socket; an obsolete source IP is treated as packet loss,
//! never silently forwarded over the wrong network.
use noq::{AsyncUdpSocket,UdpSender,Runtime,TokioRuntime,Endpoint,EndpointConfig};
use noq::udp::{RecvMeta,Transmit};
use std::{io::{self,IoSliceMut},net::{IpAddr,SocketAddr,UdpSocket},num::NonZeroUsize,pin::Pin,
    sync::{Arc,Mutex},task::{Context,Poll,Waker}};
#[derive(Debug)]
struct Lane{
    socket:Box<dyn AsyncUdpSocket>,
    sender:Pin<Box<dyn UdpSender>>,
    address:SocketAddr,
}
impl Lane{
    fn new(s:UdpSocket)->io::Result<Self>{
        let address=s.local_addr()?;
        if !address.is_ipv4()||address.ip().is_unspecified(){return Err(io::Error::new(io::ErrorKind::InvalidInput,"explicit IPv4 socket required"))}
        s.set_nonblocking(true)?;
        let socket=TokioRuntime.wrap_udp_socket(s)?;
        let sender=socket.create_sender();
        Ok(Self{socket,sender,address})
    }
}
#[derive(Debug)]
struct Slots{lanes:[Lane;2],next:usize,recv_waker:Option<Waker>,send_waker:Option<Waker>}
#[derive(Clone,Debug)]
pub struct SocketControl(Arc<Mutex<Slots>>);
impl SocketControl{
    /// Must run inside the endpoint's Tokio runtime. The caller has already
    /// protected and bound the socket to the correct Android physical Network.
    pub fn replace(&self,lane:usize,socket:UdpSocket)->io::Result<SocketAddr>{
        if lane>=2{return Err(io::Error::new(io::ErrorKind::InvalidInput,"invalid lane"))}
        let new=Lane::new(socket)?;
        let address=new.address;
        let (recv,send)={
            let mut state=self.0.lock().map_err(|_|io::Error::other("socket state"))?;
            if state.lanes[1-lane].address.ip()==address.ip(){return Err(io::Error::new(io::ErrorKind::InvalidInput,"distinct path addresses required"))}
            state.lanes[lane]=new;
            (state.recv_waker.take(),state.send_waker.take())
        };
        if let Some(w)=recv{w.wake()}
        if let Some(w)=send{w.wake()}
        Ok(address)
    }
    pub fn addresses(&self)->io::Result<[SocketAddr;2]>{
        let state=self.0.lock().map_err(|_|io::Error::other("socket state"))?;
        Ok([state.lanes[0].address,state.lanes[1].address])
    }
}
#[derive(Debug)]
struct DualSocket(SocketControl);
#[derive(Debug)]
struct DualSender(SocketControl);
fn index(ips:[IpAddr;2],src:Option<IpAddr>)->io::Result<usize>{
    match src{
        None=>Ok(0),
        Some(ip) if ip.is_unspecified()=>Ok(0),
        Some(ip) if ip==ips[0]=>Ok(0),
        Some(ip) if ip==ips[1]=>Ok(1),
        _=>Err(io::Error::new(io::ErrorKind::AddrNotAvailable,"unknown QUIC source address")),
    }
}
fn path_unreachable(e:&io::Error)->bool{
    matches!(e.kind(),io::ErrorKind::NetworkUnreachable|io::ErrorKind::HostUnreachable|io::ErrorKind::NetworkDown|io::ErrorKind::AddrNotAvailable)
}
impl UdpSender for DualSender{
    fn poll_send(self:Pin<&mut Self>,tx:&Transmit<'_>,cx:&mut Context<'_>)->Poll<io::Result<()>>{
        let mut state=match self.0.0.lock(){Ok(s)=>s,Err(_)=>return Poll::Ready(Err(io::Error::other("socket state")))};
        state.send_waker=Some(cx.waker().clone());
        let ips=[state.lanes[0].address.ip(),state.lanes[1].address.ip()];
        let i=match index(ips,tx.src_ip){
            Ok(i)=>i,
            // A path's old address can still have pending retransmissions.
            // Treat those as lost while Noq validates its replacement.
            Err(_)=>return Poll::Ready(Ok(())),
        };
        match state.lanes[i].sender.as_mut().poll_send(tx,cx){
            Poll::Ready(Err(e)) if path_unreachable(&e)=>Poll::Ready(Ok(())),
            other=>other,
        }
    }
    // Stable conservative limits when a replacement socket has different
    // offload capabilities. No GSO/GRO assumptions across network changes.
    fn max_transmit_segments(&self)->NonZeroUsize{NonZeroUsize::MIN}
}
impl AsyncUdpSocket for DualSocket{
    fn create_sender(&self)->Pin<Box<dyn UdpSender>>{Box::pin(DualSender(self.0.clone()))}
    fn poll_recv(&mut self,cx:&mut Context<'_>,bufs:&mut[IoSliceMut<'_>],meta:&mut[RecvMeta])->Poll<io::Result<usize>>{
        let mut state=match self.0.0.lock(){Ok(s)=>s,Err(_)=>return Poll::Ready(Err(io::Error::other("socket state")))};
        state.recv_waker=Some(cx.waker().clone());
        for offset in 0..2{
            let i=(state.next+offset)%2;
            match state.lanes[i].socket.poll_recv(cx,bufs,meta){
                Poll::Ready(Ok(n))=>{
                    let ip=state.lanes[i].address.ip();
                    for m in meta.iter_mut().take(n){m.dst_ip=Some(ip);}
                    state.next=1-i;return Poll::Ready(Ok(n));
                }
                Poll::Ready(Err(e)) if path_unreachable(&e)=>continue,
                Poll::Ready(Err(e))=>return Poll::Ready(Err(e)),
                Poll::Pending=>{},
            }
        }
        Poll::Pending
    }
    fn local_addr(&self)->io::Result<SocketAddr>{Ok(self.0.addresses()?[0])}
    fn max_receive_segments(&self)->NonZeroUsize{
        self.0.0.lock().map(|s|s.lanes[0].socket.max_receive_segments().min(s.lanes[1].socket.max_receive_segments())).unwrap_or(NonZeroUsize::MIN)
    }
    fn may_fragment(&self)->bool{true}
}
pub fn replaceable_endpoint(sockets:[UdpSocket;2])->io::Result<(Endpoint,SocketControl)>{
    let [a,b]=sockets;let a=Lane::new(a)?;let b=Lane::new(b)?;
    if a.address.ip()==b.address.ip(){return Err(io::Error::new(io::ErrorKind::InvalidInput,"distinct path addresses required"))}
    let control=SocketControl(Arc::new(Mutex::new(Slots{lanes:[a,b],next:0,recv_waker:None,send_waker:None})));
    let endpoint=Endpoint::new_with_abstract_socket(EndpointConfig::default(),None,Box::new(DualSocket(control.clone())),Arc::new(TokioRuntime))?;
    Ok((endpoint,control))
}
pub fn endpoint(sockets:[UdpSocket;2])->io::Result<Endpoint>{Ok(replaceable_endpoint(sockets)?.0)}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn strict_source_selection(){
        let ips=["127.0.0.1".parse().unwrap(),"127.0.0.2".parse().unwrap()];
        assert_eq!(index(ips,None).unwrap(),0);assert_eq!(index(ips,Some(ips[1])).unwrap(),1);
        assert!(index(ips,Some("127.0.0.3".parse().unwrap())).is_err());
    }
    #[tokio::test]async fn replacement_keeps_other_lane_and_rejects_duplicates(){
        let(_endpoint,control)=replaceable_endpoint([UdpSocket::bind("127.0.0.1:0").unwrap(),UdpSocket::bind("127.0.0.2:0").unwrap()]).unwrap();
        let old=control.addresses().unwrap();
        let new=control.replace(0,UdpSocket::bind("127.0.0.3:0").unwrap()).unwrap();
        assert_eq!(control.addresses().unwrap(),[new,old[1]]);
        assert!(control.replace(0,UdpSocket::bind("127.0.0.2:0").unwrap()).is_err());
        assert_eq!(control.addresses().unwrap(),[new,old[1]]);
    }
}
