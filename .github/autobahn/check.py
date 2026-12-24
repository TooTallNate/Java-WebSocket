"""Fail the build if an Autobahn report contains failed cases."""
import json
import re
import sys

# Known failures per side, as regular expressions matching whole case ids.
KNOWN = {
    # 7.5.1: close behavior only. 9.7.x: intermittent timeout.
    "servers": [r"7\.5\.1", r"9\.7\.\d+"],
    "clients": [],
}
MIN_CASES = 500  # guards against an aborted run passing with a partial report

path = sys.argv[1]
side = path.replace("\\", "/").split("/")[-2]
with open(path) as report:
    cases = json.load(report)["Java-WebSocket"]

failed = []
for case, result in sorted(cases.items()):
    verdicts = (result["behavior"], result["behaviorClose"])
    bad = any(v.startswith(("FAILED", "WRONG CODE")) for v in verdicts)
    if bad and not any(re.fullmatch(p, case) for p in KNOWN[side]):
        failed.append("%s: behavior=%s, behaviorClose=%s" % ((case,) + verdicts))

print("%d cases, %d unexpected failures" % (len(cases), len(failed)))
print("\n".join(failed))
if failed or len(cases) < MIN_CASES:
    sys.exit(1)
