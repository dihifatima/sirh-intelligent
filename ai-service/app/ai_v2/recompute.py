"""Read stored profile JSON or NDJSON and write versioned derived values."""

import argparse
import json
import sys
from datetime import date

from .ingestion import stored_profile
from .rules import derive


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--as-of", type=date.fromisoformat, default=date.today())
    args = parser.parse_args()
    for line in sys.stdin:
        if not line.strip():
            continue
        row = json.loads(line)
        wrapped = "profile" in row
        result = derive(stored_profile(row["profile"] if wrapped else row), args.as_of)
        output = {"candidate_id": row["candidate_id"], "derived": result} if wrapped else result
        print(json.dumps(output, ensure_ascii=False))


if __name__ == "__main__":
    main()
