//! A small S3 client: just what the cloud library needs (list, get, put, copy, delete), signed
//! with AWS Signature Version 4. Works with AWS and self-hosted servers (MinIO, Garage, Ceph,
//! SeaweedFS…): requests use path-style URLs (`https://host/bucket/key`), which they all accept.
//!
//! Uploads are single PUTs streamed from the file with an unsigned payload, so a file of any size
//! (up to S3's 5 GB) never has to be read twice or held in memory.

use hmac::{Hmac, KeyInit, Mac};
use sha2::{Digest, Sha256};
use std::io::Read;
use std::path::Path;

pub type Result<T> = std::result::Result<T, String>;

/// Where the bucket is and how to sign in. Saved by `cloud.rs`.
#[derive(Debug, Clone, Default, PartialEq, serde::Serialize, serde::Deserialize)]
#[serde(default)]
pub struct Config {
    /// e.g. `https://s3.example.org` or `http://192.168.1.10:9000`.
    pub endpoint: String,
    /// Most self-hosted servers accept anything; `us-east-1` is the usual default (Garage: `garage`).
    pub region: String,
    pub bucket: String,
    /// Folder in the bucket that holds the library ("" = the whole bucket).
    pub prefix: String,
    pub access_key: String,
    pub secret_key: String,
}

impl Config {
    pub fn is_complete(&self) -> bool {
        !self.endpoint.trim().is_empty() && !self.bucket.trim().is_empty() && !self.access_key.is_empty() && !self.secret_key.is_empty()
    }

    /// The prefix as used in keys: "" or "folder/".
    pub fn key_prefix(&self) -> String {
        let p = self.prefix.trim().trim_matches('/');
        if p.is_empty() { String::new() } else { format!("{p}/") }
    }
}

/// An object from a listing.
#[derive(Debug, Clone, PartialEq)]
pub struct Object {
    pub key: String,
    pub size: u64,
    /// The ETag without quotes (an MD5 for plain uploads on most servers).
    pub etag: String,
    /// Seconds since the Unix epoch.
    pub modified: i64,
}

#[derive(Debug, Default)]
pub struct Listing {
    pub objects: Vec<Object>,
    /// "Folders" (common prefixes, ending in '/') when listing with a delimiter.
    pub prefixes: Vec<String>,
}

pub struct Client {
    cfg: Config,
    /// scheme://host[:port] with no trailing slash.
    base: String,
    /// The Host header: host, plus the port when it isn't the scheme's default.
    host: String,
    agent: ureq::Agent,
}

/// SHA-256 of an empty body, used for every request without one.
const EMPTY_SHA256: &str = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

impl Client {
    pub fn new(cfg: &Config) -> Result<Self> {
        let base = cfg.endpoint.trim().trim_end_matches('/').to_string();
        let (scheme, rest) = base.split_once("://").ok_or("The endpoint must start with http:// or https://")?;
        if scheme != "http" && scheme != "https" {
            return Err("The endpoint must start with http:// or https://".into());
        }
        if rest.contains('/') {
            return Err("The endpoint is just the server's address (no path); the bucket goes in its own field".into());
        }
        let default_port = if scheme == "https" { ":443" } else { ":80" };
        let host = rest.strip_suffix(default_port).unwrap_or(rest).to_string();
        if host.is_empty() {
            return Err("The endpoint has no host".into());
        }
        let bucket = cfg.bucket.trim();
        if bucket.is_empty() || bucket.contains('/') {
            return Err("Invalid bucket name".into());
        }
        let agent: ureq::Agent = ureq::Agent::config_builder()
            .timeout_connect(Some(std::time::Duration::from_secs(15)))
            .timeout_recv_response(Some(std::time::Duration::from_secs(120)))
            // No limit on the body: ureq's body timeout is for the whole transfer, and survey
            // scans can take minutes on a slow connection.
            .user_agent("caving-manager")
            // S3 explains errors in an XML body, which status_error reads.
            .http_status_as_error(false)
            .build()
            .into();
        let mut cfg = cfg.clone();
        cfg.bucket = bucket.to_string();
        if cfg.region.trim().is_empty() {
            cfg.region = "us-east-1".into();
        }
        Ok(Self { base: format!("{scheme}://{host}"), host, cfg, agent })
    }

    /// Signs and sends a request. `key` is the object key ("" for the bucket itself); `query` is
    /// unencoded (name, value) pairs; `headers` are extra headers to sign (lower-case names).
    fn send(
        &self,
        method: &str,
        key: &str,
        query: &[(&str, &str)],
        headers: &[(&str, String)],
        body: Body,
    ) -> Result<Response> {
        let path = format!("/{}/{}", uri_encode(&self.cfg.bucket, false), uri_encode(key, false));
        let path = if key.is_empty() { format!("/{}", uri_encode(&self.cfg.bucket, false)) } else { path };
        let payload_hash = match &body {
            Body::Empty => EMPTY_SHA256.to_string(),
            Body::Bytes(b) => hex(&Sha256::digest(b)),
            Body::File(..) => "UNSIGNED-PAYLOAD".to_string(),
        };
        let amz_date = amz_date(now());
        let mut all: Vec<(String, String)> = headers.iter().map(|(k, v)| (k.to_string(), v.clone())).collect();
        all.push(("host".into(), self.host.clone()));
        all.push(("x-amz-content-sha256".into(), payload_hash.clone()));
        all.push(("x-amz-date".into(), amz_date.clone()));
        let auth = authorization(&self.cfg, method, &path, query, &all, &payload_hash, &amz_date);

        let qs = canonical_query(query);
        let url = if qs.is_empty() { format!("{}{path}", self.base) } else { format!("{}{path}?{qs}", self.base) };
        let mut req = ureq::http::Request::builder().method(method).uri(&url);
        for (k, v) in &all {
            if k != "host" {
                req = req.header(k.as_str(), v.as_str());
            }
        }
        req = req.header("authorization", auth.as_str());
        let result = match body {
            Body::Empty => {
                let req = if method == "PUT" || method == "POST" { req.header("content-length", "0") } else { req };
                req.body(()).map_err(|e| e.to_string()).and_then(|r| self.run(r))
            }
            Body::Bytes(b) => req.body(b).map_err(|e| e.to_string()).and_then(|r| self.run(r)),
            Body::File(f, len) => req
                .header("content-length", len.to_string())
                .body(ureq::SendBody::from_owned_reader(f))
                .map_err(|e| e.to_string())
                .and_then(|r| self.run(r)),
        }?;
        let code = result.status().as_u16();
        if code >= 400 {
            return Err(status_error(code, result));
        }
        Ok(result)
    }

    fn run(&self, req: ureq::http::Request<impl ureq::AsSendBody>) -> Result<Response> {
        self.agent.run(req).map_err(|e| format!("Couldn't reach {}: {e}", self.base))
    }

    /// Lists objects whose keys start with `prefix`. With `delimiter` ("/"), keys below the next
    /// '/' are rolled up into `prefixes` instead.
    pub fn list(&self, prefix: &str, delimiter: Option<&str>) -> Result<Listing> {
        let mut out = Listing::default();
        let mut token = String::new();
        loop {
            let mut q: Vec<(&str, &str)> = vec![("list-type", "2"), ("prefix", prefix)];
            if let Some(d) = delimiter {
                q.push(("delimiter", d));
            }
            if !token.is_empty() {
                q.push(("continuation-token", &token));
            }
            let text = text(self.send("GET", "", &q, &[], Body::Empty)?)?;
            let next = parse_listing(&text, &mut out)?;
            match next {
                Some(t) => token = t,
                None => return Ok(out),
            }
        }
    }

    /// The object's text, or None if there's no such object.
    pub fn get_text(&self, key: &str) -> Result<Option<String>> {
        match self.send("GET", key, &[], &[], Body::Empty) {
            Ok(r) => text(r).map(Some),
            Err(e) if is_not_found(&e) => Ok(None),
            Err(e) => Err(e),
        }
    }

    /// Downloads an object to a file (written to a temp file first, then renamed).
    pub fn get_to_file(&self, key: &str, dest: &Path) -> Result<()> {
        let r = self.send("GET", key, &[], &[], Body::Empty)?;
        let name = dest.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default();
        let tmp = dest.with_file_name(format!(".{name}.part"));
        let mut f = std::fs::File::create(&tmp).map_err(|e| format!("Couldn't create {}: {e}", tmp.display()))?;
        std::io::copy(&mut r.into_body().into_reader(), &mut f).map_err(|e| format!("Download of {key} failed: {e}"))?;
        drop(f);
        std::fs::rename(&tmp, dest).map_err(|e| e.to_string())
    }

    /// Size and ETag of an object, or None if there's none.
    pub fn head(&self, key: &str) -> Result<Option<(u64, String)>> {
        match self.send("HEAD", key, &[], &[], Body::Empty) {
            Ok(r) => {
                let size = header(&r, "content-length").parse().unwrap_or(0);
                Ok(Some((size, header(&r, "etag").trim_matches('"').to_string())))
            }
            Err(e) if is_not_found(&e) => Ok(None),
            Err(e) => Err(e),
        }
    }

    /// Uploads bytes. Returns the new ETag.
    pub fn put_bytes(&self, key: &str, data: Vec<u8>) -> Result<String> {
        let r = self.send("PUT", key, &[], &[], if data.is_empty() { Body::Empty } else { Body::Bytes(data) })?;
        Ok(header(&r, "etag").trim_matches('"').to_string())
    }

    /// Uploads a file. Returns the new ETag.
    pub fn put_file(&self, key: &str, path: &Path) -> Result<String> {
        let f = std::fs::File::open(path).map_err(|e| format!("Couldn't open {}: {e}", path.display()))?;
        let len = f.metadata().map_err(|e| e.to_string())?.len();
        if len == 0 {
            return self.put_bytes(key, Vec::new());
        }
        let r = self.send("PUT", key, &[], &[], Body::File(Box::new(f), len))?;
        Ok(header(&r, "etag").trim_matches('"').to_string())
    }

    /// Copies an object within the bucket.
    pub fn copy(&self, from: &str, to: &str) -> Result<()> {
        let source = format!("/{}/{}", uri_encode(&self.cfg.bucket, false), uri_encode(from, false));
        let r = self.send("PUT", to, &[], &[("x-amz-copy-source", source)], Body::Empty)?;
        // A copy can fail after the 200 has been sent; the body then holds an <Error>.
        let text = text(r).unwrap_or_default();
        if text.contains("<Error>") {
            return Err(error_message(&text).unwrap_or_else(|| format!("Copying {from} failed")));
        }
        Ok(())
    }

    pub fn delete(&self, key: &str) -> Result<()> {
        match self.send("DELETE", key, &[], &[], Body::Empty) {
            Ok(_) => Ok(()),
            Err(e) if is_not_found(&e) => Ok(()),
            Err(e) => Err(e),
        }
    }
}

enum Body {
    Empty,
    Bytes(Vec<u8>),
    File(Box<dyn Read + Send>, u64),
}

fn is_not_found(e: &str) -> bool {
    e.starts_with("404") || e.contains("NoSuchKey")
}

/// A response from the server.
type Response = ureq::http::Response<ureq::Body>;

/// The response's body as text (S3's XML listings and errors, small files).
fn text(mut r: Response) -> Result<String> {
    r.body_mut().with_config().limit(64 * 1024 * 1024).read_to_string().map_err(|e| e.to_string())
}

/// A response header, or "" if it's missing.
fn header(r: &Response, name: &str) -> String {
    r.headers().get(name).and_then(|v| v.to_str().ok()).unwrap_or_default().to_string()
}

fn status_error(code: u16, r: Response) -> String {
    let text = text(r).unwrap_or_default();
    let msg = error_message(&text).unwrap_or_default();
    let hint = match code {
        403 if text.contains("SignatureDoesNotMatch") => " (check the secret key, and the region)",
        403 if text.contains("InvalidAccessKeyId") => " (check the access key)",
        403 => " (check the keys, and that they're allowed to use this bucket)",
        404 if text.contains("NoSuchBucket") => " (check the bucket name)",
        _ => "",
    };
    format!("{code} {msg}{hint}").trim().to_string()
}

/// `Code: Message` from an S3 `<Error>` body.
fn error_message(xml: &str) -> Option<String> {
    let doc = roxmltree::Document::parse(xml).ok()?;
    let find = |name: &str| doc.descendants().find(|n| n.has_tag_name(name)).and_then(|n| n.text()).map(str::to_string);
    let code = find("Code")?;
    Some(match find("Message") {
        Some(m) => format!("{code}: {m}"),
        None => code,
    })
}

/// Adds a ListObjectsV2 page to `out`; returns the continuation token if there's more.
fn parse_listing(xml: &str, out: &mut Listing) -> Result<Option<String>> {
    let doc = roxmltree::Document::parse(xml).map_err(|e| format!("Bad listing from the server: {e}"))?;
    let root = doc.root_element();
    let child = |n: roxmltree::Node, name: &str| -> String {
        n.children().find(|c| c.has_tag_name(name)).and_then(|c| c.text()).unwrap_or_default().to_string()
    };
    for n in root.children().filter(|n| n.is_element()) {
        if n.has_tag_name("Contents") {
            out.objects.push(Object {
                key: child(n, "Key"),
                size: child(n, "Size").parse().unwrap_or(0),
                etag: child(n, "ETag").trim_matches('"').to_string(),
                modified: parse_iso8601(&child(n, "LastModified")).unwrap_or(0),
            });
        } else if n.has_tag_name("CommonPrefixes") {
            out.prefixes.push(child(n, "Prefix"));
        }
    }
    let truncated = child(root, "IsTruncated") == "true";
    let token = child(root, "NextContinuationToken");
    Ok(if truncated && !token.is_empty() { Some(token) } else { None })
}

// ---------- Signature Version 4 ----------

/// The Authorization header for a request. `headers` must include host, x-amz-date and
/// x-amz-content-sha256; all of them are signed.
fn authorization(
    cfg: &Config,
    method: &str,
    path: &str,
    query: &[(&str, &str)],
    headers: &[(String, String)],
    payload_hash: &str,
    amz_date: &str,
) -> String {
    let mut hs: Vec<(String, String)> = headers.iter().map(|(k, v)| (k.to_lowercase(), v.trim().to_string())).collect();
    hs.sort();
    let canonical_headers: String = hs.iter().map(|(k, v)| format!("{k}:{v}\n")).collect();
    let signed: Vec<&str> = hs.iter().map(|(k, _)| k.as_str()).collect();
    let signed = signed.join(";");
    let canonical = format!("{method}\n{path}\n{}\n{canonical_headers}\n{signed}\n{payload_hash}", canonical_query(query));
    let date = &amz_date[..8];
    let scope = format!("{date}/{}/s3/aws4_request", cfg.region);
    let to_sign = format!("AWS4-HMAC-SHA256\n{amz_date}\n{scope}\n{}", hex(&Sha256::digest(canonical.as_bytes())));
    let mut key = hmac(format!("AWS4{}", cfg.secret_key).as_bytes(), date.as_bytes());
    for part in [cfg.region.as_str(), "s3", "aws4_request"] {
        key = hmac(&key, part.as_bytes());
    }
    let signature = hex(&hmac(&key, to_sign.as_bytes()));
    format!("AWS4-HMAC-SHA256 Credential={}/{scope}, SignedHeaders={signed}, Signature={signature}", cfg.access_key)
}

fn canonical_query(query: &[(&str, &str)]) -> String {
    let mut q: Vec<(String, String)> = query.iter().map(|(k, v)| (uri_encode(k, true), uri_encode(v, true))).collect();
    q.sort();
    q.iter().map(|(k, v)| format!("{k}={v}")).collect::<Vec<_>>().join("&")
}

/// Percent-encodes everything but unreserved characters (and '/', unless `slash`).
fn uri_encode(s: &str, slash: bool) -> String {
    let mut out = String::with_capacity(s.len());
    for b in s.bytes() {
        match b {
            b'A'..=b'Z' | b'a'..=b'z' | b'0'..=b'9' | b'-' | b'.' | b'_' | b'~' => out.push(b as char),
            b'/' if !slash => out.push('/'),
            _ => out.push_str(&format!("%{b:02X}")),
        }
    }
    out
}

fn hmac(key: &[u8], data: &[u8]) -> Vec<u8> {
    let mut m = Hmac::<Sha256>::new_from_slice(key).expect("any key length");
    m.update(data);
    m.finalize().into_bytes().to_vec()
}

fn hex(b: &[u8]) -> String {
    b.iter().map(|x| format!("{x:02x}")).collect()
}

fn now() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0)
}

/// YYYYMMDDTHHMMSSZ for Unix time `t`.
fn amz_date(t: i64) -> String {
    let (y, m, d) = civil_from_days(t.div_euclid(86400));
    let s = t.rem_euclid(86400);
    format!("{y:04}{m:02}{d:02}T{:02}{:02}{:02}Z", s / 3600, s / 60 % 60, s % 60)
}

// Howard Hinnant's date algorithms.
fn civil_from_days(days: i64) -> (i64, i64, i64) {
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    (yoe + era * 400 + i64::from(m <= 2), m, d)
}

fn days_from_civil(y: i64, m: i64, d: i64) -> i64 {
    let y = if m <= 2 { y - 1 } else { y };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let mp = (m + 9) % 12;
    let doy = (153 * mp + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

/// "2024-05-01T12:34:56.000Z" → Unix time.
fn parse_iso8601(s: &str) -> Option<i64> {
    let num = |r: std::ops::Range<usize>| s.get(r)?.parse::<i64>().ok();
    let days = days_from_civil(num(0..4)?, num(5..7)?, num(8..10)?);
    Some(days * 86400 + num(11..13)? * 3600 + num(14..16)? * 60 + num(17..19)?)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn example() -> Config {
        Config {
            endpoint: "https://examplebucket.s3.amazonaws.com".into(),
            region: "us-east-1".into(),
            bucket: "examplebucket".into(),
            prefix: String::new(),
            access_key: "AKIAIOSFODNN7EXAMPLE".into(),
            secret_key: "wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY".into(),
        }
    }

    /// The examples in AWS's "Signature Calculations for the Authorization Header" (virtual-hosted
    /// style, so the path has no bucket).
    #[test]
    fn signs_like_aws() {
        let get = authorization(
            &example(),
            "GET",
            "/test.txt",
            &[],
            &[
                ("host".into(), "examplebucket.s3.amazonaws.com".into()),
                ("range".into(), "bytes=0-9".into()),
                ("x-amz-content-sha256".into(), EMPTY_SHA256.into()),
                ("x-amz-date".into(), "20130524T000000Z".into()),
            ],
            EMPTY_SHA256,
            "20130524T000000Z",
        );
        assert_eq!(
            get,
            "AWS4-HMAC-SHA256 Credential=AKIAIOSFODNN7EXAMPLE/20130524/us-east-1/s3/aws4_request, \
             SignedHeaders=host;range;x-amz-content-sha256;x-amz-date, \
             Signature=f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41"
        );
        let list = authorization(
            &example(),
            "GET",
            "/",
            &[("max-keys", "2"), ("prefix", "J")],
            &[
                ("host".into(), "examplebucket.s3.amazonaws.com".into()),
                ("x-amz-content-sha256".into(), EMPTY_SHA256.into()),
                ("x-amz-date".into(), "20130524T000000Z".into()),
            ],
            EMPTY_SHA256,
            "20130524T000000Z",
        );
        assert!(list.ends_with("Signature=34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7"), "{list}");
    }

    #[test]
    fn encoding_and_dates() {
        assert_eq!(uri_encode("Caves/ExamplePot survey (2).jpg", false), "Caves/ExamplePot%20survey%20%282%29.jpg");
        assert_eq!(uri_encode("a/b", true), "a%2Fb");
        assert_eq!(uri_encode("é", false), "%C3%A9");
        assert_eq!(amz_date(1369353600), "20130524T000000Z");
        assert_eq!(parse_iso8601("2013-05-24T00:00:00.000Z"), Some(1369353600));
        assert_eq!(parse_iso8601("2026-11-23T21:53:07Z"), Some(1795470787));
        assert_eq!(amz_date(1795470787), "20261123T215307Z");
    }

    #[test]
    fn endpoints() {
        let mut c = example();
        c.endpoint = "http://192.168.1.10:9000/".into();
        let cl = Client::new(&c).unwrap();
        assert_eq!((cl.base.as_str(), cl.host.as_str()), ("http://192.168.1.10:9000", "192.168.1.10:9000"));
        c.endpoint = "https://s3.example.org:443".into();
        assert_eq!(Client::new(&c).unwrap().host, "s3.example.org");
        c.endpoint = "s3.example.org".into();
        assert!(Client::new(&c).is_err());
        c.endpoint = "https://s3.example.org/bucket".into();
        assert!(Client::new(&c).is_err());
        assert_eq!(Config { prefix: "/club/library/".into(), ..example() }.key_prefix(), "club/library/");
        assert_eq!(example().key_prefix(), "");
    }

    #[test]
    fn listing_pages() {
        let xml = r#"<?xml version="1.0" encoding="UTF-8"?>
<ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">
  <Name>b</Name><Prefix>lib/</Prefix><KeyCount>2</KeyCount><IsTruncated>true</IsTruncated>
  <NextContinuationToken>abc==</NextContinuationToken>
  <Contents><Key>lib/ExamplePot.jpg</Key><LastModified>2013-05-24T00:00:00.000Z</LastModified>
    <ETag>&quot;9b2cf535f27731c974343645a3985328&quot;</ETag><Size>1234</Size></Contents>
  <CommonPrefixes><Prefix>lib/Caves/</Prefix></CommonPrefixes>
</ListBucketResult>"#;
        let mut out = Listing::default();
        assert_eq!(parse_listing(xml, &mut out).unwrap(), Some("abc==".into()));
        assert_eq!(
            out.objects,
            vec![Object { key: "lib/ExamplePot.jpg".into(), size: 1234, etag: "9b2cf535f27731c974343645a3985328".into(), modified: 1369353600 }]
        );
        assert_eq!(out.prefixes, vec!["lib/Caves/"]);
        assert_eq!(
            error_message("<Error><Code>NoSuchBucket</Code><Message>The bucket does not exist</Message></Error>").as_deref(),
            Some("NoSuchBucket: The bucket does not exist")
        );
    }

    /// Against a real server (as `cloud_round_trip` in cloud.rs): each kind of object request,
    /// and the errors people hit when setting up, which must say what to check.
    #[test]
    #[ignore]
    fn real_server_requests_and_errors() {
        let cfg: Config = serde_json::from_str(&std::env::var("CAVING_S3_TEST").expect("CAVING_S3_TEST")).unwrap();
        let c = Client::new(&cfg).unwrap();
        let key = "caving-manager-test/s3-test.bin";
        let data: Vec<u8> = (0..300_000u32).map(|i| (i % 251) as u8).collect();
        let etag = c.put_bytes(key, data.clone()).unwrap();
        assert_eq!(c.head(key).unwrap(), Some((data.len() as u64, etag.clone())));
        let local = std::env::temp_dir().join(format!("caving_s3_test_{}", std::process::id()));
        std::fs::write(&local, &data).unwrap();
        assert_eq!(c.put_file(key, &local).unwrap(), etag, "same content, same ETag");
        c.get_to_file(key, &local).unwrap();
        assert_eq!(std::fs::read(&local).unwrap(), data);
        let _ = std::fs::remove_file(&local);
        assert!(c.get_text("caving-manager-test/missing.md").unwrap().is_none());
        assert_eq!(c.head("caving-manager-test/missing.md").unwrap(), None);
        c.delete(key).unwrap();
        assert_eq!(c.head(key).unwrap(), None);

        let wrong_secret = Client::new(&Config { secret_key: "wrong".into(), ..cfg.clone() }).unwrap();
        let e = wrong_secret.list("", None).unwrap_err();
        assert!(e.starts_with("403") && e.contains("check the"), "{e}");
        let no_bucket = Client::new(&Config { bucket: "caving-no-such-bucket".into(), ..cfg.clone() }).unwrap();
        let e = no_bucket.list("", None).unwrap_err();
        assert!(e.starts_with("403") || e.starts_with("404"), "{e}");
        let no_server = Client::new(&Config { endpoint: "http://127.0.0.1:9".into(), ..cfg }).unwrap();
        assert!(no_server.list("", None).unwrap_err().starts_with("Couldn't reach"));
    }
}
