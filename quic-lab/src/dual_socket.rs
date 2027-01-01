//! A single QUIC endpoint backed by two independently bound physical sockets.
//! Source IP selection is strict; no silent rerouting through the other lane.
use noq::{AsyncUdpSocket, UdpSender, Runtime, TokioRuntime, Endpoint, EndpointConfig};
use noq::udp::{RecvMeta,Transmit};
use std::{io::{self,IoSliceMut},net::{IpAddr,SocketAddr,UdpSocket},num::NonZeroUsize,pin::Pin,sync::Arc,task::{Context,Poll}};

#[derive(Debug)]
struct DualSocket{
    sockets:[Box<dyn AsyncUdpSocket>;2],
    addresses:[SocketAddr;2],
    next:usize,
}
#[derive(Debug)]
struct DualSender{
    senders:[Pin<Box<dyn UdpSender>>;2],
    ips:[IpAddr;2],
}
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
    fn poll_send(mut self:Pin<&mut Self>,tx:&Transmit<'_>,cx:&mut Context<'_>)->Poll<io::Result<()>>{
        let i=match index(self.ips,tx.src_ip){Ok(i)=>i,Err(e)=>return Poll::Ready(Err(e))};
        match self.senders[i].as_mut().poll_send(tx,cx){
            // Treat physical-link disappearance as packet loss; QUIC's path
            // liveness/retransmission logic can continue on the other path.
            Poll::Ready(Err(e)) if path_unreachable(&e)=>Poll::Ready(Ok(())),
            other=>other,
        }
    }
    fn max_transmit_segments(&self)->NonZeroUsize{
        self.senders[0].max_transmit_segments().min(self.senders[1].max_transmit_segments())
    }
}
impl AsyncUdpSocket for DualSocket{
    fn create_sender(&self)->Pin<Box<dyn UdpSender>>{
        Box::pin(DualSender{senders:self.sockets.each_ref().map(|s|s.create_sender()),ips:self.addresses.map(|a|a.ip())})
    }
    fn poll_recv(&mut self,cx:&mut Context<'_>,bufs:&mut[IoSliceMut<'_>],meta:&mut[RecvMeta])->Poll<io::Result<usize>>{
        for offset in 0..2{
            let i=(self.next+offset)%2;
            match self.sockets[i].poll_recv(cx,bufs,meta){
                Poll::Ready(Ok(n))=>{
                    // The local address is also the path selector. Do not
                    // let an ancillary-data omission merge the two paths.
                    for m in meta.iter_mut().take(n){m.dst_ip=Some(self.addresses[i].ip());}
                    self.next=1-i;return Poll::Ready(Ok(n));
                }
                Poll::Ready(Err(e)) if path_unreachable(&e)=>continue,
                Poll::Ready(Err(e))=>return Poll::Ready(Err(e)),
                Poll::Pending=>{},
            }
        }
        Poll::Pending
    }
    fn local_addr(&self)->io::Result<SocketAddr>{Ok(self.addresses[0])}
    fn max_receive_segments(&self)->NonZeroUsize{
        self.sockets[0].max_receive_segments().min(self.sockets[1].max_receive_segments())
    }
    fn may_fragment(&self)->bool{self.sockets.iter().any(|s|s.may_fragment())}
}
/// Both sockets must already be bound to distinct, real local IPv4 addresses.
/// Android callers must protect and bind them to their Networks BEFORE here.
pub fn endpoint(sockets:[UdpSocket;2])->io::Result<Endpoint>{
    let [a,b]=sockets;
    let addresses=[a.local_addr()?,b.local_addr()?];
    if addresses[0].ip()==addresses[1].ip()||addresses.iter().any(|a|!a.is_ipv4()||a.ip().is_unspecified()){
        return Err(io::Error::new(io::ErrorKind::InvalidInput,"distinct explicit IPv4 addresses required"));
    }
    a.set_nonblocking(true)?;b.set_nonblocking(true)?;
    let rt=Arc::new(TokioRuntime);
    let sockets=[rt.wrap_udp_socket(a)?,rt.wrap_udp_socket(b)?];
    Endpoint::new_with_abstract_socket(EndpointConfig::default(),None,Box::new(DualSocket{sockets,addresses,next:0}),rt)
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]
    fn strict_source_selection(){
        let ips=["127.0.0.1".parse().unwrap(),"127.0.0.2".parse().unwrap()];
        assert_eq!(index(ips,None).unwrap(),0);
        assert_eq!(index(ips,Some(ips[1])).unwrap(),1);
        assert!(index(ips,Some("127.0.0.3".parse().unwrap())).is_err());
    }
}
