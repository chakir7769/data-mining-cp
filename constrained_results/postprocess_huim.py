import argparse
import time
from typing import List, Tuple


def parse_int_list(s: str) -> List[int]:
    s = s.strip()
    if not s:
        return []
    return [int(x.strip()) for x in s.split(",") if x.strip()]


def parse_spmf_pattern_line(line: str) -> Tuple[List[int], int]:
    """
    Typical SPMF HUIM output:
        i1 i2 i3 #UTIL: 1234
    Returns: (items, util)
    """
    line = line.strip()
    if not line:
        raise ValueError("Empty line")

    # Split around '#UTIL:'
    marker = "#UTIL:"
    if marker not in line:
        raise ValueError(f"Missing {marker} in line: {line!r}")

    left, right = line.split(marker, 1)
    items_str = left.strip()
    util_str = right.strip()

    items = [int(x) for x in items_str.split()] if items_str else []
    util = int(util_str)

    return items, util


def main():
    ap = argparse.ArgumentParser(description="Postprocess HUIM patterns produced by SPMF algorithms.")
    ap.add_argument("--input", required=True, help="Raw patterns file from EFIM/HUIMiner (SPMF output)")
    ap.add_argument("--output", required=True, help="Filtered patterns output file")
    ap.add_argument("--include", default="", help="Comma-separated required item IDs")
    ap.add_argument("--minsize", type=int, default=1, help="Min itemset size")
    ap.add_argument("--maxsize", type=int, default=10**9, help="Max itemset size")
    ap.add_argument("--maxutil", type=int, default=-1, help="Keep only patterns with util <= maxutil (optional)")
    args = ap.parse_args()

    include = set(parse_int_list(args.include))
    maxutil = args.maxutil

    t0 = time.perf_counter()

    read_n = 0
    kept_n = 0
    bad_lines = 0

    with open(args.input, "r", encoding="utf-8", errors="ignore") as fin, \
         open(args.output, "w", encoding="utf-8") as fout:

        for raw in fin:
            line = raw.strip()
            if not line or line.startswith("#") or line.startswith("%"):
                continue

            try:
                items, util = parse_spmf_pattern_line(line)
            except Exception:
                bad_lines += 1
                continue

            read_n += 1

            k = len(items)
            if k < args.minsize or k > args.maxsize:
                continue

            if include and not include.issubset(items):
                continue

            if maxutil >= 0 and util > maxutil:
                continue

            fout.write(line)
            fout.write("\n")
            kept_n += 1

    t1 = time.perf_counter()
    ms = int((t1 - t0) * 1000)

    print(f"Postprocess time: {ms} ms")
    print(f"Patterns read: {read_n}")
    print(f"Patterns kept: {kept_n}")
    if bad_lines:
        print(f"Bad/unparsed lines skipped: {bad_lines}")
    print(f"Wrote: {args.output}")


if __name__ == "__main__":
    main()