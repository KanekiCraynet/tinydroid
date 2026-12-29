//! Who signed an APK, verified. A certificate is only reported when the
//! APK Signature Scheme v2/v3 signing block proves it: the content digest
//! in the signed data matches the file, a signature over the signed data
//! verifies with the signer's public key, and that key is the one in the
//! certificate. Anything else -- unsigned, tampered, a copied certificate
//! in a forged block, or v1 (JAR) signing alone, which is not verified
//! here -- reports no signer, so callers refuse instead of trusting it.
//! The price is reading the whole file once per install check; installs
//! are rare next to launches, and a wrong signer inherits user data.
//!
//! `reported` is the other question: who an already-installed app says
//! signed it, for signature reporting at runtime. That reads the
//! certificate out of the v2/v3 block or the v1 PKCS#7 file without
//! hashing the whole APK on every boot, and it must never decide an
//! install or an update: those callers use `read` and fail closed.
use crate::crypto::{Hash, SHA256, SHA512};
use crate::natives::bn;
use crate::zip::Zip;
/// First `n` bytes behind a length prefix of 32 bits, and what follows.
fn part(b: &[u8]) -> Option<(&[u8], &[u8])> { let n = u32::from_le_bytes(b.get(..4)?.try_into().ok()?) as usize; Some((b.get(4..4 + n)?, &b[4 + n..])) }
fn at(d: &'static [u8], o: usize, n: usize) -> &'static [u8] { crate::mem::at(d, o, n); &d[o..o + n] }
/// One DER element: tag, content, whole element, rest.
fn der(b: &[u8]) -> Option<(u8, &[u8], &[u8], &[u8])> {
    let (t, l) = (*b.first()?, *b.get(1)? as usize);
    let (h, n) = if l < 128 { (2, l) } else { let k = l & 127; if k > 4 { return None; } (2 + k, b.get(2..2 + k)?.iter().fold(0usize, |a, x| a << 8 | *x as usize)) };
    Some((t, b.get(h..h + n)?, &b[..h + n], &b[h + n..]))
}
fn hash(kind: u8, d: &[u8]) -> Vec<u8> { let mut h = Hash::new(kind); h.update(d); h.finish() }
/// The chunked content digest of the signing scheme: three sections, each
/// in 1 MiB chunks, the end-of-central-directory with its directory offset
/// put back to where the signing block starts.
fn content_digest(z: &Zip, start: usize, kind: u8) -> Option<Vec<u8>> {
    let d = z.data;
    let eocd = (d.len().saturating_sub(66000)..=d.len().checked_sub(22)?).rev().find(|e| d[*e..].starts_with(b"PK\x05\x06"))?;
    if z.cd > eocd || start > z.cd { return None; }
    let mut end = d[eocd..].to_vec();
    end[16..20].copy_from_slice(&(start as u32).to_le_bytes());
    let mut digests = Vec::new();
    for section in [&d[..start], &d[z.cd..eocd], &end[..]] {
        for chunk in section.chunks(1 << 20) {
            let mut h = Hash::new(kind);
            h.update(&[0xa5]); h.update(&(chunk.len() as u32).to_le_bytes()); h.update(chunk);
            digests.push(h.finish());
        }
    }
    let mut h = Hash::new(kind);
    h.update(&[0x5a]); h.update(&(digests.len() as u32).to_le_bytes());
    for x in &digests { h.update(x); }
    Some(h.finish())
}
/// The signing block: None when there is none, Some(None) when there is
/// one but it is malformed or absurdly large, else its start and pairs.
fn block(z: &Zip) -> Option<Option<(usize, Vec<(u32, &[u8])>)>> {
    let cd = z.cd;
    if cd <= 32 { return None; }
    let foot = at(z.data, cd - 24, 24);
    if !foot.ends_with(b"APK Sig Block 42") { return None; }
    let n = u64::from_le_bytes(foot[..8].try_into().unwrap()) as usize;
    // n counts from after the leading size field, so the block needs
    // n + 8 bytes before the directory; n == cd would underflow below.
    // A real block is kilobytes; cap it so a forged one bounds no work.
    if !(24..=16 << 20).contains(&n) || n + 8 > cd { return Some(None); }
    let start = cd - n - 8;
    let mut b = at(z.data, cd - n, n - 24);
    let mut found: Vec<(u32, &[u8])> = vec![];
    while b.len() > 12 {
        if found.len() >= 64 { return Some(None); }
        let l = u64::from_le_bytes(b[..8].try_into().unwrap()) as usize;
        if l < 4 || l > b.len() - 8 { break; }
        found.push((u32::from_le_bytes(b[8..12].try_into().unwrap()), &b[12..8 + l]));
        b = &b[8 + l..];
    }
    Some(Some((start, found)))
}
const SCHEMES: [(u32, u32); 3] = [(0x1b93_ad61, 3), (0xf053_68c0, 3), (0x7109_871a, 2)];
/// (scheme, certificates in DER), only for a signer that verifies.
pub fn read(z: &Zip) -> Option<(u32, Vec<Vec<u8>>)> {
    let (start, found) = block(z)??;
    // A block that is there but does not verify is a refusal, not a reason
    // to fall back to an older scheme or to the v1 certificates.
    for (id, scheme) in SCHEMES {
        if let Some(v) = found.iter().find(|f| f.0 == id) { return verified(z, start, scheme, v.1).map(|c| (scheme, c)); }
    }
    None
}
/// (scheme, certificates in DER) as the APK states them, unverified:
/// runtime signature reporting for an app that is already installed,
/// including v1-only and system apps. Never an install decision.
pub fn reported(z: &Zip) -> Option<(u32, Vec<Vec<u8>>)> {
    match block(z) {
        Some(Some((_, found))) => {
            for (id, scheme) in SCHEMES {
                if let Some(v) = found.iter().find(|f| f.0 == id) { return stated(scheme, v.1).map(|c| (scheme, c)); }
            }
            // A present block with no recognised scheme pair is still a
            // signing block: it must not fall through to v1 certificates
            // that anybody could have copied into the archive.
            return None;
        }
        // A malformed block does not fall back to v1 certificates that
        // anybody could have copied into the archive.
        Some(None) => return None,
        None => {}
    }
    v1(z).map(|c| (1, c))
}
/// The certificates a v2/v3 block states, with the same shape and caps
/// as verification but no content digest and no signature check.
fn stated(scheme: u32, v: &[u8]) -> Option<Vec<Vec<u8>>> {
    let mut l = part(v)?.0;
    let mut o = vec![];
    while !l.is_empty() {
        if o.len() >= 8 { return None; }
        let (signer, r) = part(l)?;
        let (signed, x) = part(signer)?;
        let x = if scheme == 3 { x.get(8..)? } else { x };
        let (_, x) = part(x)?;
        let (key, _) = part(x)?;
        let (_, x) = part(signed)?;
        let (certs, _) = part(x)?;
        let cert = part(certs)?.0;
        if cert.len() > 65536 || key.len() > 16384 || spki_of(cert)? != key { return None; }
        o.push(cert.to_vec());
        l = r;
    }
    if o.is_empty() { None } else { Some(o) }
}
/// The certificates in the v1 (JAR) signature files, unverified.
fn v1(z: &Zip) -> Option<Vec<Vec<u8>>> {
    let mut o: Vec<Vec<u8>> = vec![];
    for i in 0..z.count {
        let e = crate::zip::Entry::at(z.nth(i));
        let name = std::str::from_utf8(e.name).unwrap_or("");
        let upper = name.to_ascii_uppercase();
        if !upper.starts_with("META-INF/") || !(upper.ends_with(".RSA") || upper.ends_with(".DSA") || upper.ends_with(".EC")) { continue; }
        if o.len() >= 8 || e.size > 1 << 20 { return None; }
        let data = z.read(name)?;
        if data.len() > 1 << 20 { return None; }
        o.extend(pkcs7_certs(&data)?);
        if o.len() > 8 { return None; }
    }
    if o.is_empty() { None } else { Some(o) }
}
/// Certificates out of a PKCS#7 SignedData: ContentInfo, then inside it
/// version, digest algorithms, content, and the [0] certificate set.
fn pkcs7_certs(d: &[u8]) -> Option<Vec<Vec<u8>>> {
    let (_, content, _, _) = der(d)?;
    let (_, _, _, r) = der(content)?;
    let (t, explicit, _, _) = der(r)?;
    if t != 0xa0 { return None; }
    let (_, signed, _, _) = der(explicit)?;
    let mut b = signed;
    for _ in 0..3 { b = der(b)?.3; }
    let (t, certs, _, _) = der(b)?;
    if t != 0xa0 { return None; }
    let (mut o, mut c) = (vec![], certs);
    while !c.is_empty() {
        let (t, _, whole, r) = der(c)?;
        if t == 0x30 {
            if whole.len() > 65536 || o.len() >= 8 { return None; }
            o.push(whole.to_vec());
        }
        c = r;
    }
    if o.is_empty() { None } else { Some(o) }
}
fn verified(z: &Zip, start: usize, scheme: u32, v: &[u8]) -> Option<Vec<Vec<u8>>> {
    let mut l = part(v)?.0;
    let mut o = vec![];
    // The whole file is hashed at most once per digest kind, however
    // many signers and signature records the block claims.
    let mut wants: [Option<Vec<u8>>; 2] = [None, None];
    while !l.is_empty() {
        if o.len() >= 8 { return None; }
        let (signer, r) = part(l)?;
        let (signed, x) = part(signer)?;
        // v3 puts the SDK range it applies to between the signed data
        // and the signatures.
        let x = if scheme == 3 { x.get(8..)? } else { x };
        let (sigs, x) = part(x)?;
        let (key, _) = part(x)?;
        let (digests, x) = part(signed)?;
        let (certs, _) = part(x)?;
        let cert = part(certs)?.0;
        // The key that signed must be the certificate's key, or anybody
        // could sign with their own key and embed somebody else's name.
        if cert.len() > 65536 || key.len() > 16384 || signed.len() > 4 << 20 || spki_of(cert)? != key { return None; }
        let mut ok = false;
        let (mut s, mut records) = (sigs, 0);
        while !s.is_empty() {
            records += 1;
            if records > 16 { return None; }
            let (sig, r) = part(s)?;
            s = r;
            let alg = u32::from_le_bytes(sig.get(..4)?.try_into().ok()?);
            let Some(kind) = (match alg { 0x0101 | 0x0103 | 0x0201 => Some(SHA256), 0x0102 | 0x0104 | 0x0202 => Some(SHA512), _ => None }) else { continue };
            let Some(sig) = part(&sig[4..]).map(|x| x.0) else { continue };
            if !signature(alg, kind, key, signed, sig) { continue; }
            let slot = &mut wants[(kind == SHA512) as usize];
            if slot.is_none() { *slot = content_digest(z, start, kind); }
            let want = slot.as_ref()?;
            let (mut d, mut entries) = (digests, 0);
            while !d.is_empty() {
                entries += 1;
                if entries > 16 { return None; }
                let (entry, r) = part(d)?;
                d = r;
                // Each entry names the signature algorithm it belongs to
                // and carries the digest length-prefixed.
                if entry.len() > 4 && u32::from_le_bytes(entry[..4].try_into().unwrap()) == alg && part(&entry[4..]).map_or(false, |d| d.0 == want.as_slice()) { ok = true; }
            }
        }
        if !ok { return None; }
        o.push(cert.to_vec());
        l = r;
    }
    if o.is_empty() { None } else { Some(o) }
}
/// The subjectPublicKeyInfo element of a DER certificate.
fn spki_of(cert: &[u8]) -> Option<&[u8]> {
    let tbs = der(der(cert)?.1)?.1;
    let mut b = tbs;
    let mut i = 0;
    loop {
        let (t, _, whole, r) = der(b)?;
        if t == 0xa0 && i == 0 { b = r; continue; }
        if i == 5 { return Some(whole); }
        i += 1;
        b = r;
    }
}
/// (algorithm OID content, parameters element, key bytes) of a public key.
fn key_parts(key: &[u8]) -> Option<(&[u8], &[u8], &[u8])> {
    let mut b = der(key)?.1;
    let alg = der(b)?.1;
    b = der(b)?.3;
    let bits = der(b)?.1;
    if bits.first() != Some(&0) { return None; }
    let oid = der(alg)?.1;
    let params = der(alg)?.3;
    Some((oid, params, &bits[1..]))
}
fn signature(alg: u32, kind: u8, key: &[u8], signed: &[u8], sig: &[u8]) -> bool {
    let Some((oid, params, k)) = key_parts(key) else { return false };
    match alg {
        0x0101..=0x0104 if oid == b"\x2a\x86\x48\x86\xf7\x0d\x01\x01\x01" => rsa(alg, kind, k, signed, sig),
        0x0201..=0x0202 if oid == b"\x2a\x86\x48\xce\x3d\x02\x01" && der(params).map_or(false, |p| p.1 == b"\x2a\x86\x48\xce\x3d\x03\x01\x07") => ecdsa(kind, k, signed, sig),
        _ => false,
    }
}
fn int(b: &[u8]) -> Vec<u32> { bn::from_be(b) }
fn padded(a: &[u32], n: usize) -> Vec<u8> { let b = bn::bytes_be(a); let mut o = vec![0; n.saturating_sub(b.len())]; o.extend(b); o }
fn rsa(alg: u32, kind: u8, k: &[u8], signed: &[u8], sig: &[u8]) -> bool {
    let Some((_, modulus, _, r)) = der(der(k).map_or(&[][..], |x| x.1)) else { return false };
    let Some((_, exponent, _, _)) = der(r) else { return false };
    let (m, e) = (int(modulus), int(exponent));
    // Bound the exponentiation: no modulus past 8192 bits, no exponent
    // past 64 bits, and no exponent of 1, which anybody can forge for.
    let mlen = modulus.iter().skip_while(|x| **x == 0).count();
    let elen = exponent.iter().skip_while(|x| **x == 0).count();
    if m.is_empty() || e.is_empty() || mlen > 1024 || elen > 8 || e == [1] || sig.len() > modulus.len() || !bn::cmp(&int(sig), &m).is_lt() { return false; }
    let top = modulus.iter().find(|x| **x != 0).copied().unwrap_or(0);
    let modulus_bits = (mlen - 1) * 8 + (8 - top.leading_zeros() as usize);
    let em = padded(&bn::modexp(&int(sig), &e, &m), modulus.iter().skip_while(|x| **x == 0).count());
    let digest = hash(kind, signed);
    if alg == 0x0103 || alg == 0x0104 {
        let prefix: &[u8] = if kind == SHA256 { b"\x30\x31\x30\x0d\x06\x09\x60\x86\x48\x01\x65\x03\x04\x02\x01\x05\x00\x04\x20" } else { b"\x30\x51\x30\x0d\x06\x09\x60\x86\x48\x01\x65\x03\x04\x02\x03\x05\x00\x04\x40" };
        let tail = [prefix, &digest].concat();
        return em.len() > tail.len() + 10 && em[0] == 0 && em[1] == 1 && em[2..em.len() - tail.len() - 1].iter().all(|x| *x == 0xff) && em[em.len() - tail.len() - 1] == 0 && em.ends_with(&tail);
    }
    pss(&em, modulus_bits, kind, &digest)
}
/// EMSA-PSS verification (RFC 8017 9.1.2), salt as long as the digest,
/// as the signing scheme uses. `em` is the RSA result padded to the
/// modulus length; the encoded message itself is emLen octets, where
/// emBits is one less than the modulus bit length, so a modulus whose
/// bit length is 1 mod 8 leaves a leading zero octet outside it.
fn pss(em: &[u8], modulus_bits: usize, kind: u8, digest: &[u8]) -> bool {
    let hlen = digest.len();
    if modulus_bits == 0 { return false; }
    let em_len = (modulus_bits + 6) / 8; // ceil((modulus_bits - 1) / 8)
    if em.len() < em_len || em[..em.len() - em_len].iter().any(|x| *x != 0) { return false; }
    let em = &em[em.len() - em_len..];
    if em.len() < 2 * hlen + 2 || *em.last().unwrap() != 0xbc { return false; }
    let (masked, h) = em.split_at(em.len() - hlen - 1);
    let h = &h[..hlen];
    // The 8*emLen - emBits leftmost bits lie outside the encoded
    // message: the encoder clears them in maskedDB, so a set bit there
    // is inconsistent. After unmasking those positions hold MGF bits,
    // not zeros, so they are cleared in DB without being checked.
    // Clearing only the top bit would leave the rest of them in the
    // padding check for any modulus whose bit length is not a
    // multiple of 8, refusing valid signatures and accepting a
    // maskedDB whose other leading bits were tampered with.
    let leading = 8 * em_len - (modulus_bits - 1);
    if leading > 0 && masked[0] >> (8 - leading) != 0 { return false; }
    let mut db: Vec<u8> = masked.iter().zip(mgf1(kind, h, masked.len())).map(|(a, b)| a ^ b).collect();
    if leading > 0 { db[0] &= 0xff >> leading; }
    let salt = &db[db.len() - hlen..];
    if db[..db.len() - hlen - 1].iter().any(|x| *x != 0) || db[db.len() - hlen - 1] != 1 { return false; }
    let mut m = vec![0; 8];
    m.extend(digest);
    m.extend(salt);
    hash(kind, &m) == h
}
fn mgf1(kind: u8, seed: &[u8], n: usize) -> Vec<u8> {
    let mut o = Vec::new();
    let mut c = 0u32;
    while o.len() < n { let mut h = Hash::new(kind); h.update(seed); h.update(&c.to_be_bytes()); o.extend(h.finish()); c += 1; }
    o.truncate(n);
    o
}
// ECDSA over P-256, the only curve the signing scheme names.
type N = Vec<u32>;
fn hex(s: &str) -> N { bn::from_be(&(0..s.len() / 2).map(|i| u8::from_str_radix(&s[2 * i..2 * i + 2], 16).unwrap()).collect::<Vec<_>>()) }
fn p256() -> N { hex("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff") }
fn fadd(a: &N, b: &N, p: &N) -> N { let s = bn::add(a, b); if bn::cmp(&s, p).is_lt() { s } else { bn::sub(&s, p) } }
fn fsub(a: &N, b: &N, p: &N) -> N { if bn::cmp(a, b).is_lt() { bn::sub(&bn::add(a, p), b) } else { bn::sub(a, b) } }
fn fmul(a: &N, b: &N, p: &N) -> N { bn::divrem(&bn::mul(a, b), p).1 }
fn finv(a: &N, p: &N) -> N { bn::modexp(a, &bn::sub(p, &[2]), p) }
type Pt = Option<(N, N)>;
fn padd(a: &Pt, b: &Pt, p: &N) -> Pt {
    let (x1, y1) = match a { Some(v) => v, None => return b.clone() };
    let (x2, y2) = match b { Some(v) => v, None => return a.clone() };
    let slope = if x1 == x2 {
        if fadd(y1, y2, p).is_empty() { return None; }
        fmul(&fadd(&fmul(&fmul(x1, x1, p), &vec![3], p), &bn::sub(p, &vec![3]), p), &finv(&fadd(y1, y1, p), p), p)
    } else {
        fmul(&fsub(y2, y1, p), &finv(&fsub(x2, x1, p), p), p)
    };
    let x = fsub(&fsub(&fmul(&slope, &slope, p), x1, p), x2, p);
    let y = fsub(&fmul(&slope, &fsub(x1, &x, p), p), y1, p);
    Some((x, y))
}
fn pmul(k: &N, a: &Pt, p: &N) -> Pt {
    let mut r: Pt = None;
    let mut cur = a.clone();
    for i in 0..256 {
        if k.get(i / 32).map_or(0, |v| v >> (i % 32) & 1) != 0 { r = padd(&r, &cur, p); }
        cur = padd(&cur, &cur, p);
    }
    r
}
fn ecdsa(kind: u8, k: &[u8], signed: &[u8], sig: &[u8]) -> bool {
    if k.len() != 65 || k[0] != 4 { return false; }
    let p = p256();
    let q: Pt = Some((int(&k[1..33]), int(&k[33..65])));
    let (qx, qy) = q.clone().unwrap();
    // the point must be on the curve: y^2 = x^3 - 3x + b
    let b = hex("5ac635d8aa3a93e7b3ebbd55769886bc651d06b0cc53b0f63bce3c3e27d2604b");
    if fmul(&qy, &qy, &p) != fadd(&fsub(&fmul(&fmul(&qx, &qx, &p), &qx, &p), &fmul(&vec![3], &qx, &p), &p), &b, &p) { return false; }
    let Some((_, body, _, _)) = der(sig) else { return false };
    let Some((_, rb, _, r)) = der(body) else { return false };
    let Some((_, sb, _, _)) = der(r) else { return false };
    let (r, s) = (int(rb), int(sb));
    let n = hex("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551");
    if r.is_empty() || s.is_empty() || !bn::cmp(&r, &n).is_lt() || !bn::cmp(&s, &n).is_lt() { return false; }
    let digest = hash(kind, signed);
    let z = bn::divrem(&int(&digest[..32.min(digest.len())]), &n).1;
    let w = bn::modexp(&s, &bn::sub(&n, &[2]), &n);
    let g: Pt = Some((hex("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296"), hex("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5")));
    let u1 = bn::divrem(&bn::mul(&z, &w), &n).1;
    let u2 = bn::divrem(&bn::mul(&r, &w), &n).1;
    match padd(&pmul(&u1, &g, &p), &pmul(&u2, &q, &p), &p) {
        Some((x, _)) => bn::divrem(&x, &n).1 == r,
        None => false,
    }
}
#[cfg(test)]
mod tests {
    #[test]
    fn fixtures() {
        // Signed, tampered, forged and unsigned APKs made with apksigner;
        // the folder is named from outside so no binary fixture is kept here.
        let Ok(dir) = std::env::var("TINYDROID_CERT_FIXTURES") else { return };
        for (name, ok) in [("signed-v2.apk", true), ("signed-v3.apk", true), ("signed-ec.apk", true), ("signed-all.apk", true), ("signed-rsa4096.apk", true), ("signed-ec-v3.apk", true), ("signed-pss.apk", true), ("signed-v1.apk", false), ("tampered.apk", false), ("forged.apk", false), ("unsigned.apk", false)] {
            let data: &'static [u8] = Box::leak(std::fs::read(format!("{dir}/{name}")).unwrap().into_boxed_slice());
            let z = crate::zip::Zip::parse(data, name).unwrap();
            assert_eq!(super::read(&z).is_some(), ok, "{name}");
            // Reporting reads the stated certificate of every signed
            // fixture, v1-only included, and none of the unsigned one.
            assert_eq!(super::reported(&z).is_some(), name != "unsigned.apk", "reported {name}");
        }
    }
    fn zip_with(cd: usize, n: u64) -> crate::zip::Zip {
        // A signing-block footer claiming n bytes, then an empty
        // central directory: enough for Zip::parse and block().
        let mut d = vec![0u8; cd];
        d[cd - 24..cd - 16].copy_from_slice(&n.to_le_bytes());
        d[cd - 16..cd].copy_from_slice(b"APK Sig Block 42");
        d.extend_from_slice(b"PK\x05\x06");
        d.extend_from_slice(&[0; 12]);
        d.extend_from_slice(&(cd as u32).to_le_bytes());
        d.extend_from_slice(&[0; 2]);
        let data: &'static [u8] = Box::leak(d.into_boxed_slice());
        crate::zip::Zip::parse(data, "crafted").unwrap()
    }
    #[test]
    fn block_size_cannot_underflow() {
        // n == cd used to compute cd - n - 8 and panic; an absurd n
        // past the cap is a refusal too, never a wrap or a huge read.
        for n in [64, 63, 57, u64::MAX, 17 << 20] {
            let z = zip_with(64, n);
            assert!(super::read(&z).is_none(), "n={n}");
            assert!(super::reported(&z).is_none(), "reported n={n}");
        }
    }
    #[test]
    fn unrecognised_block_does_not_fall_back_to_v1() {
        // The same v1 certificate, with and without a footer-valid
        // signing block whose only pair is not a scheme: without the
        // block it is reported, with the block nothing is, because a
        // present but unusable block never falls back to v1.
        let cert = der(0x30, b"fake-cert");
        let signed = der(0x30, &[der(0x02, &[1]), der(0x31, &[]), der(0x30, &[]), der(0xa0, &cert)].concat());
        let pkcs7 = der(0x30, &[der(0x06, &[0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x07, 0x02]), der(0xa0, &signed)].concat());
        let build = |block: bool| {
            let name = b"META-INF/CERT.RSA";
            let mut d = Vec::new();
            d.extend_from_slice(b"PK\x03\x04"); d.extend_from_slice(&[0; 22]);
            d.extend_from_slice(&(name.len() as u16).to_le_bytes()); d.extend_from_slice(&[0; 2]);
            d.extend_from_slice(name); d.extend_from_slice(&pkcs7);
            if block {
                let n = 44u64; // one pair of 20 bytes, plus the 24-byte footer
                d.extend_from_slice(&n.to_le_bytes());
                d.extend_from_slice(&12u64.to_le_bytes()); d.extend_from_slice(&0x1234_5678u32.to_le_bytes()); d.extend_from_slice(&[0; 8]);
                d.extend_from_slice(&n.to_le_bytes()); d.extend_from_slice(b"APK Sig Block 42");
            }
            let cd = d.len();
            let mut e = vec![0u8; 46];
            e[..4].copy_from_slice(b"PK\x01\x02");
            e[20..24].copy_from_slice(&(pkcs7.len() as u32).to_le_bytes());
            e[24..28].copy_from_slice(&(pkcs7.len() as u32).to_le_bytes());
            e[28..30].copy_from_slice(&(name.len() as u16).to_le_bytes());
            d.extend_from_slice(&e); d.extend_from_slice(name);
            let size = d.len() - cd;
            d.extend_from_slice(b"PK\x05\x06"); d.extend_from_slice(&[0; 6]);
            d.extend_from_slice(&1u16.to_le_bytes());
            d.extend_from_slice(&(size as u32).to_le_bytes());
            d.extend_from_slice(&(cd as u32).to_le_bytes());
            d.extend_from_slice(&[0; 2]);
            let data: &'static [u8] = Box::leak(d.into_boxed_slice());
            crate::zip::Zip::parse(data, "crafted").unwrap()
        };
        assert_eq!(super::reported(&build(false)).map(|x| x.0), Some(1));
        assert!(super::reported(&build(true)).is_none());
        assert!(super::read(&build(true)).is_none());
    }
    fn der(tag: u8, body: &[u8]) -> Vec<u8> {
        let mut o = vec![tag];
        if body.len() < 128 { o.push(body.len() as u8); } else { o.push(0x81); o.push(body.len() as u8); }
        o.extend_from_slice(body);
        o
    }
    #[test]
    fn pkcs7_certificates_are_read() {
        let cert = der(0x30, b"fake-cert");
        let signed = der(0x30, &[der(0x02, &[1]), der(0x31, &[]), der(0x30, &[]), der(0xa0, &cert)].concat());
        let pkcs7 = der(0x30, &[der(0x06, &[0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x07, 0x02]), der(0xa0, &signed)].concat());
        assert_eq!(super::pkcs7_certs(&pkcs7), Some(vec![cert]));
        assert_eq!(super::pkcs7_certs(&pkcs7[..pkcs7.len() - 1]), None);
    }
    #[test]
    fn pss_leading_bits_follow_modulus() {
        // Crafted encoded messages, no key needed: DB is zero padding,
        // 0x01 and a digest-length salt, masked with MGF1, its leading
        // bits cleared as the encoder clears them. The salt is searched
        // so the MGF's leading bits are exactly `want`, which is what
        // the unmasked DB then carries in those positions.
        let digest = super::hash(super::SHA256, b"signed");
        let build = |modulus_bits: usize, top_mask: u8, want: u8| -> Vec<u8> {
            let db_len = (modulus_bits + 6) / 8 - 33;
            for n in 0u32.. {
                let mut salt = vec![0u8; 32];
                salt[..4].copy_from_slice(&n.to_be_bytes());
                let mut m = vec![0; 8];
                m.extend(&digest);
                m.extend(&salt);
                let h = super::hash(super::SHA256, &m);
                let mask = super::mgf1(super::SHA256, &h, db_len);
                if mask[0] & top_mask != want { continue; }
                let mut db = vec![0u8; db_len];
                db[db_len - 33] = 1;
                db[db_len - 32..].copy_from_slice(&salt);
                let mut em: Vec<u8> = db.iter().zip(&mask).map(|(a, b)| a ^ b).collect();
                em[0] &= !top_mask;
                em.extend(&h);
                em.push(0xbc);
                return em;
            }
            unreachable!()
        };
        // 2035-bit modulus: emLen 255, six leading bits. The MGF sets
        // exactly one of them, so clearing only the top bit would leave
        // it in the padding and refuse this valid message, while
        // setting that bit in maskedDB would unmask to clean padding
        // and be accepted without the leading-bit check.
        let em = build(2035, 0xfc, 0x04);
        assert!(super::pss(&em, 2035, super::SHA256, &digest));
        let mut bad = em.clone();
        bad[0] |= 0x04;
        assert!(!super::pss(&bad, 2035, super::SHA256, &digest));
        // 2048-bit modulus: the usual single leading bit.
        let em = build(2048, 0x80, 0x80);
        assert!(super::pss(&em, 2048, super::SHA256, &digest));
        let mut bad = em.clone();
        bad[0] |= 0x80;
        assert!(!super::pss(&bad, 2048, super::SHA256, &digest));
        // 2049-bit modulus: emLen 256 inside a 257-octet result, no
        // leading bits, and the octet outside the message must be zero.
        let mut em = vec![0u8];
        em.extend(build(2049, 0, 0));
        assert!(super::pss(&em, 2049, super::SHA256, &digest));
        em[0] = 1;
        assert!(!super::pss(&em, 2049, super::SHA256, &digest));
    }
    #[test]
    fn rsa_work_is_bounded() {
        // A key whose exponent is enormous, and one whose exponent is
        // 1: both refused before any exponentiation happens.
        let key = |e: &[u8]| der(0x30, &[der(0x02, &[0x80; 256]), der(0x02, e)].concat());
        assert!(!super::rsa(0x0103, super::SHA256, &key(&[1; 64]), b"signed", &[1; 256]));
        assert!(!super::rsa(0x0103, super::SHA256, &key(&[1]), b"signed", &[1; 256]));
        assert!(!super::rsa(0x0103, super::SHA256, &der(0x30, &[der(0x02, &[0x80; 2048]), der(0x02, &[1, 0, 1])].concat()), b"signed", &[1; 256]));
    }
}
