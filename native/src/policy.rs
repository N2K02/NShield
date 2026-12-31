//! Candidate flow selection; not connected to a full VPN forwarding engine.
use n2k02_network_core::BoostPolicy;
#[derive(Clone,Copy,Debug,PartialEq,Eq)]pub enum Mode{Intelligent,Speed,Gaming,Streaming,Battery,Privacy,Failover}
#[derive(Clone,Copy,Debug)]pub struct Link{pub id:u64,pub cellular:bool,pub valid:bool,pub rtt:u32,pub jitter:u32,pub loss_per_mille:u16,pub kbps:u32}
pub fn choose(mode:Mode, links:&[Link], policy:BoostPolicy)->Option<u64>{
    links.iter().filter(|l|l.id!=0&&l.valid&&(!l.cellular||policy.allowed())).min_by_key(|l|{
        let penalty=u64::from(l.loss_per_mille)*30;
        let latency=u64::from(l.rtt)+u64::from(l.jitter)*2+penalty;
        let throughput=1_000_000_000/u64::from(l.kbps.max(1));
        let cost=if l.cellular{500}else{0};
        match mode{Mode::Gaming=>latency,Mode::Speed=>throughput+penalty,Mode::Streaming=>throughput+latency,Mode::Battery|Mode::Privacy|Mode::Failover=>cost+latency.min(499),Mode::Intelligent=>latency+throughput/10+cost}
    }).map(|l|l.id)
}
#[cfg(test)]mod tests{use super::*;#[test]fn opt_in(){let w=Link{id:1,cellular:false,valid:true,rtt:50,jitter:5,loss_per_mille:0,kbps:1000};let c=Link{id:2,cellular:true,rtt:10,kbps:10000,..w};assert_eq!(choose(Mode::Gaming,&[w,c],BoostPolicy::default()),Some(1));let p=BoostPolicy{opted_in:true,wifi_validated:true,cellular_validated:true,remaining_cellular_bytes:100,..Default::default()};assert_eq!(choose(Mode::Gaming,&[w,c],p),Some(2));assert_eq!(choose(Mode::Gaming,&[w,c],BoostPolicy{data_saver:true,..p}),Some(1));}}
