//! Deterministic initial app-level distribution for the framework routing
//! experiment. Advertised link rates are estimates, not measured throughput.
//! This is not a per-flow scheduler or a bandwidth limit.
pub fn plan(mut uids: Vec<i32>, existing: &[i32], wifi_kbps: u32, cell_kbps: u32) -> Vec<i32> {
    uids.retain(|id| (10000..=19999).contains(id));
    uids.sort_unstable(); uids.dedup();
    if uids.len() < 2 { return Vec::new(); }
    let n = uids.len();
    let (wifi,cell) = if wifi_kbps==0 || cell_kbps==0 {(1u64,1u64)}else{(u64::from(wifi_kbps),u64::from(cell_kbps))};
    let target = ((n as u64 * cell + (wifi+cell)/2)/(wifi+cell)) as usize;
    let target=target.clamp(1,n-1);
    let fixed=uids.iter().filter(|u| existing.contains(u)).count();
    let additional=target.saturating_sub(fixed);
    if additional==0 {return Vec::new();}
    // Stable spreading avoids simply choosing the earliest-installed apps.
    uids.sort_unstable_by_key(|id| ((*id as u32).wrapping_mul(0x9e3779b1),*id));
    uids.into_iter().filter(|id| !existing.contains(id)).take(additional).collect()
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test] fn proportions_and_unknown() {
        let a:Vec<i32>=(10000..10010).collect();
        assert_eq!(plan(a.clone(),&[],100,150).len(),6);
        assert_eq!(plan(a.clone(),&[],0,150).len(),5);
        assert_eq!(plan(a.clone(),&[],u32::MAX,1).len(),1);
        assert_eq!(plan(a,&[],1,u32::MAX).len(),9);
    }
    #[test] fn fixed_preferences_and_bounds(){
        let a=vec![10000,10001,10002,10003,10003,42,20000];
        let p=plan(a.clone(),&[10000],1,1);
        assert_eq!(p.len(),1); assert!(!p.contains(&10000));
        assert_eq!(plan(a.clone(),&[10000,10001],1,1),Vec::<i32>::new());
        assert_eq!(p,plan(a,&[10000],1,1));
        assert!(plan(vec![10000],&[],1,1).is_empty());
    }
}

/// Historical byte demand is a planning hint, not a live rate or quota.
/// Existing preferences are never removed. Leave at least one default-routed app.
pub fn plan_weighted(uids:&[i32],weights:&[i64],existing:&[i32],wifi_kbps:u32,cell_kbps:u32)->Vec<i32>{
    if uids.len()!=weights.len(){return Vec::new();}
    let mut entries:Vec<(i32,u128)>=uids.iter().zip(weights).filter(|(id,_)|(10000..=19999).contains(*id))
        .map(|(&id,&bytes)|(id,bytes.max(1) as u128)).collect();
    entries.sort_unstable_by_key(|x|x.0);entries.dedup_by_key(|x|x.0);
    if entries.len()<2{return Vec::new();}
    let n=entries.len();
    let (w,m)=if wifi_kbps==0||cell_kbps==0{(1u128,1u128)}else{(wifi_kbps as u128,cell_kbps as u128)};
    let mut mobile_load=0u128;let mut wifi_load=0u128;let mut mobile_count=0usize;
    entries.retain(|(id,weight)|{if existing.contains(id){mobile_load+=*weight;mobile_count+=1;false}else{true}});
    entries.sort_unstable_by(|a,b|b.1.cmp(&a.1).then_with(||a.0.cmp(&b.0)));
    let mut result=Vec::new();
    for (index,(id,weight)) in entries.iter().copied().enumerate(){
        let prefer_mobile=(mobile_load+weight)*w<=(wifi_load+weight)*m;
        let last=index+1==entries.len();
        if mobile_count<n-1&&(prefer_mobile||(last&&mobile_count==0)){
            mobile_count+=1;mobile_load+=weight;result.push(id);
        }else{wifi_load+=weight;}
    }
    result
}
#[cfg(test)]mod weighted_tests{
    use super::*;
    #[test]fn separates_heavy_apps(){
        let ids=[10000,10001,10002,10003];
        let p=plan_weighted(&ids,&[100,95,1,1],&[],100,100);
        assert_ne!(p.contains(&10000),p.contains(&10001));
        assert!(!p.is_empty()&&p.len()<ids.len());
    }
    #[test]fn respects_fixed_and_invalid(){
        let ids=[10000,10001,10002,1];
        let p=plan_weighted(&ids,&[100,1,1,999],&[10000],1,1);
        assert!(!p.contains(&10000)&&!p.contains(&1)&&p.len()<2);
        assert!(plan_weighted(&ids,&[1],&[],1,1).is_empty());
    }
}
