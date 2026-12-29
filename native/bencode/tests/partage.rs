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

#[test]
fn writes_a_deep_value_without_recursion() {
    let mut v = Bencode::Number(1);
    for _ in 0..100_000 {
        v = Bencode::List(vec![v]);
    }
    let bytes = v.to_bytes().unwrap();
    assert_eq!(bytes.len(), 100_000 * 2 + 3);
    std::mem::forget(v); // dropping 100 000 nested boxes recursively is std's business, not ours
}
