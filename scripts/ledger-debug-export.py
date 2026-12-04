"""Convert a local copy of a debuggable YanLedger v1 database to a ledger archive."""

import argparse
import json
import os
import sqlite3
from contextlib import closing
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("database", type=Path)
    parser.add_argument("archive", type=Path)
    args = parser.parse_args()

    with closing(sqlite3.connect(args.database.resolve().as_uri() + "?mode=ro", uri=True)) as db:
        rows = db.execute("SELECT id, payload FROM records ORDER BY id LIMIT 15001").fetchall()
    if len(rows) > 15_000:
        parser.error("The archive limit is 15000 records.")

    records = []
    for identifier, payload in rows:
        record = json.loads(payload)
        if record["id"] != identifier or record["kind"] not in {"account", "entry"}:
            parser.error("The database has an unexpected record.")
        records.append(record)
    result = json.dumps({"schemaVersion": 1, "records": records}, ensure_ascii=False, separators=(",", ":")).encode()
    if len(result) > 4 * 1024 * 1024:
        parser.error("The archive limit is 4 MiB.")

    descriptor = os.open(args.archive, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "wb") as archive:
        archive.write(result)
    print(f"Exported {len(records)} ledger records.")


if __name__ == "__main__":
    main()
