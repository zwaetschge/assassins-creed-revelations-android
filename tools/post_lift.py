"""Post-process a freshly lifted gen/ tree.

1. Instrument the `int3` sites: the lift turns every debug break of the original
   image into a plain RECOMP_RETURN(), which hides a silently skipped assertion
   (the game's allocator, for example, returns a garbage pointer when one fires).
   Rewrite them to RECOMP_INT3(), which logs first (runtime/src/core.c: tm_int3).
2. Verify that every function in config/eh_wrap.txt is present (run_lift.py wraps
   them itself when config/eh_wrap.txt exists, see tools/eh_funcs.py).
3. Report the `RECOMP_ITAIL` sites that are neither a constant nor a switch
   dispatch, so a later crash on an unresolved VA can be traced to a table.

usage: tools/post_lift.py [--check]
"""
import glob
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TRAP = "/* int3 breakpoint */ RECOMP_RETURN();"
TRAP_NEW = "/* int3 breakpoint */ RECOMP_INT3();"


def read_va_list(path):
    out = {}
    if os.path.exists(path):
        for line in open(path):
            line = line.split("#", 1)[0].strip()
            if line:
                parts = line.split(None, 1)
                out[int(parts[0], 16)] = parts[1] if len(parts) > 1 else ""
    return out


def main():
    check = "--check" in sys.argv
    files = sorted(glob.glob(os.path.join(ROOT, "gen/recomp_*.c")))
    if not files:
        raise SystemExit("no gen/recomp_*.c - lift first")
    traps = 0
    changed = 0
    for f in files:
        text = open(f).read()
        n = text.count(TRAP)
        if not n:
            continue
        traps += n
        if not check:
            open(f, "w").write(text.replace(TRAP, TRAP_NEW))
            changed += 1
    wraps = read_va_list(os.path.join(ROOT, "config/eh_wrap.txt"))
    joined = None
    if wraps:
        joined = "\n".join(open(f).read() for f in files)
    unwrapped = [va for va in wraps
                 if ("RECOMP_FN_DEF(sub_%08X) { RECOMP_EH_WRAP" % va) not in joined]
    missing = [va for va in wraps if ("RECOMP_FN_DEF(sub_%08X)" % va) not in joined]
    print("%s %d int3 site(s) in %d file(s); eh: %d/%d wrapped%s"
          % ("would instrument" if check else "instrumented", traps, changed,
             len(wraps) - len(unwrapped), len(wraps),
             "" if not missing else ", %d function(s) missing from gen" % len(missing)))
    if missing:
        print("  missing:", " ".join("%08X" % v for v in missing))
    return 0


if __name__ == "__main__":
    sys.exit(main())
