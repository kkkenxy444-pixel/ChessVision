#!/usr/bin/env python3
"""
Build the ChessVision opening book asset from the public Lichess database.

Output: app/src/main/assets/opening_book.tsv

Schema (compact, size matters inside an APK):
    #chessvision-opening-book|v1|source=lichess-masters|generated=2026-12-06
    <chessvision-normalized fen>	<eco>	<name>	<total games>	<move count>	<band>
    <uci>	<san>	<percentage>	<games>
    ...

The book key is the SAME FEN shape ChessVision produces at runtime:
    <placement> <side> <positional-castling> - 0 1
so a lookup is an exact map hit with no normalization at lookup time.

DATA SOURCES
------------
Default (no token needed):
    https://explorer.lichess.ovh/masters
    Public database of ~3.2M master games. Frequencies are real, but they describe
    master level play.

With a Lichess API token (free: account settings -> personal access token):
    https://explorer.lichess.ovh/lichess
    The player database (~5M games) which needs a Bearer token and supports
    rating buckets. This is what allows per-ELO bands, e.g.:

        LICHESS_TOKEN=lip_xxx BOOK_BANDS="0-1500,1500-1800,1800-2100,2100-2400,2400-" \
            python3 tools/build_opening_book.py

    Band syntax: "<lo>-<hi>" where lo/hi are player rating bounds. "all" means the
    unfiltered database (always crawled first and used as the fallback band).
"""
import json
import os
import sys
import threading
import time
import urllib.parse
import urllib.request
from collections import deque

API_MASTERS = "https://explorer.lichess.ovh/masters"
API_PLAYERS = "https://explorer.lichess.ovh/lichess"
START_FEN = "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1"

MAX_PLY = int(os.environ.get("BOOK_MAX_PLY", "14"))
MAX_REQUESTS = int(os.environ.get("BOOK_MAX_REQUESTS", "7000"))
THROTTLE = float(os.environ.get("BOOK_THROTTLE", "0.12"))
MIN_GAMES = int(os.environ.get("BOOK_MIN_GAMES", "20"))
MIN_SHARE = float(os.environ.get("BOOK_MIN_SHARE", "0.005"))
MAX_BRANCH = int(os.environ.get("BOOK_MAX_BRANCH", "8"))
WORKERS = int(os.environ.get("BOOK_WORKERS", "8"))
OUT = os.environ.get("BOOK_OUT", "app/src/main/assets/opening_book.tsv")
CACHE = os.environ.get("BOOK_CACHE", "/tmp/book_cache.json")
TOKEN = os.environ.get("LICHESS_TOKEN", "").strip()
BANDS = [b.strip() for b in os.environ.get("BOOK_BANDS", "all").split(",") if b.strip()]

FILES = "abcdefgh"


def sq(file_idx, rank):
    return rank * 8 + file_idx


def name_of(index):
    return FILES[index % 8] + str(index // 8 + 1)


def parse_index(text):
    return (ord(text[0]) - 97) + (int(text[1]) - 1) * 8


class Position:
    """Board + side + real castling rights + en-passant square."""

    __slots__ = ("board", "white_to_move", "castling", "ep")

    def __init__(self, board, white_to_move, castling, ep):
        self.board = board
        self.white_to_move = white_to_move
        self.castling = castling
        self.ep = ep

    def copy(self):
        return Position(dict(self.board), self.white_to_move, set(self.castling), self.ep)

    def placement(self):
        rows = []
        for rank in range(7, -1, -1):
            out = []
            empty = 0
            for file_idx in range(8):
                piece = self.board.get(sq(file_idx, rank))
                if piece is None:
                    empty += 1
                else:
                    if empty:
                        out.append(str(empty))
                        empty = 0
                    out.append(piece)
            if empty:
                out.append(str(empty))
            rows.append("".join(out))
        return "/".join(rows)

    def positional_castling(self):
        """ChessVision's FenComposer.inferCastling rule: purely positional."""
        rights = ""
        if self.board.get(sq(4, 0)) == "K":
            if self.board.get(sq(7, 0)) == "R":
                rights += "K"
            if self.board.get(sq(0, 0)) == "R":
                rights += "Q"
        if self.board.get(sq(4, 7)) == "k":
            if self.board.get(sq(7, 7)) == "r":
                rights += "k"
            if self.board.get(sq(0, 7)) == "r":
                rights += "q"
        return rights or "-"

    def book_key(self):
        side = "w" if self.white_to_move else "b"
        return "%s %s %s - 0 1" % (self.placement(), side, self.positional_castling())

    def real_fen(self):
        side = "w" if self.white_to_move else "b"
        rights = "".join(c for c in "KQkq" if c in self.castling) or "-"
        ep = name_of(self.ep) if self.ep is not None else "-"
        return "%s %s %s %s 0 1" % (self.placement(), side, rights, ep)

    def apply_uci(self, uci):
        pos = self.copy()
        board = pos.board
        from_idx = parse_index(uci[0:2])
        to_idx = parse_index(uci[2:4])
        promotion = uci[4] if len(uci) > 4 else None
        piece = board.get(from_idx)
        if piece is None:
            return None
        target = board.get(to_idx)
        white = piece.isupper()

        if piece.upper() == "P" and target is None and (to_idx % 8) != (from_idx % 8):
            capture_sq = to_idx - 8 if white else to_idx + 8
            if board.get(capture_sq) is not None:
                del board[capture_sq]

        if target is not None:
            if target.upper() == "K":
                return None
            if to_idx == sq(0, 0):
                pos.castling.discard("Q")
            elif to_idx == sq(7, 0):
                pos.castling.discard("K")
            elif to_idx == sq(0, 7):
                pos.castling.discard("q")
            elif to_idx == sq(7, 7):
                pos.castling.discard("k")

        del board[from_idx]
        board[to_idx] = promotion.upper() if (promotion and white) else (promotion.lower() if promotion else piece)

        if piece == "K" and from_idx == sq(4, 0) and to_idx == sq(6, 0):
            rook = board.pop(sq(7, 0), None)
            if rook:
                board[sq(5, 0)] = rook
        elif piece == "K" and from_idx == sq(4, 0) and to_idx == sq(2, 0):
            rook = board.pop(sq(0, 0), None)
            if rook:
                board[sq(3, 0)] = rook
        elif piece == "k" and from_idx == sq(4, 7) and to_idx == sq(6, 7):
            rook = board.pop(sq(7, 7), None)
            if rook:
                board[sq(5, 7)] = rook
        elif piece == "k" and from_idx == sq(4, 7) and to_idx == sq(2, 7):
            rook = board.pop(sq(0, 7), None)
            if rook:
                board[sq(3, 7)] = rook

        if piece == "K":
            pos.castling.difference_update({"K", "Q"})
        elif piece == "k":
            pos.castling.difference_update({"k", "q"})
        elif piece == "R" and from_idx == sq(7, 0):
            pos.castling.discard("K")
        elif piece == "R" and from_idx == sq(0, 0):
            pos.castling.discard("Q")
        elif piece == "r" and from_idx == sq(7, 7):
            pos.castling.discard("k")
        elif piece == "r" and from_idx == sq(0, 7):
            pos.castling.discard("q")

        pos.ep = None
        if piece.upper() == "P" and abs(to_idx - from_idx) == 16:
            pos.ep = from_idx + 8 if white else from_idx - 8
        pos.white_to_move = not pos.white_to_move
        return pos


def position_from_fen(fen):
    parts = fen.split()
    placement, side, rights, ep = parts[0], parts[1], parts[2], parts[3]
    board = {}
    ranks = placement.split("/")
    for r, row in enumerate(ranks):
        rank = 7 - r
        file_idx = 0
        for ch in row:
            if ch.isdigit():
                file_idx += int(ch)
            else:
                board[sq(file_idx, rank)] = ch
                file_idx += 1
    castling = set() if rights == "-" else set(rights)
    ep_idx = None if ep == "-" else parse_index(ep)
    return Position(board, side == "w", castling, ep_idx)


_cache = {}
if os.path.exists(CACHE):
    try:
        with open(CACHE, "r", encoding="utf-8") as handle:
            _cache = json.load(handle)
    except Exception:
        _cache = {}

_lock = threading.Lock()


def band_params(band):
    """Translate a band spec into the explorer 'ratings' query parameter."""
    if band == "all":
        return ""
    lo, _, hi = band.partition("-")
    lo = lo.strip()
    hi = hi.strip()
    if not lo or not hi:
        return ""
    return "&ratings=%s,%s" % (lo, hi)


def fetch(fen, band):
    key = fen + "|" + band
    if key in _cache:
        return _cache[key]
    api = API_PLAYERS if (TOKEN and band != "all") else API_MASTERS
    url = api + "?fen=" + urllib.parse.quote(fen) + "&topGames=0" + band_params(band)
    last_error = None
    for attempt in range(4):
        try:
            headers = {"User-Agent": "ChessVisionBookBuilder/1.0"}
            if TOKEN and band != "all":
                headers["Authorization"] = "Bearer " + TOKEN
            request = urllib.request.Request(url, headers=headers)
            with urllib.request.urlopen(request, timeout=25) as response:
                data = json.loads(response.read().decode("utf-8"))
            _cache[key] = data
            return data
        except Exception as exc:  # noqa: BLE001
            last_error = exc
            time.sleep(1.5 * (attempt + 1))
    print("  ! failed %s [%s] (%s)" % (fen, band, last_error), file=sys.stderr)
    _cache[key] = None
    return None


def fetch_many(fens, band, workers=None):
    """Fetch several positions in parallel; missing ones are returned as None."""
    workers = workers or WORKERS
    out = {}
    pending = []
    for fen in fens:
        key = fen + "|" + band
        if key in _cache:
            out[fen] = _cache[key]
        else:
            pending.append(fen)
    if not pending:
        return out

    from concurrent.futures import ThreadPoolExecutor

    def worker(fen):
        data = fetch(fen, band)
        with _lock:
            _cache[fen + "|" + band] = data
        return fen, data

    with ThreadPoolExecutor(max_workers=workers) as pool:
        for fen, data in pool.map(worker, pending):
            out[fen] = data
    return out


def crawl(band, max_requests):
    """Breadth-first crawl of the opening tree for one rating band."""
    start = position_from_fen(START_FEN)
    level = [(start, 0, None, None)]
    visited = set()
    positions = {}
    requests = 0
    while level and requests < max_requests:
        fens = [pos.real_fen() for pos, _, _, _ in level]
        todo = [f for f in fens if f not in visited]
        for f in todo:
            visited.add(f)
        fetched = fetch_many(todo, band)
        requests += len(todo)
        print("  [%s] level %d: %d requests, %d positions" % (
            band, level[0][1], len(todo), len(positions)), flush=True)
        next_level = []
        for (pos, ply, eco, name), fen in zip(level, fens):
            data = fetched.get(fen)
            if not data:
                continue
            moves = data.get("moves") or []
            total = float(data.get("white", 0) + data.get("draws", 0) + data.get("black", 0))
            if total <= 0:
                continue
            kept = []
            for entry in moves:
                games = entry.get("white", 0) + entry.get("draws", 0) + entry.get("black", 0)
                if games < MIN_GAMES:
                    continue
                if games / total < MIN_SHARE:
                    continue
                kept.append((games, entry))
            kept.sort(key=lambda item: item[0], reverse=True)
            kept = kept[:MAX_BRANCH]
            if not kept:
                continue
            kept_total = float(sum(g for g, _ in kept))
            move_rows = []
            for games, entry in kept:
                opening = entry.get("opening") or {}
                move_rows.append({
                    "u": entry.get("uci"),
                    "s": entry.get("san"),
                    "w": round(games / kept_total * 100.0, 1),
                    "g": games,
                })
                if ply + 1 >= MAX_PLY:
                    continue
                child = pos.apply_uci(entry.get("uci", ""))
                if child is None:
                    continue
                child_eco = opening.get("eco") or None
                child_name = opening.get("name") or None
                named = bool(child_eco)
                is_top = games == kept[0][0]
                if named or is_top:
                    next_level.append((child, ply + 1, child_eco, child_name))
            positions[pos.book_key()] = {
                "eco": eco,
                "n": name,
                "g": int(total),
                "m": move_rows,
            }
        level = next_level
    return positions


def main():
    all_positions = []
    for band in BANDS:
        if band != "all" and not TOKEN:
            print("! skipping band %s: no LICHESS_TOKEN set" % band, file=sys.stderr)
            continue
        api = API_PLAYERS if (TOKEN and band != "all") else API_MASTERS
        print("crawling band %s via %s" % (band, api), flush=True)
        all_positions.append((band, crawl(band, MAX_REQUESTS)))

    lines = []
    lines.append("#chessvision-opening-book|v1|source=%s|generated=%s" % (
        "lichess-players" if TOKEN else "lichess-masters",
        time.strftime("%Y-%m-%d")))
    for band, positions in all_positions:
        for key in sorted(positions.keys()):
            node = positions[key]
            moves = node.get("m") or []
            eco = node.get("eco") or ""
            name = node.get("n") or ""
            lines.append("%s	%s	%s	%d	%d	%s" % (
                key, eco, name, node.get("g", 0), len(moves), band))
            for m in moves:
                lines.append("%s	%s	%s	%d" % (
                    m.get("u", ""), m.get("s") or "", m.get("w", 0), m.get("g", 0)))
    out = "\n".join(lines) + "\n"
    os.makedirs(os.path.dirname(OUT) or ".", exist_ok=True)
    with open(OUT, "w", encoding="utf-8") as handle:
        handle.write(out)
    with open(CACHE, "w", encoding="utf-8") as handle:
        json.dump(_cache, handle, separators=(",", ":"))
    total_positions = sum(len(p) for _, p in all_positions)
    print("positions: %d, bands: %d, bytes: %d" % (
        total_positions, len(all_positions), os.path.getsize(OUT)))


if __name__ == "__main__":
    main()
