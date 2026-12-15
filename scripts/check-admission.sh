#!/bin/bash
set -eu
cd "$(dirname "$0")/.."
mvn -q test-compile dependency:build-classpath -Dmdep.outputFile=target/batch-two-classpath "$@"
cp="target/test-classes:target/classes:$(cat target/batch-two-classpath)"
java -cp "$cp" com.xchat.BatchTwoCheck
start_app() {
  java -cp "$cp" com.xchat.XChatApplication --server.address=127.0.0.1 --server.port="$1" "${@:2}" >"target/check-$1.log" 2>&1 &
  pid=$!
}
start_app 18081 --xchat.max-connections-per-ip=2 --xchat.chat-burst=1 --xchat.chat-per-second=1
direct=$pid
trap 'kill "$direct" "${proxy:-$direct}" 2>/dev/null || true' EXIT
start_app 18082 --xchat.trusted-proxy=127.0.0.1 --xchat.max-connections-per-ip=1
proxy=$pid
for port in 18081 18082; do
  for i in {1..100}; do
    grep -q 'Started XChatApplication' "target/check-$port.log" && break
    sleep .2
  done
  grep -q 'Started XChatApplication' "target/check-$port.log" || { tail "target/check-$port.log"; exit 1; }
done
java -cp "$cp" com.xchat.AdmissionCheck
