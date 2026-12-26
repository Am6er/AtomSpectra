"""Emit zero-based source ranges for reproducible ASWF slice measurements."""

import argparse
import csv
import sys


def cases(rows, lengths):
    yield "whole", 0, rows
    for length in sorted(set(lengths)):
        if length == rows:
            continue
        last_start = rows - length
        for label, start in (("begin", 0), ("middle", last_start // 2), ("end", last_start)):
            yield label, start, start + length


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("rows", type=int, help="actual source row count")
    parser.add_argument("lengths", nargs="*", type=int, help="slice sizes in source rows")
    args = parser.parse_args()
    if args.rows < 1 or any(n < 1 or n > args.rows for n in args.lengths):
        parser.error("require rows >= 1 and each length in [1, rows]")
    lengths = args.lengths or [1, max(1, args.rows // 100), max(1, args.rows // 2)]
    out = csv.writer(sys.stdout, lineterminator="\n")
    out.writerow(["position", "rows", "first0", "last0_inclusive", "stop0_exclusive"])
    for label, first, stop in cases(args.rows, lengths):
        out.writerow([label, stop - first, first, stop - 1, stop])


if __name__ == "__main__":
    main()
