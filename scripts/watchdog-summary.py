#!/usr/bin/env python3
"""Print per-test START/END + duration from a timestamped gradle console log."""
import re, sys
def sec(h, m, s): return int(h)*3600 + int(m)*60 + int(s)
pat = re.compile(r'^\[([0-9]{2}):([0-9]{2}):([0-9]{2})\] (.*) > (.*) (STARTED|PASSED|FAILED|SKIPPED)$')
start = {}
with open(sys.argv[1], errors='ignore') as f:
    for line in f:
        m = pat.match(line.rstrip('\n'))
        if not m: continue
        ts = sec(m.group(1), m.group(2), m.group(3))
        cls, meth, st = m.group(4), m.group(5), m.group(6)
        key = f"{cls} > {meth}"
        if st == 'STARTED':
            start[key] = ts
        elif key in start:
            print("  [%4ds] %s %s" % (ts - start[key], key, st))
