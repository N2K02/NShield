//! Strict bounded classification of observed Android cellular capability.
//! Only positive no hardware/all absent evidence hides the Mobile card.
pub const UNKNOWN:i32=0;
pub const NO_HARDWARE:i32=1;
pub const NO_SIM:i32=2;
pub const READY:i32=3;
pub const UNAVAILABLE:i32=4;
// Input hardware/data: -1 unknown, 0 false, 1 true. Slots: 0 unknown,
// 1 absent, 2 ready, 3 present but unavailable. Actual validated cellular
// evidence overrides an OEM feature/SIM inconsistency, never user data OFF.
pub fn classify(hardware:i32, observed:bool, data:i32, slots:&[i32])->i32 {
    if !(-1..=1).contains(&hardware)||!(-1..=1).contains(&data)||slots.len()>4||
       slots.iter().any(|s|!(0..=3).contains(s)){return UNKNOWN}
    if observed { return if data==0{UNAVAILABLE}else{READY}; }
    if hardware==0{return NO_HARDWARE}
    if hardware!=1||slots.is_empty(){return UNKNOWN}
    if slots.iter().all(|s|*s==1){return NO_SIM}
    if data==0{return UNAVAILABLE}
    if slots.contains(&2){return if data==1{READY}else{UNKNOWN}}
    if slots.contains(&3){return UNAVAILABLE}
    UNKNOWN
}
// Equal bytes, bounded elapsed times and actual overlapping readers only.
// Recommend one connection unless parallel improves measured throughput at
// least 15%; no RTT/jitter or loss inference from HTTP elapsed time.
pub fn wifi_workers(solo:i64, parallel:i64, overlap:i64, allowed:bool)->i32{
    if !allowed||!(1..=15000).contains(&solo)||!(1..=20000).contains(&parallel)||overlap<1||overlap>parallel{return 0}
    if solo as i128*100>=parallel as i128*115{2}else{1}
}
#[cfg(test)]mod tests{
 use super::*;
 #[test]fn empty_no_hardware_and_all_absent_are_distinct_from_unknown(){
  assert_eq!(classify(0,false,-1,&[]),NO_HARDWARE);
  assert_eq!(classify(1,false,1,&[1,1]),NO_SIM);
  assert_eq!(classify(1,false,1,&[1,0]),UNKNOWN);
  assert_eq!(classify(1,false,1,&[]),UNKNOWN);
  assert_eq!(classify(-1,false,-1,&[]),UNKNOWN);
 }
 #[test]fn active_second_sim_and_observation_override_absence_but_not_explicit_off(){
  assert_eq!(classify(1,false,1,&[1,2]),READY);
  assert_eq!(classify(0,true,-1,&[]),READY);
  assert_eq!(classify(1,true,0,&[2]),UNAVAILABLE);
  assert_eq!(classify(1,false,0,&[2]),UNAVAILABLE);
 }
 #[test]fn locked_unavailable_and_malformed_do_not_hide_or_retry(){
  assert_eq!(classify(1,false,1,&[1,3]),UNAVAILABLE);
  assert_eq!(classify(1,false,-1,&[2]),UNKNOWN);
  assert_eq!(classify(1,false,1,&[99]),UNKNOWN);
  assert_eq!(classify(1,false,1,&[0;5]),UNKNOWN);
 }
 #[test]fn bounded_parallelism_requires_measured_material_gain_and_overlap(){
  assert_eq!(wifi_workers(1150,1000,500,true),2);
  assert_eq!(wifi_workers(1149,1000,500,true),1);
  assert_eq!(wifi_workers(1000,1300,500,true),1);
  assert_eq!(wifi_workers(1000,400,0,true),0);
  assert_eq!(wifi_workers(1000,400,401,true),0);
  assert_eq!(wifi_workers(1000,400,300,false),0);
  assert_eq!(wifi_workers(i64::MAX,1,1,true),0);
 }
}
