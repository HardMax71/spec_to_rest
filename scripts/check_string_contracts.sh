#!/usr/bin/env bash
set -euo pipefail

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
source_file="$tmp/Contracts.dfy"
sed '/^method Shorten(/,$d' fixtures/golden/dafny/url_shortener.dfy > "$source_file"
cat fixtures/golden/dafny/email.dfy >> "$source_file"
cat >> "$source_file" <<'DAFNY'

lemma RejectInvalid()
{
  assert "bad!12"[3] == '!';
  assert !ShortCodeWhere("bad!12");
  assert !ShortCodeWhere("abc");
  assert !LongURLWhere("ftp://a");
  assert "https://a b"[9] == ' ';
  assert !LongURLWhere("https://a b");
}

method Main()
{
  expect RequiresRead("a@b.co", "a b@c.d");
  expect !RequiresRead("a b@c.d", "a@b.co");
  expect !RequiresRead("a@b.co", "a@b");
  expect StandardWhere("a@b.co") && AccountWhere("a@b.co");
  expect !StandardWhere("a@b") && !AccountWhere("a@b");
  expect !StandardWhere("a@b@c.d") && !AccountWhere("a@b@c.d");
  expect !StandardWhere("a b@c.d") && AccountWhere("a b@c.d");
  var st := new ServiceState;
  st.store := map[];
  st.metadata := map[];
  st.base_url := "https://example.org";
  expect RequiresShorten(st, "https://example.org/path", "XyZ123");
  expect RequiresShorten(st, "http://example.org", "123456");
  expect !RequiresShorten(st, "https://", "XyZ123");
  expect !RequiresShorten(st, "https://a b", "XyZ123");
  expect !RequiresShorten(st, "https://a\n", "XyZ123");
  expect !RequiresShorten(st, "https://a", "bad!12");
  expect !RequiresShorten(st, "https://a", "abc");
}
DAFNY
"${DAFNY_BIN:-dafny}" run --target:"${1:-py}" "$source_file"
