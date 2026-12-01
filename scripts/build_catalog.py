#!/usr/bin/env python3
"""
Builds a Room-compatible prebuilt SQLite catalog (`pocket_tactics_v7.db.zst`) and
manifest (`catalog_v7.json`) directly from Lichess's `lichess_db_puzzle.csv.zst`
and the checked-in Room schema JSON (`app/schemas/.../7.json`).

Reading the Room schema JSON guarantees exact table definitions, index names,
`PRAGMA user_version`, and `room_master_table.identity_hash` so Android Room
opens the downloaded database with zero migration or verification errors.
"""

from __future__ import annotations

import argparse
import csv
import hashlib
import io
import json
import shutil
import sqlite3
import subprocess
import sys
import tempfile
import time
from collections import defaultdict
from pathlib import Path

EXPECTED_COLUMNS = [
    "PuzzleId",
    "FEN",
    "Moves",
    "Rating",
    "RatingDeviation",
    "Popularity",
    "NbPlays",
    "Themes",
    "GameUrl",
]

LICHESS_ORIGIN = "https://lichess.org/"
LO_BITS = 62
MAX_THEMES = LO_BITS * 2
RARE_THEME_THRESHOLD = 50_000
BATCH_SIZE = 50_000
MAX_REJECTED_PERCENT = 1


def load_room_schema(schema_path: Path) -> dict:
    with schema_path.open("r", encoding="utf-8") as fh:
        doc = json.load(fh)
    db = doc["database"]
    if "version" not in db or "identityHash" not in db or "entities" not in db:
        raise ValueError(f"Unexpected Room schema format in {schema_path}")
    return db


def zstd_binary() -> str:
    """The `zstd` command-line tool, the script's only dependency outside the standard library."""
    zstd_bin = shutil.which("zstd")
    if not zstd_bin:
        raise RuntimeError("The `zstd` command-line tool is required (e.g. `apt-get install zstd`).")
    return zstd_bin


def open_csv_stream(input_path: Path):
    """Returns (text_stream, optional_subprocess) for either .zst or plain .csv inputs."""
    if input_path.suffix == ".zst":
        proc = subprocess.Popen(
            [zstd_binary(), "-dc", str(input_path)],
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
        )
        assert proc.stdout is not None
        return io.TextIOWrapper(proc.stdout, encoding="utf-8", errors="strict", newline=""), proc
    return input_path.open("r", encoding="utf-8", newline=""), None


def parse_line(
    line: str,
    import_id: int,
    theme_to_bit: dict[str, int],
) -> tuple[tuple, list[str], int] | None:
    stripped = line.rstrip("\r\n")
    if not stripped or not stripped.strip() or stripped.startswith("PuzzleId,"):
        return None

    if '"' not in stripped:
        cols = stripped.split(",")
    else:
        cols = next(csv.reader([stripped]))

    if len(cols) < 8:
        return None

    puzzle_id = cols[0].strip()
    fen = cols[1].strip()
    moves = cols[2].strip()
    try:
        rating = int(cols[3].strip())
    except ValueError:
        return None

    if not puzzle_id or not fen or " " not in moves:
        return None

    themes_raw = cols[7].strip()
    game_url_raw = cols[8].strip() if len(cols) > 8 else ""
    if game_url_raw.startswith(LICHESS_ORIGIN):
        game_url = game_url_raw[len(LICHESS_ORIGIN) :]
    else:
        game_url = game_url_raw

    unique_themes: list[str] = []
    mask_lo = 0
    mask_hi = 0
    if themes_raw:
        seen = set()
        for token in themes_raw.split(" "):
            if not token or token in seen:
                continue
            seen.add(token)
            unique_themes.append(token)
            bit = theme_to_bit.get(token)
            if bit is None:
                if len(theme_to_bit) >= MAX_THEMES:
                    continue
                bit = len(theme_to_bit)
                theme_to_bit[token] = bit
            if bit < LO_BITS:
                mask_lo |= 1 << bit
            else:
                mask_hi |= 1 << (bit - LO_BITS)

    row = (
        puzzle_id,
        fen,
        moves,
        rating,
        " ".join(unique_themes),
        game_url,
        0,          # isSolved
        import_id,  # importId
        0,          # ratingDeviation
        0,          # popularity
        0,          # nbPlays
        "",         # openingTags
        mask_lo,
        mask_hi,
    )
    return row, unique_themes, rating


def verify_header(header_line: str) -> None:
    cleaned = header_line.strip().lstrip("\ufeff")
    cols = [c.strip() for c in next(csv.reader([cleaned]))]
    if len(cols) < len(EXPECTED_COLUMNS) or any(
        cols[i] != EXPECTED_COLUMNS[i] for i in range(len(EXPECTED_COLUMNS))
    ):
        raise ValueError(f"Unexpected Lichess CSV header: {header_line!r}")


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        while True:
            chunk = fh.read(1024 * 1024)
            if not chunk:
                break
            digest.update(chunk)
    return digest.hexdigest()


def compress_zstd(src: Path, dst: Path, level: int = 15) -> None:
    """
    Compresses with level <= 15 (default window <= 8 MB) so Android ZstdInputStream
    never needs a huge decompression window buffer on low-RAM phones.
    """
    subprocess.run(
        [zstd_binary(), "-T0", f"-{level}", "--force", str(src), "-o", str(dst)],
        check=True,
    )


def build_database(
    schema_path: Path,
    input_path: Path,
    output_dir: Path,
    max_rows: int | None = None,
    zstd_level: int = 15,
    keep_uncompressed: bool = False,
    asset_name: str | None = None,
) -> dict:
    t0 = time.monotonic()
    schema = load_room_schema(schema_path)
    version = int(schema["version"])
    identity_hash = str(schema["identityHash"])
    built_at_ms = int(time.time() * 1000)

    output_dir.mkdir(parents=True, exist_ok=True)
    db_name = f"pocket_tactics_v{version}.db"
    # A per-build asset name lets the release keep the previous build downloadable while the
    # manifest still points at it, so publishing never breaks a download in progress.
    asset_name = asset_name or f"{db_name}.zst"
    if "/" in asset_name or "\\" in asset_name or not asset_name.endswith(".db.zst"):
        raise ValueError(f"Asset name must be a plain *.db.zst file name: {asset_name!r}")
    manifest_name = f"catalog_v{version}.json"

    db_path = output_dir / db_name
    zst_path = output_dir / asset_name
    manifest_path = output_dir / manifest_name
    if db_path.exists():
        db_path.unlink()

    conn = sqlite3.connect(str(db_path))
    conn.isolation_level = None  # explicit transactions
    cur = conn.cursor()

    # Fast bulk-load settings for a brand-new database built offline in CI.
    cur.execute("PRAGMA page_size = 4096")
    cur.execute("PRAGMA journal_mode = OFF")
    cur.execute("PRAGMA synchronous = OFF")
    cur.execute("PRAGMA locking_mode = EXCLUSIVE")
    cur.execute("PRAGMA temp_store = MEMORY")
    cur.execute("PRAGMA cache_size = -2000000")
    cur.execute("PRAGMA threads = 4")

    deferred_index_sql: list[str] = []
    for entity in schema["entities"]:
        table = entity["tableName"]
        cur.execute(entity["createSql"].replace("${TABLE_NAME}", table))
        for idx in entity.get("indices", []):
            deferred_index_sql.append(idx["createSql"].replace("${TABLE_NAME}", table))

    for sql in schema.get("setupQueries", []):
        cur.execute(sql)
    cur.execute(f"PRAGMA user_version = {version}")

    theme_to_bit: dict[str, int] = {}
    theme_rating_counts: dict[tuple[str, int], int] = defaultdict(int)
    theme_totals: dict[str, int] = defaultdict(int)

    insert_puzzle_sql = (
        "INSERT OR REPLACE INTO `puzzles` "
        "(`id`, `fen`, `moves`, `rating`, `themes`, `gameUrl`, `isSolved`, `importId`, "
        "`ratingDeviation`, `popularity`, `nbPlays`, `openingTags`, `themeMaskLo`, `themeMaskHi`) "
        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
    )

    imported = 0
    rejected = 0
    batch: list[tuple] = []

    text_stream, proc = open_csv_stream(input_path)
    try:
        header = ""
        for raw_line in text_stream:
            if raw_line.strip():
                header = raw_line
                break
        if not header:
            raise ValueError("Input CSV is empty.")
        verify_header(header)

        cur.execute("BEGIN")
        for line in text_stream:
            if not line.strip():
                continue
            parsed = parse_line(line, built_at_ms, theme_to_bit)
            if parsed is None:
                rejected += 1
                continue
            row, unique_themes, rating = parsed
            batch.append(row)
            for theme in unique_themes:
                theme_rating_counts[(theme, rating)] += 1
                theme_totals[theme] += 1
            imported += 1

            if len(batch) >= BATCH_SIZE:
                cur.executemany(insert_puzzle_sql, batch)
                batch.clear()
                if imported % 500_000 == 0:
                    print(f"Inserted {imported:,} puzzles ({time.monotonic() - t0:.1f}s)...", flush=True)

            if max_rows is not None and imported >= max_rows:
                break

        if batch:
            cur.executemany(insert_puzzle_sql, batch)
            batch.clear()
        cur.execute("COMMIT")
    finally:
        text_stream.close()
        if proc is not None:
            if max_rows is not None:
                proc.terminate()
                proc.wait()
            else:
                stderr = proc.stderr.read().decode("utf-8", errors="replace") if proc.stderr else ""
                rc = proc.wait()
                if rc != 0:
                    raise RuntimeError(f"zstd decompression failed (exit {rc}): {stderr}")

    total_seen = imported + rejected
    if imported == 0:
        raise RuntimeError("No valid puzzles were imported.")
    if rejected * 100 > total_seen * MAX_REJECTED_PERCENT:
        raise RuntimeError(f"Too many unreadable rows: {rejected:,} of {total_seen:,}")

    print(
        f"Inserted {imported:,} puzzles ({rejected:,} rejected, {len(theme_to_bit)} themes) "
        f"in {time.monotonic() - t0:.1f}s.",
        flush=True,
    )

    rare_bits: list[int] = []
    cur.execute("BEGIN")
    dict_rows = []
    for theme, bit in sorted(theme_to_bit.items(), key=lambda kv: kv[1]):
        is_rare = 1 if theme_totals.get(theme, 0) < RARE_THEME_THRESHOLD else 0
        if is_rare:
            rare_bits.append(bit)
        dict_rows.append((bit, theme, is_rare))
    cur.executemany(
        "INSERT INTO `theme_dict` (`bitIndex`, `theme`, `isRare`) VALUES (?, ?, ?)",
        dict_rows,
    )

    # Populate compact rare_puzzle_themes in one scan of puzzles filtered by rare bitmask.
    if rare_bits:
        rare_lo = 0
        rare_hi = 0
        for bit in rare_bits:
            if bit < LO_BITS:
                rare_lo |= 1 << bit
            else:
                rare_hi |= 1 << (bit - LO_BITS)
        rare_rows: list[tuple[int, int]] = []
        scan_cur = conn.cursor()
        scan_cur.execute(
            "SELECT rowid, themeMaskLo, themeMaskHi FROM `puzzles` "
            "WHERE (`themeMaskLo` & ?) != 0 OR (`themeMaskHi` & ?) != 0",
            (rare_lo, rare_hi),
        )
        for rowid, m_lo, m_hi in scan_cur:
            matched_lo = m_lo & rare_lo
            matched_hi = m_hi & rare_hi
            for bit in rare_bits:
                if bit < LO_BITS:
                    if matched_lo & (1 << bit):
                        rare_rows.append((bit, rowid))
                else:
                    if matched_hi & (1 << (bit - LO_BITS)):
                        rare_rows.append((bit, rowid))
        scan_cur.close()
        rare_rows.sort()
        cur.executemany(
            "INSERT INTO `rare_puzzle_themes` (`themeId`, `puzzleRowId`) VALUES (?, ?)",
            rare_rows,
        )
        print(
            f"Indexed {len(rare_rows):,} rare-theme rows across {len(rare_bits)} rare themes "
            f"({time.monotonic() - t0:.1f}s).",
            flush=True,
        )

    cur.executemany(
        "INSERT INTO `theme_rating_counts` (`theme`, `rating`, `unsolved`) VALUES (?, ?, ?)",
        ((theme, rating, count) for (theme, rating), count in theme_rating_counts.items()),
    )
    cur.executemany(
        "INSERT OR REPLACE INTO `catalog_meta` (`key`, `value`) VALUES (?, ?)",
        [("catalog_generation", 1), ("theme_counts_for", 1)],
    )
    cur.execute("COMMIT")

    print(f"Building {len(deferred_index_sql)} secondary indexes...", flush=True)
    for idx_sql in deferred_index_sql:
        cur.execute(idx_sql)
    cur.execute("ANALYZE")

    # Verify schema integrity and switch back to DELETE journal mode (never ship WAL files).
    cur.execute("PRAGMA locking_mode = NORMAL")
    cur.execute("PRAGMA journal_mode = DELETE")
    quick_check = cur.execute("PRAGMA quick_check").fetchone()[0]
    if quick_check != "ok":
        raise RuntimeError(f"SQLite PRAGMA quick_check failed: {quick_check}")
    actual_version = cur.execute("PRAGMA user_version").fetchone()[0]
    actual_hash = cur.execute("SELECT identity_hash FROM room_master_table WHERE id = 42").fetchone()[0]
    if actual_version != version or actual_hash != identity_hash:
        raise RuntimeError(
            f"Room metadata mismatch: version={actual_version} (expected {version}), "
            f"hash={actual_hash} (expected {identity_hash})"
        )
    conn.close()

    uncompressed_bytes = db_path.stat().st_size
    print(
        f"Built {db_path.name}: {uncompressed_bytes / (1024 * 1024):.1f} MB uncompressed "
        f"({time.monotonic() - t0:.1f}s). Compressing with zstd -{zstd_level}...",
        flush=True,
    )
    compress_zstd(db_path, zst_path, level=zstd_level)
    compressed_bytes = zst_path.stat().st_size
    digest = sha256_file(zst_path)

    manifest = {
        "schemaVersion": version,
        "identityHash": identity_hash,
        "assetName": asset_name,
        "sha256": digest,
        "compressedBytes": compressed_bytes,
        "uncompressedBytes": uncompressed_bytes,
        "puzzleCount": imported,
        "builtAtEpochMs": built_at_ms,
    }
    manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")

    if not keep_uncompressed:
        db_path.unlink()

    print(
        f"Done in {time.monotonic() - t0:.1f}s: {asset_name} "
        f"({compressed_bytes / (1024 * 1024):.1f} MB, sha256={digest[:12]}...)",
        flush=True,
    )
    return manifest


def run_smoke_test(schema_path: Path) -> None:
    sample_csv = (
        "PuzzleId,FEN,Moves,Rating,RatingDeviation,Popularity,NbPlays,Themes,GameUrl,OpeningTags\n"
        "00008,r6k/pp2r2p/4Rp1Q/3p4/8/1N1P2R1/PqP2bPP/7K b - - 0 24,"
        "f2g3 e6e7 b2b1 b3c1 b1c1 h6c1,1877,76,95,7211,"
        "crushing hangingPiece long middlegame,https://lichess.org/787zsVup/black#48,\n"
        "0000D,5rk1/1p3ppp/pq3b2/8/8/1P1Q1N2/P4PPP/3R2K1 w - - 2 27,"
        "d3d6 f8d8 d6d8 f6d8,1501,74,96,29420,"
        "advantage endgame short,https://lichess.org/F8M8OS71#53,\n"
        "0008Q,8/4R3/1p2P3/p4r2/P6p/1P3Pk1/4K3/8 w - - 1 64,"
        "e7f7 f5e5 e2f1 e5e6,1320,76,91,580,"
        "advantage rookEndgame fork short,https://lichess.org/abc#127,\n"
    )
    with tempfile.TemporaryDirectory() as tmp:
        tmp_dir = Path(tmp)
        csv_path = tmp_dir / "sample.csv"
        csv_path.write_text(sample_csv, encoding="utf-8")
        out_dir = tmp_dir / "out"
        manifest = build_database(
            schema_path=schema_path,
            input_path=csv_path,
            output_dir=out_dir,
            zstd_level=3,
            keep_uncompressed=True,
            asset_name="pocket_tactics_v7-smoke.db.zst",
        )
        assert manifest["puzzleCount"] == 3, manifest
        assert manifest["assetName"] == "pocket_tactics_v7-smoke.db.zst", manifest
        assert (out_dir / manifest["assetName"]).is_file()
        db_path = out_dir / f"pocket_tactics_v{manifest['schemaVersion']}.db"
        conn = sqlite3.connect(str(db_path))
        try:
            assert conn.execute("SELECT COUNT(*) FROM puzzles").fetchone()[0] == 3
            assert conn.execute("SELECT gameUrl FROM puzzles WHERE id = '00008'").fetchone()[0] == "787zsVup/black#48"
            assert conn.execute("SELECT COUNT(*) FROM theme_dict").fetchone()[0] == 9
            assert conn.execute("SELECT COUNT(*) FROM rare_puzzle_themes").fetchone()[0] == 11
            assert conn.execute("SELECT SUM(unsolved) FROM theme_rating_counts WHERE theme = 'advantage'").fetchone()[0] == 2
        finally:
            conn.close()
    print("Smoke test passed.", flush=True)


def main() -> int:
    parser = argparse.ArgumentParser(description="Build prebuilt Pocket Tactics SQLite catalog.")
    parser.add_argument(
        "--schema",
        type=Path,
        default=Path("app/schemas/rocks.urzahil.pockettactics.data.AppDatabase/7.json"),
        help="Path to the exported Room schema JSON for AppDatabase.",
    )
    parser.add_argument(
        "--input",
        type=Path,
        help="Path to lichess_db_puzzle.csv.zst (or uncompressed .csv).",
    )
    parser.add_argument(
        "--output-dir",
        type=Path,
        default=Path("dist"),
        help="Directory to write pocket_tactics_vN.db.zst and catalog_vN.json.",
    )
    parser.add_argument(
        "--max-rows",
        type=int,
        default=None,
        help="Optional cap on imported rows (for testing).",
    )
    parser.add_argument(
        "--zstd-level",
        type=int,
        default=15,
        help="Zstd compression level (keep <= 15 for phone-safe decompression window).",
    )
    parser.add_argument(
        "--asset-name",
        default=None,
        help="File name of the compressed catalog (default pocket_tactics_vN.db.zst); "
        "recorded in the manifest so the app downloads exactly this file.",
    )
    parser.add_argument(
        "--keep-uncompressed",
        action="store_true",
        help="Keep the uncompressed .db file alongside the .db.zst archive.",
    )
    parser.add_argument(
        "--smoke-test",
        action="store_true",
        help="Run a built-in verification test on sample rows and exit.",
    )
    args = parser.parse_args()

    if not args.schema.exists():
        print(
            f"ERROR: Room schema file {args.schema} does not exist.\n"
            "Run `./gradlew testDebugUnitTest` (or `kspDebugKotlin`) once on JDK 21 to export it and check it in.",
            file=sys.stderr,
        )
        return 1

    if args.smoke_test:
        run_smoke_test(args.schema)
        return 0

    if args.input is None:
        parser.error("--input is required unless --smoke-test is passed.")

    build_database(
        schema_path=args.schema,
        input_path=args.input,
        output_dir=args.output_dir,
        max_rows=args.max_rows,
        zstd_level=args.zstd_level,
        keep_uncompressed=args.keep_uncompressed,
        asset_name=args.asset_name,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
