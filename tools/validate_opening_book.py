#!/usr/bin/env python3
"""
Validate the ChessVision opening book asset.

Checks the tab separated format used by app/src/main/assets/opening_book.tsv:
  - header comment present
  - every position line has 6 fields, every move line has 4
  - move percentages are numeric and within 0..100
  - FEN keys use the ChessVision shape (placement side castling - 0 1)
  - the opening position exists

Usage: python3 tools/validate_opening_book.py [path]
"""
import sys


START_KEY = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"


def main():
    path = sys.argv[1] if len(sys.argv) > 1 else "app/src/main/assets/opening_book.tsv"
    errors = []
    positions = 0
    moves = 0
    bands = set()
    seen_start = False

    with open(path, "r", encoding="utf-8") as handle:
        first = handle.readline().strip()
        if not first.startswith("#chessvision-opening-book"):
            errors.append("missing opening book header comment")
        for number, line in enumerate(handle, start=2):
            line = line.rstrip("\n")
            if not line.strip():
                continue
            fields = line.split("\t")
            if len(fields) == 6:
                positions += 1
                key = fields[0]
                if key.count(" ") != 5:
                    errors.append("line %d: fen key is not a 6 field fen: %s" % (number, key))
                if not key.endswith("- 0 1"):
                    errors.append("line %d: fen key must end with '- 0 1': %s" % (number, key))
                if key == START_KEY:
                    seen_start = True
                bands.add(fields[5])
                if len(fields[4]) and not fields[4].isdigit():
                    errors.append("line %d: move count is not a number" % number)
            elif len(fields) == 4:
                moves += 1
                try:
                    percentage = float(fields[2])
                except ValueError:
                    errors.append("line %d: percentage is not numeric: %s" % (number, fields[2]))
                    continue
                if percentage < 0 or percentage > 100:
                    errors.append("line %d: percentage out of range: %s" % (number, percentage))
                if not fields[0] or len(fields[0]) < 4:
                    errors.append("line %d: invalid uci move: %s" % (number, fields[0]))
            else:
                errors.append("line %d: expected 6 or 4 tab separated fields, got %d" % (number, len(fields)))

    if positions == 0:
        errors.append("no positions found")
    if not seen_start:
        errors.append("opening position not found in the book")
    if moves == 0:
        errors.append("no moves found")

    print("opening book: %d positions, %d moves, bands: %s" % (
        positions, moves, ", ".join(sorted(bands))))
    if errors:
        for message in errors[:20]:
            print("ERROR " + message, file=sys.stderr)
        if len(errors) > 20:
            print("ERROR ... and %d more" % (len(errors) - 20), file=sys.stderr)
        return 1
    print("opening book OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
