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
