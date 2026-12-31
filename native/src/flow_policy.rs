use std::net::IpAddr;
#[derive(Clone,Copy,Debug,Default)]
pub struct Links {pub wifi:u64,pub mobile:u64,pub wifi_kbps:u32,pub mobile_kbps:u32}
pub fn local_destination(ip:IpAddr)->bool{
    match ip {
        IpAddr::V4(a)=>a.is_private()||a.is_link_local()||a.is_loopback()||a.is_multicast()||a.is_unspecified()||a.is_broadcast(),
        IpAddr::V6(a)=>a.is_unique_local()||a.is_unicast_link_local()||a.is_loopback()||a.is_multicast()||a.is_unspecified(),
    }
}
/// Returns candidate handles, ordered by link estimates. Flow count, not measured
/// bandwidth. Once connected, never move a flow to another link.
pub fn candidates(l:Links,ticket:u64,ip:IpAddr)->[u64;2]{
    if local_destination(ip){return [l.wifi,0]}
    if l.wifi==0{return [l.mobile,0]}
    if l.mobile==0{return [l.wifi,0]}
    let (w,m)=if l.wifi_kbps==0||l.mobile_kbps==0{(1,1)}else{(l.wifi_kbps as u64,l.mobile_kbps as u64)};
    // Permute tickets to interleave choices rather than long bursts.
    let share=((1000*w)/(w+m)).clamp(1,999);
    if ticket.wrapping_mul(613)%1000<share{[l.wifi,l.mobile]}else{[l.mobile,l.wifi]}
}
#[cfg(test)]mod tests{
    use super::*;
    #[test]fn weighted(){let l=Links{wifi:1,mobile:2,wifi_kbps:300,mobile_kbps:200};assert_eq!((0..1000).filter(|i|candidates(l,*i,"1.1.1.1".parse().unwrap())[0]==1).count(),600);}
    #[test]fn failover_and_lan(){let l=Links{wifi:1,mobile:2,..Default::default()};assert_eq!(candidates(l,100,"192.168.1.1".parse().unwrap()),[1,0]);assert_eq!(candidates(Links{wifi:0,..l},0,"192.168.1.1".parse().unwrap()),[0,0]);assert_eq!(candidates(Links{wifi:0,..l},0,"8.8.8.8".parse().unwrap()),[2,0]);assert_eq!(candidates(l,0,"fd00::1".parse().unwrap()),[1,0]);}
}
