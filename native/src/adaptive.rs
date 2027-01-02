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
    let a=selected.iter().copied().filter(|u|!fixed.contains(u)).collect::<Vec<_>>();
    let b=demand.keys().copied().filter(|u|!selected.contains(u)).collect::<Vec<_>>();
    for &id in &a{consider(Some(id),None);}
    for &id in &b{consider(None,Some(id));}
    // For any removal, the bottleneck cost falls then rises as the replacement
    // demand increases. Check both neighbours of the crossover, including
    // middle-weight apps, without comparing every pair of installed UIDs.
    let mut candidates:Vec<_>=b.into_iter().map(|id|(demand[&id],id)).collect();
    candidates.sort_unstable();
    for id in a {
        let remaining=load-demand[&id];
        let pivot=candidates.partition_point(|&(weight,_)|{
            let next=remaining+weight;
            next*w < (total-next)*m
        });
        for &(_,other) in &candidates[pivot.saturating_sub(1)..(pivot+1).min(candidates.len())] {
            consider(Some(id),Some(other));
        }
    }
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
    #[test]
    fn middle_weight_swap_reaches_capacity_ratio() {
        let ids:Vec<i32>=(10000..10040).collect();
        let weights:Vec<i64>=(21..=60).rev().collect();
        let chosen=plan(&ids,&weights,&[],1,9);
        let load:i64=chosen.iter().map(|&uid|weights[(uid-10000) as usize]).sum();
        assert_eq!(load,1458); // 90% of 1620. Extreme-only swaps left 1462.
        assert_eq!(chosen,plan(&ids,&weights,&[],1,9));
    }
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

// Minimise the worst predicted service time across both links and directions.
// f64 safely represents the bounded nonnegative weights and avoids integer
// overflow when capacities and demand are large. Stable UID tie-breaks.
pub fn directional(ids:&[i32],down:&[i64],up:&[i64],existing:&[i32],wd:u32,wu:u32,md:u32,mu:u32)->Vec<i32>{
    directional_impl(ids,down,up,existing,&[],[wd,wu,md,mu],true)
}

/// Protected default UIDs still consume Wi-Fi capacity. They participate in
/// predicted load, but may never be selected or used as exploration targets.
pub fn directional_protected(ids:&[i32],down:&[i64],up:&[i64],existing:&[i32],protected:&[i32],capacity:[u32;4])->Vec<i32>{
    directional_impl(ids,down,up,existing,protected,capacity,false)
}
fn directional_impl(ids:&[i32],down:&[i64],up:&[i64],existing:&[i32],protected:&[i32],capacity:[u32;4],legacy:bool)->Vec<i32>{
    let [wd,wu,md,mu]=capacity;
    if ids.len()!=down.len()||ids.len()!=up.len()||ids.len()>10000{return Vec::new();}
    if wd==0||wu==0||md==0||mu==0{return Vec::new();}
    let mut d=BTreeMap::<i32,[f64;2]>::new();
    for ((&uid,&rx),&tx) in ids.iter().zip(down).zip(up){
        if (10000..=19999).contains(&uid){
            let e=d.entry(uid).or_insert([0.0,0.0]);
            e[0]=e[0].max(rx.max(0) as f64);
            e[1]=e[1].max(tx.max(0) as f64);
        }
    }
    let n=d.len();if n<2{return Vec::new();}
    let fixed:BTreeSet<i32>=existing.iter().copied().filter(|u|d.contains_key(u)).collect();
    let blocked:BTreeSet<i32>=protected.iter().copied().collect();
    if fixed.len()>=n||blocked.iter().any(|u|!d.contains_key(u)||fixed.contains(u)){return Vec::new();}
    let sum=|items:&BTreeMap<i32,[f64;2]>|items.values().fold([0.0,0.0],|a,v|[a[0]+v[0],a[1]+v[1]]);
    let observed=sum(&d);
    for (uid,v) in d.iter_mut(){
        if !blocked.contains(uid){for i in 0..2{v[i]=v[i].max(observed[i]/(4.0*n as f64));}}
    }
    let total=sum(&d);
    let cost=|c:[f64;2]|((total[0]-c[0]).max(0.0)/wd as f64)
        .max((total[1]-c[1]).max(0.0)/wu as f64)
        .max(c[0]/md as f64).max(c[1]/mu as f64);
    let add=|a:[f64;2],b:[f64;2]|[a[0]+b[0],a[1]+b[1]];
    let sub=|a:[f64;2],b:[f64;2]|[(a[0]-b[0]).max(0.0),(a[1]-b[1]).max(0.0)];
    let mut selected=fixed.clone();
    let mut load=fixed.iter().fold([0.0,0.0],|a,u|add(a,d[u]));
    let mut ordered=d.keys().copied().filter(|u|!fixed.contains(u)&&!blocked.contains(u)).collect::<Vec<_>>();
    let rank=|v:[f64;2]|(v[0]/(wd.min(md) as f64)).max(v[1]/(wu.min(mu) as f64));
    ordered.sort_unstable_by(|a,b|rank(d[b]).total_cmp(&rank(d[a])).then_with(||a.cmp(b)));
    for &id in &ordered{
        if selected.len()<n-1&&cost(add(load,d[&id]))<cost(load){
            load=add(load,d[&id]);selected.insert(id);
        }
    }
    if legacy&&selected.is_empty(){
        if let Some(&id)=ordered.iter().min_by(|a,b|cost(d[*a]).total_cmp(&cost(d[*b])).then(a.cmp(b))){
            selected.insert(id);load=d[&id];
        }
    }
    // Two bounded refinements; no full quadratic search across installed apps.
    for _ in 0..2{
        let mut best=cost(load);let mut change=None;
        let mut consider=|remove:Option<i32>,insert:Option<i32>|{
            let count=selected.len()-usize::from(remove.is_some())+usize::from(insert.is_some());
            if (legacy&&count==0)||count>=n{return;}
            let next=add(sub(load,remove.map(|u|d[&u]).unwrap_or([0.0,0.0])),insert.map(|u|d[&u]).unwrap_or([0.0,0.0]));
            let c=cost(next);
            if c+best.abs()*1e-12<best{best=c;change=Some((remove,insert,next));}
        };
        let a=ordered.iter().copied().filter(|u|selected.contains(u)).collect::<Vec<_>>();
        let b=ordered.iter().copied().filter(|u|!selected.contains(u)).collect::<Vec<_>>();
        for &u in &a{consider(Some(u),None);}
        for &u in &b{consider(None,Some(u));}
        for &x in a.iter().take(12).chain(a.iter().rev().take(12)){
            for &y in b.iter().take(12).chain(b.iter().rev().take(12)){consider(Some(x),Some(y));}
        }
        if let Some((remove,insert,next))=change{
            if let Some(u)=remove{selected.remove(&u);}
            if let Some(u)=insert{selected.insert(u);}
            load=next;
        }else{break;}
    }
    selected.difference(&fixed).copied().collect()
}
#[cfg(test)]
mod directional_tests{
    use super::*;
    #[test]fn upload_and_download_different_links(){
        let ids=[10001,10002];let p=directional(&ids,&[1000,0],&[0,1000],&[],100,10,20,100);
        assert_eq!(p,vec![10002]);
    }
    #[test]fn excludes_fixed_and_invalid_and_keeps_default(){
        let p=directional(&[10001,10002,10003,42],&[100,20,10,999],&[1,10,20,999],&[10001],100,30,20,15);
        assert!(!p.contains(&10001)&&!p.contains(&42)&&p.len()<2);
    }
    #[test]fn finite_extremes_and_determinism(){
        let ids=[10001,10002,10003];let v=[i64::MAX;3];
        let p=directional(&ids,&v,&v,&[],u32::MAX,1,1,u32::MAX);
        assert!(!p.is_empty()&&p.len()<3);
        assert_eq!(p,directional(&ids,&v,&v,&[],u32::MAX,1,1,u32::MAX));
        assert!(directional(&ids,&v,&v,&[],0,1,1,1).is_empty());
    }
}

#[cfg(test)]
mod protected_directional_tests{
    use super::*;
    #[test]fn protected_playback_is_counted_but_never_moved(){
        let ids=[10001,10002,10003];
        // Foreground video is 80% of demand and must remain on Wi-Fi.
        let p=directional_protected(&ids,&[8000,1500,500],&[0;3],&[],&[10001],[100,100,25,25]);
        assert_eq!(p,vec![10002]);
        // Without the foreground load, the older planner picks the lighter app.
        assert_eq!(directional(&ids[1..],&[1500,500],&[0;2],&[],100,100,25,25),vec![10003]);
    }
    #[test]fn no_forced_mobile_when_offload_worsens_completion(){
        let p=directional_protected(&[10001,10002],&[1000,1000],&[0;2],&[],&[10001],[100,100,1,1]);
        assert!(p.is_empty());
    }
    #[test]fn preserves_fixed_and_rejects_conflicting_protection(){
        let ids=[10001,10002,10003];
        let p=directional_protected(&ids,&[8000,1500,500],&[0;3],&[10002],&[10001],[100,100,25,25]);
        assert!(!p.contains(&10001)&&!p.contains(&10002));
        assert!(directional_protected(&ids,&[8000,1500,500],&[0;3],&[10002],&[10002],[100,100,25,25]).is_empty());
    }
}
