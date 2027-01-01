//! Conservative demand-aware optimisation of a per-UID network split.
//! These are planning hints, not limits on traffic or per-socket bonding.
use std::collections::{BTreeMap,BTreeSet};

pub fn plan(ids:&[i32],weights:&[i64],existing:&[i32],wifi:u32,mobile:u32)->Vec<i32>{
    if ids.len()!=weights.len()||ids.len()>10000{return Vec::new();}
    let mut demand=BTreeMap::<i32,u128>::new();
    for (&id,&weight) in ids.iter().zip(weights){
        if (10000..=19999).contains(&id){
            let d=weight.max(1) as u128;
            demand.entry(id).and_modify(|v|*v=(*v).max(d)).or_insert(d);
        }
    }
    let n=demand.len();
    if n<2{return Vec::new();}
    let fixed:BTreeSet<i32>=existing.iter().copied().filter(|u|demand.contains_key(u)).collect();
    if fixed.len()>=n{return Vec::new();}
    let (w,m)=if wifi==0||mobile==0{(1u128,1u128)}else{(wifi as u128,mobile as u128)};
    // Historical zeros are uncertain, not proof an installed app will stay idle.
    // Spread at most a quarter of the observed demand as a uniform exploration
    // prior. Keep measured heavy apps influential, without allocating only one
    // historically busy UID or treating every inactive system package as busy.
    let observed=demand.values().sum::<u128>();
    let floor=(observed/(4*n as u128)).max(1);
    for value in demand.values_mut(){*value=(*value).max(floor);}
    let total=demand.values().sum::<u128>();
    let cost=|c:u128|((total-c)*m).max(c*w);
    let mut selected=fixed.clone();
    let mut load=selected.iter().map(|u|demand[u]).sum::<u128>();
    let mut ordered=demand.keys().copied().filter(|u|!fixed.contains(u)).collect::<Vec<_>>();
    ordered.sort_unstable_by(|a,b|demand[b].cmp(&demand[a])
        .then_with(||((*a as u32).wrapping_mul(0x9e3779b1)).cmp(&((*b as u32).wrapping_mul(0x9e3779b1))))
        .then(a.cmp(b)));
    for id in ordered{
        if selected.len()<n-1&&cost(load+demand[&id])<cost(load){
            load+=demand[&id];selected.insert(id);
        }
    }
    if selected.is_empty(){
        if let Some((&id,&weight))=demand.iter().min_by_key(|(_,d)|cost(**d)){
            selected.insert(id);load=weight;
        }
    }
    // One bounded refinement: choose a removal, addition or swap that improves the objective.
    let mut best=cost(load);let mut change=None;
    let mut consider=|remove:Option<i32>,add:Option<i32>|{
        let count=selected.len()-usize::from(remove.is_some())+usize::from(add.is_some());
        if count==0||count>=n{return;}
        let next=load-remove.map(|u|demand[&u]).unwrap_or(0)+add.map(|u|demand[&u]).unwrap_or(0);
        if cost(next)<best{best=cost(next);change=Some((remove,add));}
    };
    let mut a=selected.iter().copied().filter(|u|!fixed.contains(u)).collect::<Vec<_>>();
    let mut b=demand.keys().copied().filter(|u|!selected.contains(u)).collect::<Vec<_>>();
    for &id in &a{consider(Some(id),None);}
    for &id in &b{consider(None,Some(id));}
    fn shortlist(v:&mut Vec<i32>,d:&BTreeMap<i32,u128>)->Vec<i32>{
        v.sort_unstable_by_key(|u|(d[u],*u));
        let mut out=v.iter().take(12).chain(v.iter().rev().take(12)).copied().collect::<Vec<_>>();
        out.sort_unstable();out.dedup();out
    }
    for x in shortlist(&mut a,&demand){for y in shortlist(&mut b,&demand){consider(Some(x),Some(y));}}
    if let Some((remove,add))=change{
        if let Some(u)=remove{selected.remove(&u);}
        if let Some(u)=add{selected.insert(u);}
    }
    selected.difference(&fixed).copied().collect()
}

/// Give Wi-Fi a modest extra preference only after sustained, strongly mobile-heavy
/// device traffic. Counters are aggregate, so this is not a bandwidth measurement.
pub fn feedback(wifi_bytes:i64,mobile_bytes:i64,intervals:i32,wifi_weight:i32,mobile_weight:i32)->i32{
    if wifi_bytes<0||mobile_bytes<0||intervals<20||wifi_weight<=0||mobile_weight<=0{return 100;}
    let w=wifi_bytes as u128;let m=mobile_bytes as u128;let total=w+m;
    if total<4*1024*1024{return 100;}
    let expected=(mobile_weight as u128)*100/(wifi_weight as u128+mobile_weight as u128);
    let observed=m*100/total;
    if observed>expected+25&&observed>=70{125}else{100}
}

#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn protects_heavy_wifi(){let p=plan(&[10000,10001,10002],&[80,20,10],&[],3,1);assert!(!p.contains(&10000));assert!(!p.is_empty());}
    #[test]fn fixed_preserved(){let p=plan(&[10000,10001,10002],&[80,20,10],&[10000],3,1);assert!(!p.contains(&10000));assert!(p.len()<2);}
    #[test]fn sparse_history_explores(){
        let ids:Vec<i32>=(10000..10100).collect();
        let mut weights=vec![0;100];weights[0]=1_000_000_000;
        let p=plan(&ids,&weights,&[],100000,20500);
        assert!(!p.contains(&10000));
        assert!(p.len()>1&&p.len()<ids.len());
        assert_eq!(p,plan(&ids,&weights,&[],100000,20500));
    }
    #[test]fn equal_demand_tracks_capacity(){
        let ids:Vec<i32>=(10000..10100).collect();
        let p=plan(&ids,&vec![1000;100],&[],100000,20500);
        assert!((16..=18).contains(&p.len()));
    }
    #[test]fn deterministic_extremes(){let p=plan(&[10002,10000,10001,1],&[i64::MAX,i64::MAX,i64::MAX,1],&[],u32::MAX,u32::MAX);assert!(!p.is_empty()&&p.len()<3);assert!(!p.contains(&1));}
    #[test]fn feedback_requires_sustained_evidence(){assert_eq!(feedback(1_000_000,20_000_000,30,3,1),125);assert_eq!(feedback(1,20,30,3,1),100);assert_eq!(feedback(1_000_000,20_000_000,2,3,1),100);assert_eq!(feedback(10_000_000,10_000_000,30,3,1),100);}
}
