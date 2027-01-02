//! Pure-domain prototype. No routing, permissions, sockets, or packet inspection.
//! Android must invalidate on exact UID/package, network pair or wall-anchor generation change.
use std::collections::BTreeSet;
const MAX_UIDS: usize = 10_000;
const REF_MS: u64 = 120_000;
const MIN_MS: u64 = 30_000;
const MAX_GAP_MS: u64 = 180_000;
const EXPIRE_MS: u64 = 720_000;
const MAX_BYTES: u64 = 1 << 40;
const MIN_TOTAL: u128 = 1_048_576;
const FRESH_MS: u64 = 180_000;
const QUIET_WINDOWS: u8 = 2;

#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
struct Direction { weight: u64, seen_at: Option<u64> }
impl Direction {
    fn update(&mut self, now: u64, elapsed: u64, normalized: u64) {
        // 25% decay per reference interval; smaller intervals decay proportionally.
        // Bounded integer arithmetic, no stale traffic manufactured from zero counters.
        self.weight = ((self.weight as u128 * (4 * REF_MS - elapsed.min(REF_MS * 2)) as u128)
            / (4 * REF_MS) as u128) as u64;
        if normalized > 0 {
            self.weight = self.weight.max(normalized);
            self.seen_at = Some(now);
        } else if self.seen_at.is_none_or(|at| now.saturating_sub(at) >= EXPIRE_MS) {
            self.weight = 0;
            self.seen_at = None;
        }
    }
}
#[derive(Clone, Copy, Debug, Default)]
struct Row { cumulative:[u64;2], predicted:[Direction;2], quiet:u8 }

#[derive(Debug,Clone,PartialEq,Eq)]
pub struct Forecast {
    pub ids:Vec<i32>,pub down:Vec<i64>,pub up:Vec<i64>,
    /// Union with fixed/foreground locks: includes busy and uncertain UIDs.
    pub busy_or_uncertain:Vec<i32>,
    pub observed_at:u64,pub epoch:u64,
}
#[derive(Debug,Clone,Copy,PartialEq,Eq)]
pub enum Missing { Baseline,Malformed,CounterReset,Stale,AmbiguousSilence,NoAccounting }
#[derive(Default)]
pub struct Meter { epoch:Option<u64>,now:u64,ids:Vec<i32>,rows:Vec<Row> }
impl Meter {
    pub fn reset(&mut self){self.epoch=None;self.now=0;self.ids.clear();self.rows.clear();}
    fn baseline(&mut self,epoch:u64,now:u64,ids:&[i32],down:&[i64],up:&[i64]){
        self.reset();self.epoch=Some(epoch);self.now=now;self.ids.extend_from_slice(ids);
        self.rows.extend(down.iter().zip(up).map(|(&d,&u)|Row{cumulative:[d as u64,u as u64],..Row::default()}));
    }
    /// Fixed anchor, sorted unique UIDs. Epoch changes on exact identity/network/anchor change.
    /// Missing accounting resets; all-zero deltas decay but never authorize a move.
    pub fn sample(&mut self,epoch:u64,now:u64,ids:&[i32],counters:Option<(&[i64],&[i64])>)->Result<Forecast,Missing>{
        let Some((down,up))=counters else{self.reset();return Err(Missing::NoAccounting)};
        if ids.len()<2||ids.len()>MAX_UIDS||down.len()!=ids.len()||up.len()!=ids.len()
            ||ids.iter().any(|id|!(10000..=19999).contains(id))
            ||ids.windows(2).any(|p|p[0]>=p[1])||down.iter().chain(up).any(|&v|v<0)
        {self.reset();return Err(Missing::Malformed)}
        if self.epoch!=Some(epoch)||self.ids!=ids{self.baseline(epoch,now,ids,down,up);return Err(Missing::Baseline)}
        let elapsed=now.checked_sub(self.now).unwrap_or(0);
        if !(MIN_MS..=MAX_GAP_MS).contains(&elapsed){self.baseline(epoch,now,ids,down,up);return Err(Missing::Stale)}
        // Validate entire snapshot before committing any row.
        let mut fresh=false;
        for(i,row)in self.rows.iter().enumerate(){
            for(current,previous)in [(down[i]as u64,row.cumulative[0]),(up[i]as u64,row.cumulative[1])]{
                let Some(delta)=current.checked_sub(previous)else{self.baseline(epoch,now,ids,down,up);return Err(Missing::CounterReset)};
                if (delta as u128*REF_MS as u128)/elapsed as u128>MAX_BYTES as u128{
                    self.baseline(epoch,now,ids,down,up);return Err(Missing::Malformed)
                }
                fresh|=delta!=0;
            }
        }
        self.now=now;
        let mut predicted_down=Vec::with_capacity(ids.len());let mut predicted_up=Vec::with_capacity(ids.len());let mut locked=Vec::new();
        for(i,row)in self.rows.iter_mut().enumerate(){
            let current=[down[i]as u64,up[i]as u64];let delta=[current[0]-row.cumulative[0],current[1]-row.cumulative[1]];
            row.cumulative=current;
            for d in 0..2{
                let normal=(delta[d]as u128*REF_MS as u128/elapsed as u128)as u64;
                row.predicted[d].update(now,elapsed,normal);
            }
            row.quiet=if !fresh||delta!=[0,0]{0}else{row.quiet.saturating_add(1).min(QUIET_WINDOWS)};
            if row.quiet<QUIET_WINDOWS{locked.push(ids[i])}
            predicted_down.push(row.predicted[0].weight as i64);predicted_up.push(row.predicted[1].weight as i64);
        }
        if !fresh{return Err(Missing::AmbiguousSilence)}
        Ok(Forecast{ids:ids.to_vec(),down:predicted_down,up:predicted_up,busy_or_uncertain:locked,observed_at:now,epoch})
    }
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum ServiceClass {
    Unknown,Bulk,
    /// Only verified host signal (not guessed from package, traffic rate, content, or foreground).
    Realtime,
}
#[derive(Clone,Copy,Debug)]
pub struct LinkEvidence{
    pub measured_at:u64,pub epoch:u64,pub down_kbps:u32,pub up_kbps:u32,
    pub rtt_ms:u32,pub jitter_ms:u32,pub loss_permille:u32,
    pub capacity_measured:bool,pub latency_measured:bool,
}
impl LinkEvidence{
    fn fresh(self,epoch:u64,now:u64)->bool{
        self.epoch==epoch&&now.checked_sub(self.measured_at).is_some_and(|age|age<=FRESH_MS)
    }
    fn capacity(self,epoch:u64,now:u64)->bool{
        self.fresh(epoch,now)&&self.capacity_measured&&self.down_kbps>0&&self.up_kbps>0
    }
    fn latency(self,epoch:u64,now:u64)->bool{
        self.fresh(epoch,now)&&self.latency_measured&&(1..=60_000).contains(&self.rtt_ms)
            &&self.jitter_ms<=60_000&&self.loss_permille<=1000
    }
    fn latency_cost(self)->u64{
        // Explainable score, not measured end-to-end application QoE.
        self.rtt_ms as u64+2*self.jitter_ms as u64+2*self.loss_permille as u64
    }
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum Reason{
    Cooldown,ProtectedOrBusy,InsufficientFreshDemand,UnknownCapacity,UnknownLatencyEvidence,
    PolicyRestricted,NoSafeCandidate,MeaningfulThroughputHeadroom,MeaningfulLatencyImprovement,
}
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub struct Decision{pub move_uid:i32,pub reason:Reason}
fn hold(reason:Reason)->Decision{Decision{move_uid:0,reason}}
/// Existing allocator remains authoritative for bulk/unknown candidates.
/// Realtime uses separately verified latency/jitter/loss and capacity headroom.
/// Caller must preserve actual foreground/busy/fixed, route recheck, journal and rollback.
pub fn recommend(f:&Forecast,current_mobile:&[i32],fixed:&[i32],foreground:Option<&[i32]>,
    classes:&[ServiceClass],links:[LinkEvidence;2],now:u64,next_move:u64,policy_allows:bool)->Decision{
    if !policy_allows{return hold(Reason::PolicyRestricted)}
    if now<next_move{return hold(Reason::Cooldown)}
    let Some(foreground)=foreground else{return hold(Reason::ProtectedOrBusy)};
    let n=f.ids.len();
    if n<2||n>MAX_UIDS||f.down.len()!=n||f.up.len()!=n||classes.len()!=n
        ||f.ids.windows(2).any(|p|p[0]>=p[1])||f.ids.iter().any(|uid|!(10000..=19999).contains(uid))
        ||f.down.iter().chain(&f.up).any(|v|*v<0||*v>MAX_BYTES as i64)
        ||now.checked_sub(f.observed_at).is_none_or(|age|age>FRESH_MS)
        ||f.down.iter().chain(&f.up).map(|&x|x as u128).sum::<u128>()<MIN_TOTAL
    {return hold(Reason::InsufficientFreshDemand)}
    if !links.iter().all(|l|l.capacity(f.epoch,now)){return hold(Reason::UnknownCapacity)}
    let all:BTreeSet<i32>=f.ids.iter().copied().collect();let mobile:BTreeSet<i32>=current_mobile.iter().copied().collect();
    let locked:BTreeSet<i32>=fixed.iter().chain(foreground).chain(&f.busy_or_uncertain).copied().collect();
    if mobile.len()!=current_mobile.len()||!mobile.is_subset(&all)||!locked.is_subset(&all)
        ||mobile.is_empty()||mobile.len()==n{return hold(Reason::NoSafeCandidate)}
    if locked.len()==n{return hold(Reason::ProtectedOrBusy)}
    let capacity=[links[0].down_kbps,links[0].up_kbps,links[1].down_kbps,links[1].up_kbps];
    let mut loads=[[0_f64;2];2];
    for(i,uid)in f.ids.iter().enumerate(){let side=usize::from(mobile.contains(uid));
        loads[side][0]+=f.down[i]as f64;loads[side][1]+=f.up[i]as f64;}
    let utilization=|load:f64,side:usize,d:usize|load*8.0/(capacity[side*2+d]as f64*REF_MS as f64);
    let max_load=|l:[[f64;2];2]|utilization(l[0][0],0,0).max(utilization(l[0][1],0,1))
        .max(utilization(l[1][0],1,0)).max(utilization(l[1][1],1,1));
    let before=max_load(loads);let latency_valid=links.iter().all(|link|link.latency(f.epoch,now));
    let mut best_realtime:Option<(u64,i32)>=None;let mut unknown_latency=false;
    for(i,&uid)in f.ids.iter().enumerate(){
        if classes[i]!=ServiceClass::Realtime||locked.contains(&uid)||(f.down[i]==0&&f.up[i]==0){continue}
        if !latency_valid{unknown_latency=true;continue}
        let from=usize::from(mobile.contains(&uid));let to=1-from;
        if(from==0&&mobile.len()+1>=n)||(from==1&&mobile.len()<=1){continue}
        let a=links[from];let b=links[to];let old=a.latency_cost();let new=b.latency_cost();
        if old.saturating_sub(new)<10||new*100>old*85||b.loss_permille>a.loss_permille.saturating_add(5)
            ||b.jitter_ms>a.jitter_ms.saturating_add(10){continue}
        let mut next=loads;
        for(d,bytes)in[f.down[i],f.up[i]].into_iter().enumerate(){
            next[from][d]=(next[from][d]-bytes as f64).max(0.0);next[to][d]+=bytes as f64;
        }
        // Avoid a congested destination and don't materially harm an existing bulk transfer.
        if utilization(next[to][0],to,0)>0.80||utilization(next[to][1],to,1)>0.80
            ||max_load(next)>before.max(0.80)*1.05{continue}
        let improvement=(old-new)*1000/old;
        if best_realtime.is_none_or(|(best,_)|improvement>best){
            best_realtime=Some((improvement,if to==1{uid}else{-uid}));
        }
    }
    if let Some((_,move_uid))=best_realtime{return Decision{move_uid,reason:Reason::MeaningfulLatencyImprovement}}
    // A realtime candidate may not be moved merely because throughput looks better.
    let bulk_locked:Vec<i32>=locked.iter().copied().chain(f.ids.iter().enumerate()
        .filter_map(|(i,&id)|(classes[i]==ServiceClass::Realtime).then_some(id))).collect();
    // Reserve the same directional headroom for an already assigned real-time
    // UID as for a proposed latency move. Filter inside the search so a safer
    // alternative remains eligible. Never infer real-time status from volume.
    let mut realtime=[false;2];
    for (i,uid) in f.ids.iter().enumerate(){
        if classes[i]==ServiceClass::Realtime {
            realtime[usize::from(mobile.contains(uid))]=true;
        }
    }
    let move_uid=super::live_allocation::choose_guarded(&f.ids,&f.down,&f.up,current_mobile,
        &bulk_locked,capacity,|side,load| !realtime[side] ||
            (utilization(load[0],side,0)<=0.80 && utilization(load[1],side,1)<=0.80));
    if move_uid!=0{return Decision{move_uid,reason:Reason::MeaningfulThroughputHeadroom}}
    if unknown_latency{return hold(Reason::UnknownLatencyEvidence)}
    hold(Reason::NoSafeCandidate)
}

#[cfg(test)]
mod tests {
    use super::*;
    const IDS:[i32;4]=[10001,10002,10003,10004];
    fn feed(m:&mut Meter,t:u64,down:[i64;4],up:[i64;4])->Result<Forecast,Missing>{
        m.sample(7,t,&IDS,Some((&down,&up)))
    }
    fn link(now:u64,d:u32,u:u32,rtt:u32,jitter:u32,loss:u32)->LinkEvidence{
        LinkEvidence{measured_at:now,epoch:7,down_kbps:d,up_kbps:u,rtt_ms:rtt,
            jitter_ms:jitter,loss_permille:loss,capacity_measured:true,latency_measured:true}
    }
    #[test]fn quiet_directional_forecast_survives_more_than_two_intervals(){
        let mut m=Meter::default();
        assert_eq!(feed(&mut m,0,[0;4],[0;4]),Err(Missing::Baseline));
        let a=feed(&mut m,REF_MS,[8_000_000,4_000_000,0,0],[500_000,2_000_000,0,0]).unwrap();
        assert!(a.busy_or_uncertain.contains(&10002));
        let b=feed(&mut m,REF_MS*2,[16_000_000,4_000_000,0,0],[1_000_000,2_000_000,0,0]).unwrap();
        assert!(b.busy_or_uncertain.contains(&10002));
        let c=feed(&mut m,REF_MS*3,[24_000_000,4_000_000,0,0],[1_500_000,2_000_000,0,0]).unwrap();
        assert_eq!(c.down[1],2_250_000);assert_eq!(c.up[1],1_125_000);
        assert!(!c.busy_or_uncertain.contains(&10002));
        // Existing two-interval meter would now predict zero for UID 10002.
        let old=super::super::live_allocation::choose(&IDS,&[8_000_000,0,0,0],&[500_000,0,0,0],&[10003],&[10001],[100_000,100_000,60_000,60_000]);
        assert_eq!(old,0);
        let links=[link(c.observed_at,100_000,100_000,20,2,0),link(c.observed_at,60_000,60_000,40,4,1)];
        let decision=recommend(&c,&[10003],&[],Some(&[]),&[ServiceClass::Unknown;4],links,c.observed_at,0,true);
        assert_eq!(decision,Decision{move_uid:10002,reason:Reason::MeaningfulThroughputHeadroom});
        let locked=recommend(&c,&[10003],&[],Some(&[10002]),&[ServiceClass::Bulk;4],links,c.observed_at,0,true);
        assert_eq!(locked.move_uid,0);
        for i in 4..=7 {
            let d=feed(&mut m,REF_MS*i,[i as i64*8_000_000,4_000_000,0,0],[i as i64*500_000,2_000_000,0,0]).unwrap();
            if i==7 {assert_eq!(d.down[1],0);assert_eq!(d.up[1],0);}
        }
    }
    #[test]fn silence_is_ambiguous_then_requires_fresh_quiet_evidence(){
        let mut m=Meter::default();let _=feed(&mut m,0,[0;4],[0;4]);
        let _=feed(&mut m,REF_MS,[8_000_000,4_000_000,0,0],[0;4]);
        assert_eq!(feed(&mut m,REF_MS*2,[8_000_000,4_000_000,0,0],[0;4]),Err(Missing::AmbiguousSilence));
        let c=feed(&mut m,REF_MS*3,[16_000_000,4_000_000,0,0],[0;4]).unwrap();
        assert!(c.busy_or_uncertain.contains(&10002));assert_eq!(c.down[1],2_250_000);
        let c=feed(&mut m,REF_MS*4,[24_000_000,4_000_000,0,0],[0;4]).unwrap();
        assert!(!c.busy_or_uncertain.contains(&10002));assert!(c.down[1]>0);
    }
    #[test]fn identity_network_clock_and_counter_resets_do_not_inherit_demand(){
        let mut m=Meter::default();let _=feed(&mut m,0,[0;4],[0;4]);
        let _=feed(&mut m,REF_MS,[8_000_000,4_000_000,0,0],[0;4]);
        assert_eq!(m.sample(8,REF_MS*2,&IDS,Some((&[8_000_000,4_000_000,0,0],&[0;4]))),Err(Missing::Baseline));
        let result=m.sample(8,REF_MS*3,&IDS,Some((&[9_000_000,4_000_000,0,0],&[0;4]))).unwrap();
        assert_eq!(result.down[1],0);assert!(result.busy_or_uncertain.contains(&10002));
        assert_eq!(m.sample(8,REF_MS*4,&IDS,Some((&[1,4_000_000,0,0],&[0;4]))),Err(Missing::CounterReset));
        assert_eq!(m.sample(8,REF_MS*6,&IDS,Some((&[2,4_000_000,0,0],&[0;4]))),Err(Missing::Stale));
        assert_eq!(m.sample(8,REF_MS*7,&IDS,None),Err(Missing::NoAccounting));
        assert_eq!(m.sample(8,REF_MS*8,&IDS,Some((&[2;4],&[0;4]))),Err(Missing::Baseline));
    }
    #[test]fn normalizes_interval_and_rejects_outliers_and_duplicate_uids(){
        let mut m=Meter::default();let _=feed(&mut m,0,[0;4],[0;4]);
        let f=feed(&mut m,60_000,[1_000_000,0,0,0],[1,0,0,0]).unwrap();
        assert_eq!(f.down[0],2_000_000);assert_eq!(f.up[0],2);
        assert_eq!(feed(&mut m,REF_MS,[i64::MAX,0,0,0],[0;4]),Err(Missing::Malformed));
        assert_eq!(m.sample(7,REF_MS*2,&[10001,10001],Some((&[1,1],&[1,1]))),Err(Missing::Malformed));
    }
    fn mixed()->Forecast{
        Forecast{ids:IDS.to_vec(),down:vec![2_000_000,30_000_000,500_000,0],
            up:vec![2_000_000,1_000_000,100_000,0],busy_or_uncertain:vec![10002],observed_at:REF_MS,epoch:7}
    }
    const CLASSES:[ServiceClass;4]=[ServiceClass::Realtime,ServiceClass::Bulk,ServiceClass::Unknown,ServiceClass::Unknown];
    #[test]
    fn bulk_moves_preserve_realtime_download_and_upload_headroom(){
        for upload in [false,true] {
            let mut f=mixed();
            f.down=vec![2_000_000,20_000_000,12_000_000,0];
            f.up=vec![0;4];
            if upload {core::mem::swap(&mut f.down,&mut f.up);}
            let links=[link(REF_MS,1000,1000,30,1,0);2];
            let decide=|classes:&[ServiceClass]|recommend(&f,&[10001],&[],Some(&[10001]),classes,links,REF_MS,0,true).move_uid;
            assert_eq!(decide(&[ServiceClass::Bulk;4]),10003);
            assert_eq!(decide(&CLASSES),0);
            let faster=[links[0],link(REF_MS,2000,2000,30,1,0)];
            assert_eq!(recommend(&f,&[10001],&[],Some(&[10001]),&CLASSES,faster,REF_MS,0,true).move_uid,10003);
        }
    }
    #[test]fn active_call_and_video_are_protected_but_future_idle_call_prefers_latency(){
        let f=mixed();
        // Wi-Fi has more throughput; cellular independently has much lower latency.
        let links=[link(REF_MS,100_000,50_000,80,15,5),link(REF_MS,20_000,10_000,20,3,0)];
        let active=recommend(&f,&[10003],&[],Some(&[10001,10002]),&CLASSES,links,REF_MS,0,true);
        assert_eq!(active.move_uid,0);
        let future=recommend(&f,&[10003],&[],Some(&[10002]),&CLASSES,links,REF_MS,0,true);
        assert_eq!(future,Decision{move_uid:10001,reason:Reason::MeaningfulLatencyImprovement});
        // No guessed package-based class: unknown is not awarded latency priority.
        assert_ne!(recommend(&f,&[10003],&[],Some(&[10002]),&[ServiceClass::Unknown;4],links,REF_MS,0,true).reason,Reason::MeaningfulLatencyImprovement);
        // Capacity reversal plus better Wi-Fi latency moves an eligible future call back,
        // but only if another eligible mobile UID remains.
        let reversed=[link(REF_MS,100_000,50_000,12,2,0),link(REF_MS,20_000,10_000,90,20,4)];
        assert_eq!(recommend(&f,&[10001,10003],&[],Some(&[10002]),&CLASSES,reversed,REF_MS,0,true).move_uid,-10001);
    }
    #[test]fn call_never_takes_unmeasured_congested_or_lossier_link(){
        let f=mixed();let mut links=[link(REF_MS,100_000,50_000,80,5,0),link(REF_MS,20_000,10_000,20,2,10)];
        assert_eq!(recommend(&f,&[10003],&[],Some(&[10002]),&CLASSES,links,REF_MS,0,true).move_uid,0);
        links[1].latency_measured=false;
        assert_eq!(recommend(&f,&[10003],&[],Some(&[10002]),&CLASSES,links,REF_MS,0,true).reason,Reason::UnknownLatencyEvidence);
        links[1]=link(REF_MS,20,20,5,1,0);
        assert_eq!(recommend(&f,&[10003],&[],Some(&[10002]),&CLASSES,links,REF_MS,0,true).move_uid,0);
        links[1].capacity_measured=false;
        assert_eq!(recommend(&f,&[10003],&[],Some(&[10002]),&CLASSES,links,REF_MS,0,true).reason,Reason::UnknownCapacity);
    }
    #[test]fn policy_cooldown_unknown_foreground_and_stale_link_evidence_fail_closed(){
        let f=mixed();let links=[link(REF_MS,100_000,50_000,80,15,5),link(REF_MS,20_000,10_000,20,3,0)];
        assert_eq!(recommend(&f,&[10003],&[],Some(&[]),&CLASSES,links,REF_MS,0,false).reason,Reason::PolicyRestricted);
        assert_eq!(recommend(&f,&[10003],&[],Some(&[]),&CLASSES,links,REF_MS,REF_MS+1,true).reason,Reason::Cooldown);
        assert_eq!(recommend(&f,&[10003],&[],None,&CLASSES,links,REF_MS,0,true).reason,Reason::ProtectedOrBusy);
        assert_eq!(recommend(&f,&[10003],&[],Some(&[]),&CLASSES,links,REF_MS+FRESH_MS+1,0,true).reason,Reason::InsufficientFreshDemand);
        let mut outdated=links;outdated[0].epoch=99;
        assert_eq!(recommend(&f,&[10003],&[],Some(&[]),&CLASSES,outdated,REF_MS,0,true).reason,Reason::UnknownCapacity);
        assert_eq!(recommend(&f,&[10003],&[10001],Some(&[10002]),&CLASSES,links,REF_MS,0,true).move_uid,0);
    }
    #[test]fn throughput_capacity_reversal_changes_idle_candidate_direction(){
        let f=Forecast{ids:IDS.to_vec(),down:vec![1_000_000,4_000_000,4_000_000,0],
            up:vec![0;4],busy_or_uncertain:vec![10002],observed_at:REF_MS,epoch:7};
        let links=[link(REF_MS,100_000,50_000,20,2,0),link(REF_MS,30_000,10_000,80,8,5)];
        let r=recommend(&f,&[10002,10003],&[],Some(&[]),&[ServiceClass::Bulk;4],links,REF_MS,0,true);
        assert_eq!(r,Decision{move_uid:-10003,reason:Reason::MeaningfulThroughputHeadroom});
        let reversed=[link(REF_MS,30_000,10_000,20,2,0),link(REF_MS,100_000,50_000,80,8,5)];
        let r=recommend(&f,&[10002],&[],Some(&[]),&[ServiceClass::Bulk;4],reversed,REF_MS,0,true);
        assert_eq!(r,Decision{move_uid:10003,reason:Reason::MeaningfulThroughputHeadroom});
    }
}

// Observation is separate from demand forecast. Never feed a low observed share
// into capacity or force transmission on the quiet link. Only report sustained
// mismatch from verified paired intervals on the same generation.
#[derive(Clone,Copy,Debug,PartialEq,Eq)]
pub enum Observation { Waiting,Consistent,ForecastMismatch }
#[derive(Default)]
pub struct ObservedBalance {
    epoch:Option<u64>, last_at:Option<u64>, divergent:u8, samples:u8,
}
impl ObservedBalance{
    /// Predicted mobile shares for download/upload independently (0..1000).
    /// Actual paired directional interval bytes: Wi-Fi down/up, mobile down/up.
    /// Input must be verified paired counters from same generation, not aggregate/all-app rates.
    pub fn sample(&mut self,epoch:u64,now:u64,predicted_mobile:[u16;2],
        paired:Option<[u64;4]>,verified:bool)->Observation{
        let same=self.epoch==Some(epoch);
        let fresh=self.last_at.is_some_and(|at|now.checked_sub(at).is_some_and(|d|d>0&&d<=MAX_GAP_MS));
        if !same||!fresh {self.divergent=0;self.samples=0;}
        self.epoch=Some(epoch);self.last_at=Some(now);
        let Some(p)=paired.filter(|_|verified&&predicted_mobile.iter().all(|&v|v<=1000))else{
            self.divergent=0;self.samples=0;return Observation::Waiting;
        };
        if p.iter().any(|&v|v>MAX_BYTES){self.divergent=0;self.samples=0;return Observation::Waiting}
        let mut compared=false;let mut mismatch=false;
        for d in 0..2{
            let total=p[d]as u128+p[d+2]as u128;
            // Ignore tiny intervals: idle links are not evidence of poor capacity.
            if total<262_144{continue}
            compared=true;
            let observed=(p[d+2]as u128*1000/total)as u16;
            mismatch|=observed.abs_diff(predicted_mobile[d])>=250;
        }
        if !compared{self.divergent=0;self.samples=0;return Observation::Waiting}
        self.samples=self.samples.saturating_add(1).min(3);
        self.divergent=if mismatch{self.divergent.saturating_add(1).min(3)}else{0};
        if self.samples<3{Observation::Waiting}
        else if self.divergent>=3{Observation::ForecastMismatch}
        else{Observation::Consistent}
    }
}
#[cfg(test)]
mod observation_tests{
    use super::*;
    #[test]fn almost_all_wifi_with_high_predicted_mobile_is_report_not_capacity_input(){
        let mut m=ObservedBalance::default();
        for i in 1..=3{
            let o=m.sample(7,i*REF_MS,[500,500],Some([9_000_000,2_000_000,10_000,0]),true);
            assert_eq!(o,if i==3{Observation::ForecastMismatch}else{Observation::Waiting});
        }
        assert_eq!(m.sample(7,4*REF_MS,[500,500],Some([0;4]),true),Observation::Waiting);
        assert_eq!(m.sample(7,5*REF_MS,[500,500],Some([9_000_000,2_000_000,10_000,0]),false),Observation::Waiting);
        assert_eq!(m.sample(8,6*REF_MS,[500,500],Some([9_000_000,2_000_000,10_000,0]),true),Observation::Waiting);
    }
    #[test]fn paired_traffic_can_be_consistent_without_equal_split(){
        let mut m=ObservedBalance::default();
        for i in 1..=3{
            let o=m.sample(1,i*REF_MS,[750,200],Some([1_000_000,4_000_000,3_000_000,1_000_000]),true);
            assert_eq!(o,if i==3{Observation::Consistent}else{Observation::Waiting});
        }
    }
    #[test]fn full_bound_no_overflow_or_unbounded_growth(){
        let ids=(10000..=19999).collect::<Vec<i32>>();
        let zero=vec![0;ids.len()];let activity=vec![1_000_000;ids.len()];
        let mut m=Meter::default();
        assert_eq!(m.sample(7,0,&ids,Some((&zero,&zero))),Err(Missing::Baseline));
        let f=m.sample(7,REF_MS,&ids,Some((&activity,&activity))).unwrap();
        assert_eq!(f.ids.len(),MAX_UIDS);assert_eq!(f.busy_or_uncertain.len(),MAX_UIDS);
        assert!(f.down.iter().all(|&n|n==1_000_000));
        assert_eq!(m.rows.len(),MAX_UIDS);
    }
}
