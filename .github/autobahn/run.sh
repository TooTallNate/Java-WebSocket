#!/usr/bin/env bash
# Usage (from the project root): run.sh server|client
set -euo pipefail
side=$1
image=crossbario/autobahn-testsuite:25.10.1
work=$PWD/target/autobahn

mvn -B -q test-compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
cp="target/classes:target/test-classes:$(cat target/classpath.txt)"
mkdir -p "$work"
cp .github/autobahn/fuzzing*.json "$work"
docker pull -q $image
wstest=(docker run --rm --user "$(id -u):$(id -g)" --network host -v "$work:/work" -w /work)

wait_for_port() {
  for _ in $(seq 30); do
    (echo > "/dev/tcp/127.0.0.1/$1") 2>/dev/null && return
    sleep 1
  done
  echo "Nothing listening on port $1" >&2
  return 1
}

if [ "$side" = server ]; then
  java -cp "$cp" org.java_websocket.example.AutobahnServerTest 9003 > "$work/java.log" 2>&1 &
  trap "kill $!" EXIT
  wait_for_port 9003
  "${wstest[@]}" $image wstest -m fuzzingclient -s fuzzingclient.json
else
  trap "docker rm -f fuzzingserver > /dev/null" EXIT
  "${wstest[@]}" -d --name fuzzingserver $image wstest -m fuzzingserver -s fuzzingserver.json
  wait_for_port 9001
  java -cp "$cp" org.java_websocket.example.AutobahnClientRunner 2> "$work/java.log"
fi

python3 .github/autobahn/check.py "$work/reports/${side}s/index.json"
