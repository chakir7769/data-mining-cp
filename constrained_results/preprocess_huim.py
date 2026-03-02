import argparse
import time
from typing import List, Tuple


def parse_int_list(s: str) -> List[int]:
    s = s.strip()
    if not s:
        return []
    return [int(x.strip()) for x in s.split(",") if x.strip()]


def parse_tx_line(line: str) -> Tuple[List[int], int, List[int]]:
    """
    Input line format:
        i1 i2 i3:TU:u1 u2 u3
    Returns: (items, TU, utils)
    """
    parts = line.strip().split(":")
    if len(parts) != 3:
        raise ValueError(f"Bad transaction line (expected exactly 3 parts with ':'): {line!r}")

    items_str, tu_str, utils_str = parts[0].strip(), parts[1].strip(), parts[2].strip()

    items = [int(x) for x in items_str.split()] if items_str else []
    tu = int(tu_str)
    utils = [int(x) for x in utils_str.split()] if utils_str else []

    if len(items) != len(utils):
        raise ValueError(f"Items/utils length mismatch: items={len(items)} utils={len(utils)} line={line!r}")

    return items, tu, utils


def main():
    ap = argparse.ArgumentParser(description="Preprocess HUIM dataset for EFIM/HUIMiner (SPMF format).")
    ap.add_argument("--input", required=True, help="Input dataset file (format: items:TU:utils)")
    ap.add_argument("--output", required=True, help="Output dataset file (same format: items:TU:utils)")
    ap.add_argument("--exclude", default="", help="Comma-separated item IDs to remove from transactions")
    ap.add_argument("--tumin", type=int, default=-(2**31), help="Keep only transactions with TU >= tumin")
    ap.add_argument("--tumax", type=int, default=(2**31 - 1), help="Keep only transactions with TU <= tumax")
    args = ap.parse_args()

    exclude = set(parse_int_list(args.exclude))

    t0 = time.perf_counter()

    in_tx = 0
    kept_tx = 0
    dropped_tu = 0
    dropped_empty = 0
    bad_lines = 0

    with open(args.input, "r", encoding="utf-8", errors="ignore") as fin, \
         open(args.output, "w", encoding="utf-8") as fout:

        for raw in fin:
            line = raw.strip()
            if not line or line.startswith("#") or line.startswith("%"):
                continue

            try:
                items, tu, utils = parse_tx_line(line)
            except Exception:
                bad_lines += 1
                continue

            in_tx += 1

            if tu < args.tumin or tu > args.tumax:
                dropped_tu += 1
                continue

            new_items = []
            new_utils = []
            for it, ut in zip(items, utils):
                if it in exclude:
                    continue
                new_items.append(it)
                new_utils.append(ut)

            if not new_items:
                dropped_empty += 1
                continue

            new_tu = sum(new_utils)

            fout.write(" ".join(map(str, new_items)))
            fout.write(":")
            fout.write(str(new_tu))
            fout.write(":")
            fout.write(" ".join(map(str, new_utils)))
            fout.write("\n")

            kept_tx += 1

    t1 = time.perf_counter()
    ms = int((t1 - t0) * 1000)

    print(f"Preprocess time: {ms} ms")
    print(f"Transactions read: {in_tx}")
    print(f"Transactions kept: {kept_tx}")
    print(f"Dropped by TU filter: {dropped_tu}")
    print(f"Dropped empty after exclusion: {dropped_empty}")
    if bad_lines:
        print(f"Bad/unparsed lines skipped: {bad_lines}")
    print(f"Wrote: {args.output}")


if __name__ == "__main__":
    main()