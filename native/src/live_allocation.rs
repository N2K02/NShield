//! Conservative one-UID live allocation, based on historical short-window
//! demand, not a rate limiter or a claim that active sockets can be migrated.
use std::collections::BTreeSet;
pub fn choose(ids:&[i32],down:&[i64],up:&[i64],current:&[i32],locked:&[i32],capacity:[u32;4])->i32{
    choose_guarded(ids,down,up,current,locked,capacity,|_,_|true)
}

pub fn choose_guarded(ids:&[i32],down:&[i64],up:&[i64],current:&[i32],locked:&[i32],
    capacity:[u32;4],allow_destination:impl Fn(usize,[f64;2])->bool)->i32{
    let n=ids.len();
    if n<2||n>10000||down.len()!=n||up.len()!=n||capacity.contains(&0)||
        ids.iter().any(|u|!(10000..=19999).contains(u))||
        down.iter().chain(up).any(|v|*v<0){return 0}
    let all:BTreeSet<_>=ids.iter().copied().collect();
    let mobile:BTreeSet<_>=current.iter().copied().collect();
    let blocked:BTreeSet<_>=locked.iter().copied().collect();
    if all.len()!=n||!mobile.is_subset(&all)||!blocked.is_subset(&all)||mobile.len()==n{return 0}
    let mut loads=[[0.0_f64;2];2];let mut active=0;
    for (i,uid) in ids.iter().enumerate(){
        let side=usize::from(mobile.contains(uid));
        loads[side][0]+=down[i]as f64;loads[side][1]+=up[i]as f64;
        if down[i]>0||up[i]>0{active+=1}
    }
    if active<2||loads.iter().flatten().sum::<f64>()<1_048_576.0{return 0}
    let score=|l:[[f64;2];2]|{
        (l[0][0]/capacity[0]as f64).max(l[0][1]/capacity[1]as f64)
            .max(l[1][0]/capacity[2]as f64).max(l[1][1]/capacity[3]as f64)
    };
    let before=score(loads);let mut best=before;let mut result=0;
    for(i,&uid)in ids.iter().enumerate(){
        if blocked.contains(&uid)||(down[i]==0&&up[i]==0){continue}
        let from=usize::from(mobile.contains(&uid));let to=1-from;
        // Keep at least one eligible application on each link.
        if (from==0&&mobile.len()+1>=n)||(from==1&&mobile.len()<=1){continue}
        let mut next=loads;
        for (d,bytes) in [down[i],up[i]].into_iter().enumerate(){
            next[from][d]=(next[from][d]-bytes as f64).max(0.0);
            next[to][d]+=bytes as f64;
        }
        if !allow_destination(to,next[to]){continue}
        let cost=score(next);
        if cost<best && cost<=before*0.85{
            best=cost;result=if to==1{uid}else{-uid};
        }
    }
    result
}
#[cfg(test)]
mod tests{
    use super::*;
    #[test]fn moves_only_idle_candidate_when_improvement_is_material(){
        let ids=[10001,10002,10003,10004];
        assert_eq!(choose(&ids,&[8_000_000,4_000_000,0,0],&[0;4],&[10003],&[10001], [100,100,60,60]),10002);
        assert_eq!(choose(&ids,&[8_000_000,4_000_000,0,0],&[0;4],&[10003],&[10001,10002],[100,100,60,60]),0);
    }
    #[test]fn protects_existing_mobile_and_keeps_a_split(){
        let ids=[10001,10002,10003];
        assert_eq!(choose(&ids,&[1_000_000,4_000_000,4_000_000],&[0;3],&[10002,10003],&[10002],[100,100,30,30]),-10003);
        assert_eq!(choose(&ids,&[1_000_000,8_000_000,0],&[0;3],&[10002],&[],[100,100,30,30]),0);
    }
    #[test]fn refuses_sparse_or_invalid_inputs(){
        let ids=[10001,10002,10003];
        assert_eq!(choose(&ids,&[100,100,100],&[0;3],&[10003],&[],[1;4]),0);
        assert_eq!(choose(&ids,&[0,0,9_000_000],&[0;3],&[10003],&[],[1;4]),0);
        assert_eq!(choose(&ids,&[8_000_000;3],&[0;3],&[10004],&[],[1;4]),0);
        assert_eq!(choose(&ids,&[8_000_000;3],&[0;3],&[10003],&[],[0,1,1,1]),0);
    }
}
