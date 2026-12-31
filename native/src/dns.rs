//! Strict uncompressed single-question DNS query handling; no packet-derived allocation above 255 bytes.
pub(crate) fn question(p:&[u8]) -> Option<(String,usize)> {
    if p.len()<17 || p.len()>4096 || p[4..6]!=[0,1] {return None;}
    let mut pos=12; let mut name=String::new();
    loop {
        let n=*p.get(pos)? as usize; pos+=1;
        if n==0 {break;}
        if n>63 || pos+n>p.len() || name.len()+n+1>253 {return None;}
        if !name.is_empty(){name.push('.');}
        for &b in &p[pos..pos+n] { if !b.is_ascii_alphanumeric() && b!=b'-' && b!=b'_' {return None;} name.push((b as char).to_ascii_lowercase()); }
        pos+=n;
    }
    if name.is_empty() || pos+4>p.len() {return None;}
    Some((name,pos+4))
}
pub fn truncated(q:&[u8])->Option<Vec<u8>>{
    let mut r=error(q,2)?;r[2]|=2;r[3]&=0xf0;Some(r)
}
pub fn valid_query(p:&[u8])->bool {p.len()>=12 && p[2]&0xf8==0 && p[6..10]==[0,0,0,0] && question(p).is_some()}
pub fn blocked(p:&[u8],rules:&str)->bool {
    if !valid_query(p){return false;}
    let Some((name,_))=question(p) else {return false};
    rules.lines().take(4096).map(|r|r.trim().trim_end_matches('.').to_ascii_lowercase()).filter(|r|!r.is_empty() && r.len()<=253).any(|r|name==r || name.strip_suffix(&r).is_some_and(|prefix|prefix.ends_with('.')))
}
pub fn error(q:&[u8],code:u8)->Option<Vec<u8>> {
    if !valid_query(q) || !matches!(code,2|3|5){return None;}
    let (_,end)=question(q)?;
    let mut r=q[..end].to_vec();r[2]=(q[2]&1)|0x80;r[3]=0x80|code;r[6..12].fill(0);Some(r)
}
pub fn matches(q:&[u8],a:&[u8])->bool {
    if !valid_query(q)||a.len()<12||a.len()>4096||q[..2]!=a[..2]||a[2]&0xf8!=0x80{return false;}
    match(question(q),question(a)){(Some((qn,qe)),Some((an,ae)))=>qn==an&&q[qe-4..qe]==a[ae-4..ae],_=>false}
}
#[cfg(test)]
mod tests{
    use super::*;
    fn q()->Vec<u8>{vec![1,2,1,0,0,1,0,0,0,0,0,0,3,b'w',b'w',b'w',7,b'e',b'x',b'a',b'm',b'p',b'l',b'e',3,b'c',b'o',b'm',0,0,1,0,1]}
    #[test]fn rules(){let q=q();assert!(blocked(&q,"EXAMPLE.COM."));assert!(!blocked(&q,"ample.com"));assert!(!blocked(&q,""));assert!(matches(&q,&error(&q,3).unwrap()));}
    #[test]fn malformed(){let q=q();for n in 0..q.len(){assert!(!valid_query(&q[..n]));}let mut c=q.clone();c[12]=0xc0;assert!(!valid_query(&c));let mut a=error(&q,2).unwrap();a[0]=3;assert!(!matches(&q,&a));}
}
