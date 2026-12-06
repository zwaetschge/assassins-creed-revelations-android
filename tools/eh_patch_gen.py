"""Apply config/eh_wrap.txt to an already lifted gen/ tree.

tools/run_lift.py wraps the functions listed in config/eh_wrap.txt while it lifts
(sub_X body -> sub_X_eh, sub_X becomes a RECOMP_EH_WRAP stub). When the list is
regenerated for a new title (tools/eh_funcs.py) without re-lifting, this script
performs exactly the same text transform in place, so gen/ and
runtime/src/eh_table.inc stay consistent.

usage: tools/eh_patch_gen.py [--check]
"""
import glob
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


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
    wraps = read_va_list(os.path.join(ROOT, "config/eh_wrap.txt"))
    files = {}
    for f in sorted(glob.glob(os.path.join(ROOT, "gen/recomp_*.c"))):
        files[f] = open(f).read()

    todo = []       # (va, file)
    already, missing = [], []
    for va in sorted(wraps):
        defn = "RECOMP_FN_DEF(sub_%08X) {" % va
        stub = "RECOMP_FN_DEF(sub_%08X) { RECOMP_EH_WRAP(" % va
        if any(stub in t for t in files.values()):
            already.append(va)
            continue
        for f, text in files.items():
            if defn in text:
                if text.count(defn) != 1:
                    raise SystemExit("%08X: %d definitions in %s" % (va, text.count(defn), f))
                todo.append((va, f))
                break
        else:
            missing.append(va)

    if check:
        print("would wrap %d, already wrapped %d, missing %d" % (len(todo), len(already), len(missing)))
        return 0

    touched = set()
    for va, f in todo:
        files[f] = files[f].replace(
            "RECOMP_FN_DEF(sub_%08X) {" % va, "static RECOMP_FN_DEF(sub_%08X_eh) {" % va, 1)
        touched.add(f)
    for va, f in todo:
        files[f] = files[f].rstrip("\n") + (
            "\n\n/* C++ try blocks (%s): through the runtime's exception anchor */\n"
            "RECOMP_FN_DEF(sub_%08X) { RECOMP_EH_WRAP(0x%08Xu, sub_%08X_eh); }\n"
            % (wraps[va], va, va, va))
    for f in touched:
        open(f, "w").write(files[f])
    print("wrapped %d function(s); already %d; missing in gen %d" % (len(todo), len(already), len(missing)))
    if missing:
        print("missing:", " ".join("%08X" % v for v in missing))
    return 0


if __name__ == "__main__":
    sys.exit(main())
