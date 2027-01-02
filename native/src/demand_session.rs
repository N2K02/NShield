//! Session-owned bounded forecast. No extra thread and no routes changed here.
use std::sync::Mutex;
use crate::demand_forecast::{self,Forecast,Meter,ObservedBalance,ServiceClass,LinkEvidence,Decision,Reason,Missing,Observation};

#[derive(Default)]
struct Session {active:bool,accepted:bool,epoch:u64,meter:Meter,latest:Option<Forecast>,observed:ObservedBalance}
static SESSION:Mutex<Option<Session>>=Mutex::new(None);
impl Session{
 fn reset(&mut self,epoch:u64){if epoch>=self.epoch{self.epoch=epoch;self.accepted=true;self.meter.reset();self.latest=None;self.observed=ObservedBalance::default()}}
 fn sample(&mut self,epoch:u64,now:u64,ids:&[i32],down:&[i64],up:&[i64])->Option<Vec<i64>>{
  if !self.active||epoch<self.epoch{return None}
  if epoch>self.epoch{self.reset(epoch)}
  self.accepted=true;self.latest=None;
  match self.meter.sample(epoch,now,ids,Some((down,up))){
   Err(m)=>Some(vec![match m{Missing::Baseline=>1,Missing::Malformed=>2,Missing::CounterReset=>3,Missing::Stale=>4,Missing::AmbiguousSilence=>5,Missing::NoAccounting=>6}]),
   Ok(f)=>{let mut out=Vec::with_capacity(3+3*f.ids.len());out.extend([0,epoch as i64,now as i64]);out.extend(&f.down);out.extend(&f.up);
      let mut lock=f.busy_or_uncertain.iter().peekable();
      for id in &f.ids{let busy=lock.peek().is_some_and(|v|**v==*id);if busy{lock.next();}out.push(i64::from(busy));}
      self.latest=Some(f);Some(out)}
  }
 }
 fn stop(&mut self){if !self.active{return}self.active=false;if self.accepted{self.epoch=self.epoch.saturating_add(1)}self.accepted=false;self.meter.reset();self.latest=None;self.observed=ObservedBalance::default();}
}
pub fn start(){if let Ok(mut s)=SESSION.lock(){s.get_or_insert_with(Session::default).active=true;}}
pub fn stop(){if let Ok(mut s)=SESSION.lock(){if let Some(s)=s.as_mut(){s.stop()}}}
pub fn reset(epoch:u64){if let Ok(mut s)=SESSION.lock(){if let Some(s)=s.as_mut(){if s.active{s.reset(epoch)}}}}
pub fn sample(epoch:u64,now:u64,ids:&[i32],down:&[i64],up:&[i64])->Option<Vec<i64>>{
 SESSION.lock().ok()?.as_mut()?.sample(epoch,now,ids,down,up)
}
pub struct Query<'a>{pub epoch:u64,pub observed_at:u64,pub now:u64,pub next_move:u64,pub mobile:&'a[i32],
 pub fixed:&'a[i32],pub foreground:&'a[i32],pub classes:&'a[ServiceClass],pub links:[LinkEvidence;2],pub permitted:bool}
pub fn recommend(q:Query<'_>)->Option<[i32;2]>{
 let s=SESSION.lock().ok()?;let s=s.as_ref()?;if !s.active{return None}
 let f=s.latest.as_ref().filter(|f|f.epoch==q.epoch&&f.observed_at==q.observed_at)?;
 let Decision{move_uid,reason}=demand_forecast::recommend(f,q.mobile,q.fixed,Some(q.foreground),q.classes,q.links,q.now,q.next_move,q.permitted);
 Some([move_uid,match reason{Reason::Cooldown=>1,Reason::ProtectedOrBusy=>2,Reason::InsufficientFreshDemand=>3,
 Reason::UnknownCapacity=>4,Reason::UnknownLatencyEvidence=>5,Reason::PolicyRestricted=>6,Reason::NoSafeCandidate=>7,
 Reason::MeaningfulThroughputHeadroom=>8,Reason::MeaningfulLatencyImprovement=>9}])
}
pub fn observe(epoch:u64,now:u64,mobile:&[i32],paired:[u64;4],verified:bool)->i32{
 let Ok(mut lock)=SESSION.lock()else{return 0};let Some(s)=lock.as_mut()else{return 0};if !s.active{return 0}
 let Some(f)=s.latest.as_ref().filter(|f|f.epoch==epoch&&now.checked_sub(f.observed_at).is_some_and(|v|v<=180_000))else{return 0};
 let selected:std::collections::BTreeSet<_>=mobile.iter().copied().collect();let mut predicted=[0u16;2];
 for(d,weights)in[&f.down,&f.up].into_iter().enumerate(){
   let total=weights.iter().map(|&v|v as u128).sum::<u128>();if total==0{return 0}
   let sum=f.ids.iter().zip(weights).filter(|(id,_)|selected.contains(id)).map(|(_,v)|*v as u128).sum::<u128>();
   predicted[d]=(sum*1000/total)as u16;
 }
 match s.observed.sample(epoch,now,predicted,Some(paired),verified){Observation::Waiting=>0,Observation::Consistent=>1,Observation::ForecastMismatch=>2}
}
#[cfg(test)] mod tests{
 use super::*;
 #[test]fn older_generation_and_stopped_session_cannot_inherit_state(){
  let mut s=Session{active:true,..Session::default()};let ids=[10001,10002];
  assert_eq!(s.sample(1,0,&ids,&[0;2],&[0;2]),Some(vec![1]));
  assert_eq!(s.sample(1,120000,&ids,&[2_000_000,0],&[0;2]).unwrap()[0],0);
  s.reset(2);assert!(s.latest.is_none());assert!(s.sample(1,240000,&ids,&[3_000_000,0],&[0;2]).is_none());
  s.stop();assert!(s.sample(2,240000,&ids,&[3_000_000,0],&[0;2]).is_none());
  s.active=true;assert!(s.sample(2,240000,&ids,&[3_000_000,0],&[0;2]).is_none());
  assert_eq!(s.sample(3,240000,&ids,&[3_000_000,0],&[0;2]),Some(vec![1]));
 }
}
