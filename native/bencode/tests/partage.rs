// Partage P2P tests of the fork (tickets #390 to #392): same bytes as bencode 0.1.16, nesting limit.
extern crate bencode;

use bencode::util::ByteString;
use bencode::{Bencode, FromBencode, ToBencode, MAX_DEPTH};
use std::collections::BTreeMap;

fn dict(pairs: Vec<(&str, Bencode)>) -> Bencode {
    let mut m = BTreeMap::new();
    for (k, v) in pairs {
        m.insert(ByteString::from_str(k), v);
    }
    Bencode::Dict(m)
}

// The bytes below were produced by the rustc-serialize Encoder of the crates.io 0.1.16 package.
#[test]
fn writes_the_same_bytes_as_0_1_16() {
    let q = dict(vec![
        ("y", Bencode::ByteString(b"q".to_vec())),
        ("t", Bencode::ByteString(vec![0, 255, 128])),
        ("a", dict(vec![("id", Bencode::ByteString(b"abc".to_vec())), ("port", Bencode::Number(-6881))])),
        ("l", Bencode::List(vec![Bencode::Number(0), Bencode::List(vec![]), dict(vec![])])),
    ]);
    assert_eq!(
        q.to_bytes().unwrap(),
        b"d1:ad2:id3:abc4:porti-6881ee1:lli0eledee1:t3:\x00\xff\x801:y1:qe".to_vec()
    );
    assert_eq!(Bencode::Empty.to_bytes().unwrap(), Vec::<u8>::new());
    assert_eq!(Bencode::List(vec![Bencode::Empty, Bencode::Number(1)]).to_bytes().unwrap(), b"li1ee".to_vec());
}

#[test]
fn reads_back_what_it_writes() {
    let q = dict(vec![
        ("r", dict(vec![("values", Bencode::List(vec![Bencode::ByteString(vec![1, 2, 3, 4, 5, 6])]))])),
        ("n", Bencode::Number(i64::MIN)),
    ]);
    let bytes = q.to_bytes().unwrap();
    assert_eq!(bencode::from_buffer(&bytes).unwrap(), q);
    assert_eq!(i64::from_bencode(&Bencode::Number(7)).unwrap(), 7);
    assert_eq!("x".to_string().to_bencode(), Bencode::ByteString(b"x".to_vec()));
}

fn nested(levels: u32) -> Vec<u8> {
    let mut v = vec![b'l'; levels as usize];
    v.extend(vec![b'e'; levels as usize]);
    v
}

#[test]
fn accepts_the_deepest_allowed_nesting() {
    assert!(bencode::from_buffer(&nested(MAX_DEPTH)).is_ok());
}

#[test]
fn refuses_deeper_nesting_without_overflowing_the_stack() {
    // 2047 levels: the deepest a 2048-byte DHT packet can hold; 1 000 000: far past any stack
    for levels in [MAX_DEPTH + 1, 2047, 1_000_000] {
        let err = bencode::from_buffer(&nested(levels)).unwrap_err();
        assert!(err.msg.contains("Nesting deeper than"), "{}", err.msg);
    }
    let mut d = b"d1:a".to_vec();
    d.extend(nested(MAX_DEPTH));
    d.push(b'e');
    assert!(bencode::from_buffer(&d).is_err());
}

#[test]
fn still_refuses_broken_input() {
    for bad in [&b"l"[..], b"i12", b"3:ab", b"de1:a", b"i1ei2e"] {
        assert!(bencode::from_buffer(bad).is_err(), "{:?}", bad);
    }
}

// Found by the review of this fork: in 0.1.16 these 18 to 27-byte DHT packets aborted the
// process (allocation of the announced length), panicked (capacity overflow) or, in release,
// read a wrapped number as a valid value.
#[test]
fn refuses_huge_lengths_and_numbers_without_aborting() {
    for bad in [
        &b"d1:a999999999999:e"[..],
        b"d1:a99999999999999999999:e",
        b"d1:a18446744073709551615:e",
        b"d1:ai99999999999999999999ee",
        b"d1:ai-99999999999999999999ee",
        b"9223372036854775808:",
    ] {
        assert!(bencode::from_buffer(bad).is_err(), "{:?}", String::from_utf8_lossy(bad));
    }
    assert_eq!(bencode::from_buffer(b"i9223372036854775807e").unwrap(), Bencode::Number(i64::MAX));
    assert_eq!(bencode::from_buffer(b"i-9223372036854775808e").unwrap(), Bencode::Number(i64::MIN));
    assert!(bencode::from_buffer(b"5:abc").is_err());
}

#[test]
fn writes_a_deep_value_without_recursion() {
    let mut v = Bencode::Number(1);
    for _ in 0..100_000 {
        v = Bencode::List(vec![v]);
    }
    let bytes = v.to_bytes().unwrap();
    assert_eq!(bytes.len(), 100_000 * 2 + 3);
    std::mem::forget(v); // Drop of 100 000 nested lists recurses (ordinary Rust drop): not tested here
}
