//! Private in-process planning worker. No TCP listener, proxy, VPN,
//! third-party transport SDK, external relay, or payload access.
//! The bounded worker owns planning and passive capacity learning.
use std::sync::{Mutex,mpsc::{self,SyncSender}};
use std::thread::{self,JoinHandle};
use std::time::Duration;

const MAX_KBPS:u32=10_000_000;
const TTL:i64=300_000;
const MAX_GAP:i64=6_000;
#[derive(Clone,Copy,Default,Debug)]
struct Evidence {
    handle:i64, last:i64, candidate:[u32;2], count:[u8;2],
    floor:[u32;2], learned_at:[i64;2],
}
impl Evidence {
    fn observe(&mut self,handle:i64,now:i64,elapsed:i64,bytes:[i64;2]){
        if handle==0||now<0||!(500..=5000).contains(&elapsed)||bytes.iter().any(|b|*b<0){self.count=[0;2];return;}
        if self.handle!=handle||now<self.last{*self=Self{handle,..Self::default()};}
        if now==self.last&&(self.last!=0||self.count!=[0;2]){return;}
        if now-self.last>MAX_GAP{self.count=[0;2];}
        self.last=now;
        for i in 0..2{
            // Actual observed goodput is a lower bound, never proof of max capacity.
            let rate=((bytes[i] as u128*8)/(elapsed as u128)).min(MAX_KBPS as u128) as u32;
            if rate<64{self.count[i]=0;continue;}
            if self.count[i]==0{self.candidate[i]=rate;}else{self.candidate[i]=self.candidate[i].min(rate);}
            self.count[i]+=1;
            if self.count[i]==3{
                let fresh=now-self.learned_at[i]<=TTL;
                // A weaker observation cannot keep a previous peak alive.
                // Once the peak expires, the new sustained lower bound may replace it.
                if !fresh || self.candidate[i]>=self.floor[i] {
                    self.floor[i]=self.candidate[i];
                    self.learned_at[i]=now;
                }
                self.count[i]=0;
            }
        }
    }
    fn measured(&self,handle:i64,now:i64)->[u32;2]{
        if handle==0||handle!=self.handle||now<self.last{return [0;2]}
        let mut out=[0;2];for i in 0..2{if self.floor[i]>0&&now>=self.learned_at[i]&&now-self.learned_at[i]<=180_000{out[i]=self.floor[i];}}out
    }
    fn weights(&self,handle:i64,now:i64,base:[u32;2])->[u32;2]{
        let mut out=base;
        if handle==0||handle!=self.handle||now<self.last{return out;}
        for i in 0..2{
            if now>=self.learned_at[i]&&now-self.learned_at[i]<=TTL{
                // Never reduce a link's capacity just because it is idle.
                out[i]=out[i].max(self.floor[i]);
            }
        }
        out
    }
}
#[derive(Default)]
struct History{wifi:Evidence,mobile:Evidence}
impl History{
    fn observe(&mut self,handles:[i64;2],now:i64,elapsed:i64,bytes:[i64;4]){
        if handles[0]==handles[1]||handles.contains(&0){
            self.wifi.count=[0;2];self.mobile.count=[0;2];return;
        }
        self.wifi.observe(handles[0],now,elapsed,[bytes[0],bytes[1]]);
        self.mobile.observe(handles[1],now,elapsed,[bytes[2],bytes[3]]);
    }
    fn measured(&self,handles:[i64;2],now:i64)->[u32;4]{
        if handles[0]==handles[1]||handles.contains(&0){return [0;4]}
        let w=self.wifi.measured(handles[0],now);let m=self.mobile.measured(handles[1],now);[w[0],w[1],m[0],m[1]]
    }
    fn weights(&self,handles:[i64;2],now:i64,base:[u32;4])->[u32;4]{
        if handles[0]==handles[1]||handles.contains(&0){return base;}
        let w=self.wifi.weights(handles[0],now,[base[0],base[1]]);
        let m=self.mobile.weights(handles[1],now,[base[2],base[3]]);
        [w[0],w[1],m[0],m[1]]
    }
}
pub enum Plan{
    Count(Vec<i32>,Vec<i32>,u32,u32),
    Weighted(Vec<i32>,Vec<i64>,Vec<i32>,u32,u32),
    Directional(Vec<i32>,Vec<i64>,Vec<i64>,Vec<i32>,[u32;4]),
    DirectionalProtected(Vec<i32>,Vec<i64>,Vec<i64>,Vec<i32>,Vec<i32>,[u32;4]),
    Live(Vec<i32>,Vec<i64>,Vec<i64>,Vec<i32>,Vec<i32>,[u32;4]),
}
impl Plan{
    fn run(self)->Vec<i32>{
        match self{
            Self::Count(ids,fixed,w,m)=>crate::distribution::plan(ids,&fixed,w,m),
            Self::Weighted(ids,weights,fixed,w,m)=>crate::adaptive::plan(&ids,&weights,&fixed,w,m),
            Self::Directional(ids,rx,tx,fixed,c)=>crate::adaptive::directional(&ids,&rx,&tx,&fixed,c[0],c[1],c[2],c[3]),
            Self::DirectionalProtected(ids,rx,tx,fixed,protected,c)=>crate::adaptive::directional_protected(&ids,&rx,&tx,&fixed,&protected,c),
            Self::Live(ids,rx,tx,mobile,locked,c)=>vec![crate::live_allocation::choose(&ids,&rx,&tx,&mobile,&locked,c)],
        }
    }
}
enum Request{
    Observe([i64;2],i64,i64,[i64;4]),
    Weights([i64;2],i64,[u32;4],SyncSender<[u32;4]>),
    Plan(Plan,SyncSender<Vec<i32>>),
    Measured([i64;2],i64,SyncSender<[u32;4]>),
}
struct Worker{tx:SyncSender<Request>,join:JoinHandle<History>}
static WORKER:Mutex<Option<Worker>>=Mutex::new(None);
static HISTORY:Mutex<Option<History>>=Mutex::new(None);
fn launch(history:History)->std::io::Result<Worker>{
    let (tx,rx)=mpsc::sync_channel(8);
    let join=thread::Builder::new().name("nshield-local-engine".into()).spawn(move||{
        let mut h=history;
        while let Ok(req)=rx.recv(){
            match req{
                Request::Observe(handles,now,elapsed,bytes)=>h.observe(handles,now,elapsed,bytes),
                Request::Weights(handles,now,base,reply)=>{let _=reply.send(h.weights(handles,now,base));}
                Request::Plan(plan,reply)=>{let _=reply.send(plan.run());}
                Request::Measured(handles,now,reply)=>{let _=reply.send(h.measured(handles,now));}
            }
        }
        h
    })?;
    Ok(Worker{tx,join})
}
pub fn start()->bool{
    let Ok(mut worker)=WORKER.lock()else{return false};
    if worker.is_some(){return true;}
    let history=HISTORY.lock().ok().and_then(|mut h|h.take()).unwrap_or_default();
    match launch(history){Ok(s)=>{*worker=Some(s);true},Err(_)=>false}
}
pub fn stop(){
    // Lock through join so an older worker cannot replace a newer history.
    let Ok(mut worker)=WORKER.lock()else{return};
    if let Some(s)=worker.take(){
        drop(s.tx);
        if let Ok(h)=s.join.join(){if let Ok(mut saved)=HISTORY.lock(){*saved=Some(h);}}
    }
}
fn submit(req:Request)->bool{
    let Ok(worker)=WORKER.lock()else{return false};
    worker.as_ref().is_some_and(|s|s.tx.try_send(req).is_ok())
}
pub fn observe(handles:[i64;2],now:i64,elapsed:i64,bytes:[i64;4]){
    // Never block the Android sampling thread; a busy worker may drop telemetry.
    if let Ok(worker)=WORKER.try_lock(){
        if let Some(s)=worker.as_ref(){
            let _=s.tx.try_send(Request::Observe(handles,now,elapsed,bytes));
        }
    }
}
pub fn weights(handles:[i64;2],now:i64,base:[u32;4])->[u32;4]{
    let (tx,rx)=mpsc::sync_channel(1);
    if !submit(Request::Weights(handles,now,base,tx)){return base;}
    rx.recv_timeout(Duration::from_millis(500)).unwrap_or(base)
}
pub fn plan(plan:Plan)->Option<Vec<i32>>{
    let (tx,rx)=mpsc::sync_channel(1);
    if !submit(Request::Plan(plan,tx)){return None;}
    rx.recv_timeout(Duration::from_secs(3)).ok()
}

pub fn measured(handles:[i64;2],now:i64)->[u32;4]{
    let(tx,rx)=mpsc::sync_channel(1);if !submit(Request::Measured(handles,now,tx)){return [0;4]}rx.recv_timeout(Duration::from_millis(500)).unwrap_or([0;4])
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn sustained_goodput_only_raises_weight(){
        let mut h=History::default();
        let base=[10000,3000,5000,2000];
        h.observe([1,2],1000,1000,[2_000_000,0,1_000_000,0]);
        assert_eq!(h.weights([1,2],1000,base),base);
        for now in [2000,3000]{h.observe([1,2],now,1000,[2_000_000,0,1_000_000,0]);}
        assert_eq!(h.weights([1,2],3000,base),[16000,3000,8000,2000]);
        h.observe([1,2],4000,1000,[0,0,0,0]);
        assert_eq!(h.weights([1,2],4000,base),[16000,3000,8000,2000]);
        assert_eq!(h.weights([3,4],4000,base),base);
        assert_eq!(h.weights([1,2],303001,base),base);
    }
    #[test]fn slow_traffic_does_not_refresh_stale_peak(){
        let mut h=History::default();let base=[1000;4];
        for now in [1000,2000,3000]{h.observe([1,2],now,1000,[2_000_000;4]);}
        for now in [299000,300000,301000]{h.observe([1,2],now,1000,[250_000;4]);}
        assert_eq!(h.weights([1,2],301000,base),[16000;4]);
        assert_eq!(h.weights([1,2],303001,base),base);
        for now in [304000,305000,306000]{h.observe([1,2],now,1000,[250_000;4]);}
        assert_eq!(h.weights([1,2],306000,base),[2000;4]);
    }
    #[test]fn gaps_and_invalid_samples_do_not_learn(){
        let mut h=History::default();let base=[1,1,1,1];
        for now in [1000,10000,20000]{h.observe([1,2],now,1000,[1000000;4]);}
        assert_eq!(h.weights([1,2],20000,base),base);
        h.observe([1,2],21000,0,[1000000;4]);
        h.observe([1,1],22000,1000,[1000000;4]);
        assert_eq!(h.weights([1,2],22000,base),base);
    }
    #[test]
    fn reset_breaks_only_the_affected_links_streak(){
        let mut h=History::default();
        for now in [1000,2000]{h.observe([1,2],now,1000,[1_000_000;4]);}
        h.observe([1,2],3000,1000,[-1,0,1_000_000,1_000_000]);
        h.observe([1,2],4000,1000,[1_000_000;4]);
        assert_eq!(h.measured([1,2],4000),[0,0,8000,8000]);
        h.observe([1,1],5000,1000,[1_000_000;4]);
        for now in [6000,7000]{h.observe([1,2],now,1000,[1_000_000;4]);}
        assert_eq!(h.measured([1,2],7000),[0,0,8000,8000]);
        h.observe([1,2],8000,1000,[1_000_000;4]);
        assert_eq!(h.measured([1,2],8000),[8000;4]);
    }
    #[test]
    fn replayed_zero_timestamp_never_establishes_capacity(){
        let mut h=History::default();
        for _ in 0..3{h.observe([1,2],0,1000,[1_000_000;4]);}
        assert_eq!(h.measured([1,2],0),[0;4]);
    }
    #[test]fn worker_plan_and_shutdown(){
        let s=launch(History::default()).unwrap();
        let (tx,rx)=mpsc::sync_channel(1);
        s.tx.send(Request::Plan(Plan::Count(vec![10001,10002,10003,10004],vec![],100,100),tx)).unwrap();
        assert_eq!(rx.recv_timeout(Duration::from_secs(1)).unwrap().len(),2);
        drop(s.tx);assert!(s.join.join().is_ok());
    }
}
