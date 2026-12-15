#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
mvn -q test dependency:build-classpath -Dmdep.outputFile=target/batch-two-classpath "$@"
cp="target/test-classes:target/classes:$(cat target/batch-two-classpath)"
tmp=$(mktemp -d)
owner=0
start_app() {
  java -cp "$cp" com.xchat.XChatApplication --server.address=127.0.0.1 --server.port="$1" --xchat.data-dir="$tmp/$1" --xchat.owner-port="$owner" "${@:2}" >"target/check-$1.log" 2>&1 &
  pid=$!
}
start_app 18081 --xchat.max-connections-per-ip=2 --xchat.chat-burst=1 --xchat.chat-per-second=1
direct=$pid
cleanup() {
  kill "$direct" "${proxy:-$direct}" 2>/dev/null || true
  wait || true
  rm -rf "$tmp"
}
trap cleanup EXIT
owner=19092
start_app 18082 --xchat.trusted-proxy=127.0.0.1 --xchat.max-connections-per-ip=1
proxy=$pid
wait_ready() {
  local port=$1
  for i in {1..100}; do
    grep -q 'Started XChatApplication' "target/check-$port.log" && break
    sleep .2
  done
  grep -q 'Started XChatApplication' "target/check-$port.log" || { tail "target/check-$port.log"; exit 1; }
}
wait_ready 18081
wait_ready 18082
java -cp "$cp" com.xchat.AdmissionCheck
node scripts/owner-check.mjs "$tmp/18082" before
kill "$proxy"
wait "$proxy" || true
start_app 18082 --xchat.trusted-proxy=127.0.0.1 --xchat.max-connections-per-ip=1
proxy=$pid
wait_ready 18082
node scripts/owner-check.mjs "$tmp/18082" after
