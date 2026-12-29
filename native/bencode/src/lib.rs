// Copyright 2014 Arjan Topolovec
//
// Licensed under the Apache License, Version 2.0 <LICENSE-APACHE or
// http://www.apache.org/licenses/LICENSE-2.0> or the MIT license
// <LICENSE-MIT or http://opensource.org/licenses/MIT>, at your
// option. This file may not be copied, modified, or distributed
// except according to those terms.

// Partage P2P: bencode 0.1.16 (crates.io, same code) without rustc-serialize, which is unmaintained
// (RUSTSEC-2025-0025) and carries RUSTSEC-2022-0004. Removed: the rustc-serialize Encoder and
// Decoder (encode, Encoder, Decoder, DecoderError), unused by ipv8-rust-tunnels. Changed:
// Bencode::to_writer writes the same bytes without the Encoder, and the parser refuses a value
// nested deeper than MAX_DEPTH instead of recursing without limit, and returns an error where it
// panicked on truncated input (tickets #390 to #392).

#![crate_name = "bencode"]
#![crate_type = "rlib"]

extern crate byteorder;
extern crate num_traits;

use std::io::{self, Cursor};
use std::fmt;
use std::str::{self, Utf8Error};
use std::vec::Vec;
use std::mem::size_of;

use byteorder::{ReadBytesExt, WriteBytesExt, BigEndian};
use num_traits::FromPrimitive;

use std::collections::BTreeMap;
use std::collections::HashMap;

use streaming::{StreamingParser, Error};
use streaming::BencodeEvent;
use streaming::BencodeEvent::{NumberValue, ByteStringValue, ListStart, ListEnd,
                              DictStart, DictKey, DictEnd, ParseError};
use self::Bencode::*;

pub mod streaming;
pub mod util;

#[inline]
fn fmt_bytestring(s: &[u8], fmt: &mut fmt::Formatter) -> fmt::Result {
  match str::from_utf8(s) {
    Ok(s) => write!(fmt, "s\"{}\"", s),
    Err(..) => write!(fmt, "s{:?}", s),
  }
}

#[derive(PartialEq, Clone, Debug)]
pub enum Bencode {
    Empty,
    Number(i64),
    ByteString(Vec<u8>),
    List(ListVec),
    Dict(DictMap),
}

impl fmt::Display for Bencode {
    fn fmt(&self, fmt: &mut fmt::Formatter) -> fmt::Result {
        format(fmt, self)
    }
}

fn format(fmt: &mut fmt::Formatter, v: &Bencode) -> fmt::Result {
    match *v {
        Bencode::Empty => { Ok(()) }
        Bencode::Number(v) => write!(fmt, "{}", v),
        Bencode::ByteString(ref v) => fmt_bytestring(v, fmt),
        Bencode::List(ref v) => {
            try!(write!(fmt, "["));
            let mut first = true;
            for value in v.iter() {
                if first {
                    first = false;
                } else {
                    try!(write!(fmt, ", "));
                }
                try!(write!(fmt, "{}", *value));
            }
            write!(fmt, "]")
        }
        Bencode::Dict(ref v) => {
            try!(write!(fmt, "{{"));
            let mut first = true;
            for (key, value) in v.iter() {
                if first {
                    first = false;
                } else {
                    try!(write!(fmt, ", "));
                }
                try!(write!(fmt, "{}: {}", *key, *value));
            }
            write!(fmt, "}}")
        }
    }
}

pub type ListVec = Vec<Bencode>;
pub type DictMap = BTreeMap<util::ByteString, Bencode>;

impl Bencode {
    pub fn to_writer(&self, writer: &mut io::Write) -> io::Result<()> {
        // Same bytes as the rustc-serialize Encoder of 0.1.16: Empty writes nothing, keys in
        // BTreeMap order (ByteString order), byte strings as "<len>:<bytes>", numbers "i<n>e".
        // Iterative (own stack), so a deep value cannot overflow the thread stack either.
        enum Step<'a> { Value(&'a Bencode), Key(&'a util::ByteString), End }
        let mut todo = vec![Step::Value(self)];
        while let Some(step) = todo.pop() {
            match step {
                Step::End => try!(writer.write_all(b"e")),
                Step::Key(k) => {
                    try!(write!(writer, "{}:", k.as_slice().len()));
                    try!(writer.write_all(k.as_slice()));
                }
                Step::Value(&Bencode::Empty) => {}
                Step::Value(&Bencode::Number(n)) => try!(write!(writer, "i{}e", n)),
                Step::Value(&Bencode::ByteString(ref v)) => {
                    try!(write!(writer, "{}:", v.len()));
                    try!(writer.write_all(v));
                }
                Step::Value(&Bencode::List(ref l)) => {
                    try!(writer.write_all(b"l"));
                    todo.push(Step::End);
                    for v in l.iter().rev() {
                        todo.push(Step::Value(v));
                    }
                }
                Step::Value(&Bencode::Dict(ref m)) => {
                    try!(writer.write_all(b"d"));
                    todo.push(Step::End);
                    for (k, v) in m.iter().rev() {
                        todo.push(Step::Value(v));
                        todo.push(Step::Key(k));
                    }
                }
            }
        }
        Ok(())
    }

    pub fn to_bytes(&self) -> io::Result<Vec<u8>> {
        let mut writer = vec![];
        match self.to_writer(&mut writer) {
            Ok(_) => Ok(writer),
            Err(err) => Err(err)
        }
    }
}

pub trait ToBencode {
    fn to_bencode(&self) -> Bencode;
}

pub trait FromBencode where Self: Sized {
    type Err;

    fn from_bencode(&Bencode) -> Result<Self, Self::Err>;
}

impl ToBencode for () {
    fn to_bencode(&self) -> Bencode {
        Bencode::ByteString(Vec::new())
    }
}

impl FromBencode for () {
    type Err = ();

    fn from_bencode(bencode: &Bencode) -> Result<(), ()> {
        match bencode {
            &Bencode::ByteString(ref v) => {
                if v.len() == 0 {
                    Ok(())
                } else {
                    Err(())
                }
            }
            _ => Err(())
        }
    }
}

impl<T: ToBencode> ToBencode for Option<T> {
    fn to_bencode(&self) -> Bencode {
        match self {
            &Some(ref v) => v.to_bencode(),
            &None => Bencode::ByteString(b"nil".to_vec())
        }
    }
}

impl<T: FromBencode> FromBencode for Option<T> {
    type Err = T::Err;

    fn from_bencode(bencode: &Bencode) -> Result<Option<T>, T::Err> {
        match bencode {
            &Bencode::ByteString(ref v) => {
                if v == b"nil" {
                    return Ok(None)
                }
            }
            _ => ()
        }
        FromBencode::from_bencode(bencode).map(|v| Some(v))
    }
}
macro_rules! derive_num_to_bencode(($t:ty) => (
    impl ToBencode for $t {
        fn to_bencode(&self) -> Bencode { Bencode::Number(*self as i64) }
    }
));

#[derive(Debug)]
pub enum NumFromBencodeError {
    OutOfRange(i64),
    InvalidType,
}

macro_rules! derive_num_from_bencode(($t:ty) => (
    impl FromBencode for $t {
        type Err = NumFromBencodeError;

        fn from_bencode(bencode: &Bencode) -> Result<$t, NumFromBencodeError> {
            match bencode {
                &Bencode::Number(v) => match FromPrimitive::from_i64(v) {
                    Some(n) => Ok(n),
                    None    => Err(NumFromBencodeError::OutOfRange(v)),
                },
                _ => Err(NumFromBencodeError::InvalidType),
            }
        }
    }
));

derive_num_to_bencode!(isize);
derive_num_from_bencode!(isize);

derive_num_to_bencode!(i8);
derive_num_from_bencode!(i8);

derive_num_to_bencode!(i16);
derive_num_from_bencode!(i16);

derive_num_to_bencode!(i32);
derive_num_from_bencode!(i32);

derive_num_to_bencode!(i64);
derive_num_from_bencode!(i64);

derive_num_to_bencode!(usize);
derive_num_from_bencode!(usize);

derive_num_to_bencode!(u8);
derive_num_from_bencode!(u8);

derive_num_to_bencode!(u16);
derive_num_from_bencode!(u16);

derive_num_to_bencode!(u32);
derive_num_from_bencode!(u32);

derive_num_to_bencode!(u64);
derive_num_from_bencode!(u64);

impl ToBencode for f32 {
    fn to_bencode(&self) -> Bencode {
        let mut buf: Vec<u8> = Vec::with_capacity(size_of::<f32>());
        buf.write_f32::<BigEndian>(*self).unwrap();
        Bencode::ByteString(buf)
    }
}

#[derive(Debug)]
pub enum FloatFromBencodeError {
    InvalidLen(usize),
    InvalidType,
}

impl FromBencode for f32 {
    type Err = FloatFromBencodeError;

    fn from_bencode(bencode: &Bencode) -> Result<f32, FloatFromBencodeError> {
        use FloatFromBencodeError::*;
        match bencode {
            &Bencode::ByteString(ref v)  => {
                let len = v.len();
                match len == size_of::<f32>() {
                  true  => Ok(Cursor::new(&v[..]).read_f32::<BigEndian>().unwrap()),
                  false => Err(InvalidLen(len)),
                }
            }
            _ => Err(InvalidType),
        }
    }
}

impl ToBencode for f64 {
    fn to_bencode(&self) -> Bencode {
        let mut buf: Vec<u8> = Vec::with_capacity(size_of::<f64>());
        buf.write_f64::<BigEndian>(*self).unwrap();
        Bencode::ByteString(buf)
    }
}

impl FromBencode for f64 {
    type Err = FloatFromBencodeError;

    fn from_bencode(bencode: &Bencode) -> Result<f64, FloatFromBencodeError> {
        use FloatFromBencodeError::*;
        match bencode {
            &Bencode::ByteString(ref v)  => {
                let len = v.len();
                match len == size_of::<f64>() {
                  true  => Ok(Cursor::new(&v[..]).read_f64::<BigEndian>().unwrap()),
                  false => Err(InvalidLen(len)),
                }
            }
            _ => Err(InvalidType),
        }
    }
}

impl ToBencode for bool {
    fn to_bencode(&self) -> Bencode {
        if *self {
            Bencode::ByteString(b"true".to_vec())
        } else {
            Bencode::ByteString(b"false".to_vec())
        }
    }
}

#[derive(Debug)]
pub enum BoolFromBencodeError {
    NotAString,
    InvalidString(Vec<u8>),
}

impl FromBencode for bool {
    type Err = BoolFromBencodeError;

    fn from_bencode(bencode: &Bencode) -> Result<bool, BoolFromBencodeError> {
        match bencode {
            &Bencode::ByteString(ref v) => {
                if v == b"true" {
                    Ok(true)
                } else if v == b"false" {
                    Ok(false)
                } else {
                    Err(BoolFromBencodeError::InvalidString(v.clone()))
                }
            }
            _ => Err(BoolFromBencodeError::NotAString)
        }
    }
}

impl ToBencode for char {
    fn to_bencode(&self) -> Bencode {
        Bencode::ByteString(self.to_string().as_bytes().to_vec())
    }
}

#[derive(Debug)]
pub enum CharFromBencodeError {
    FromUtf8(Utf8Error),
    EmptyString,
    MultipleChars,
    InvalidType,
}

impl FromBencode for char {
    type Err = CharFromBencodeError;

    fn from_bencode(bencode: &Bencode) -> Result<char, CharFromBencodeError> {
        let s: Result<String, StringFromBencodeError> = FromBencode::from_bencode(bencode);
        match s {
            Ok(s) => {
                let mut it = s.chars();
                match it.next() {
                    None  => Err(CharFromBencodeError::EmptyString),
                    Some(c) => match it.next() {
                        None    => Ok(c),
                        Some(_) => Err(CharFromBencodeError::MultipleChars),
                    }
                }
            },
            Err(e)  => match e {
                StringFromBencodeError::FromUtf8(e) => Err(CharFromBencodeError::FromUtf8(e)),
                StringFromBencodeError::InvalidType => Err(CharFromBencodeError::InvalidType),
            }
        }
    }
}

impl ToBencode for String {
    fn to_bencode(&self) -> Bencode { Bencode::ByteString(self.as_bytes().to_vec()) }
}

#[derive(Debug)]
pub enum StringFromBencodeError {
    FromUtf8(Utf8Error),
    InvalidType,
}

impl FromBencode for String {
    type Err = StringFromBencodeError;

    fn from_bencode(bencode: &Bencode) -> Result<String, StringFromBencodeError> {
        use StringFromBencodeError::*;
        match bencode {
            &Bencode::ByteString(ref v) => std::str::from_utf8(v).map(|s| s.to_string()).map_err(FromUtf8),
            _ => Err(InvalidType),
        }
    }
}

impl<T: ToBencode> ToBencode for Vec<T> {
    fn to_bencode(&self) -> Bencode { Bencode::List(self.iter().map(|e| e.to_bencode()).collect()) }
}

#[derive(Debug)]
pub enum VecFromBencodeError<E> {
    Underlying(E),
    InvalidType,
}

impl<T: FromBencode> FromBencode for Vec<T> {
    type Err = VecFromBencodeError<T::Err>;

    fn from_bencode(bencode: &Bencode) -> Result<Vec<T>, VecFromBencodeError<T::Err>> {
        match bencode {
            &Bencode::List(ref es) => {
                let mut list = Vec::new();
                for e in es.iter() {
                    match FromBencode::from_bencode(e) {
                        Ok(v) => list.push(v),
                        Err(e) => return Err(VecFromBencodeError::Underlying(e)),
                    }
                }
                Ok(list)
            }
            _ => Err(VecFromBencodeError::InvalidType),
        }
    }
}

macro_rules! map_to_bencode {
    ($m:expr) => {{
        let mut m = BTreeMap::new();
        for (key, value) in $m.iter() {
            m.insert(util::ByteString::from_vec(key.as_bytes().to_vec()), value.to_bencode());
        }
        Bencode::Dict(m)
    }}
}

#[derive(Debug)]
pub enum MapFromBencodeError<E> {
    Underlying(E),
    KeyInvalidUtf8(Utf8Error),
    InvalidType,
}

macro_rules! map_from_bencode {
    ($mty:ident, $bencode:expr) => {{
        let res = match $bencode {
            &Bencode::Dict(ref map) => {
                let mut m = $mty::new();
                for (key, value) in map.iter() {
                    match str::from_utf8(key.as_slice()) {
                        Ok(k) => {
                            let val: Result<T, T::Err> = FromBencode::from_bencode(value);
                            match val {
                                Ok(v) => m.insert(k.to_string(), v),
                                Err(e) => return Err(MapFromBencodeError::Underlying(e)),
                            }
                        }
                        Err(e) => return Err(MapFromBencodeError::KeyInvalidUtf8(e)),
                    };
                }
                Ok(m)
            }
            _ => Err(MapFromBencodeError::InvalidType),
        };
        res
    }}
}

impl<T: ToBencode> ToBencode for BTreeMap<String, T> {
    fn to_bencode(&self) -> Bencode {
        map_to_bencode!(self)
    }
}

impl<T: FromBencode> FromBencode for BTreeMap<String, T> {
    type Err = MapFromBencodeError<T::Err>;
    fn from_bencode(bencode: &Bencode) -> Result<BTreeMap<String, T>, MapFromBencodeError<T::Err>> {
        map_from_bencode!(BTreeMap, bencode)
    }
}

impl<T: ToBencode> ToBencode for HashMap<String, T> {
    fn to_bencode(&self) -> Bencode {
        map_to_bencode!(self)
    }
}

impl<T: FromBencode> FromBencode for HashMap<String, T> {
    type Err = MapFromBencodeError<T::Err>;
    fn from_bencode(bencode: &Bencode) -> Result<HashMap<String, T>, MapFromBencodeError<T::Err>> {
        map_from_bencode!(HashMap, bencode)
    }
}

pub fn from_buffer(buf: &[u8]) -> Result<Bencode, Error> {
    from_iter(buf.iter().map(|b| *b))
}

pub fn from_vec(buf: Vec<u8>) -> Result<Bencode, Error> {
    from_buffer(&buf[..])
}

pub fn from_iter<T: Iterator<Item=u8>>(iter: T) -> Result<Bencode, Error> {
    let streaming_parser = StreamingParser::new(iter);
    let mut parser = Parser::new(streaming_parser);
    parser.parse()
}

/// Deepest list/dict nesting accepted by from_buffer (DHT messages use at most 4 levels).
pub const MAX_DEPTH: u32 = 64;

// Partage P2P: the 0.1.16 parser panicked here (truncated input such as "l" or "d1:a" from the
// network); an error is returned instead.
fn unexpected(place: &str, got: Option<BencodeEvent>) -> Error {
    Error { pos: 0, msg: format!("Unexpected {:?} in {}", got, place) }
}

pub struct Parser<T> {
    reader: T,
    depth: u32,
}

impl<T: Iterator<Item=BencodeEvent>> Parser<T> {
    pub fn new(reader: T) -> Parser<T> {
        Parser {
            reader: reader,
            depth: 0
        }
    }

    pub fn parse(&mut self) -> Result<Bencode, Error> {
        let next = self.reader.next();
        self.parse_elem(next)
    }

    fn parse_elem(&mut self, current: Option<BencodeEvent>) -> Result<Bencode, Error> {
        let res = match current {
            Some(NumberValue(v)) => Ok(Bencode::Number(v)),
            Some(ByteStringValue(v)) => Ok(Bencode::ByteString(v)),
            Some(ListStart) => self.parse_list(),
            Some(DictStart) => self.parse_dict(),
            Some(ParseError(err)) => Err(err),
            None => Ok(Empty),
            x => Err(unexpected("root", x))
        };
        if self.depth == 0 {
            let next = self.reader.next();
            match res {
                Err(_) => res,
                _ => {
                    match next {
                        Some(ParseError(err)) => Err(err),
                        None => res,
                        x => Err(unexpected("end", x))
                    }
                }
            }
        } else {
            res
        }
    }

    fn enter(&mut self) -> Result<(), Error> {
        if self.depth >= MAX_DEPTH {
            return Err(Error { pos: 0, msg: format!("Nesting deeper than {} levels", MAX_DEPTH) });
        }
        self.depth += 1;
        Ok(())
    }

    fn parse_list(&mut self) -> Result<Bencode, Error> {
        try!(self.enter());
        let mut list = Vec::new();
        loop {
            let current = self.reader.next();
            match current {
                Some(ListEnd) => break,
                Some(ParseError(err)) => return Err(err),
                Some(_) => {
                    match self.parse_elem(current) {
                        Ok(v) => list.push(v),
                        err@Err(_) => return err
                    }
                }
                x => return Err(unexpected("list", x))
            }
        }
        self.depth -= 1;
        Ok(Bencode::List(list))
    }

    fn parse_dict(&mut self) -> Result<Bencode, Error> {
        try!(self.enter());
        let mut map = BTreeMap::new();
        loop {
            let mut current = self.reader.next();
            let key = match current {
                Some(DictEnd) => break,
                Some(DictKey(v)) => util::ByteString::from_vec(v),
                Some(ParseError(err)) => return Err(err),
                x => return Err(unexpected("dict", x))
            };
            current = self.reader.next();
            let value = try!(self.parse_elem(current));
            map.insert(key, value);
        }
        self.depth -= 1;
        Ok(Bencode::Dict(map))
    }
}

