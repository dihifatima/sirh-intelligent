"""Pseudonymise recruiter feedback from a restricted JSON-lines export."""

import hashlib
import hmac
import json
import os
import sys


def pseudonym(secret: bytes, namespace: str, value: object) -> str:
    return hmac.new(secret, f"{namespace}:{value}".encode(), hashlib.sha256).hexdigest()


def main():
    secret = os.environ.get("AI_FEEDBACK_EXPORT_SECRET", "").encode()
    if len(secret) < 32:
        raise SystemExit("Provide an export secret of at least 32 bytes")
    for line in sys.stdin:
        row = json.loads(line)
        if row["action"] not in {"SHORTLIST", "REJECT"}:
            raise SystemExit("Invalid action")
        reason = row.get("reason_code")
        if reason not in {None, "REQUIREMENTS", "RELEVANCE", "AVAILABILITY"}:
            raise SystemExit("Invalid reason code")
        if (row["action"] == "REJECT") != (reason is not None):
            raise SystemExit("Inconsistent action and reason code")
        print(json.dumps({
            "search": pseudonym(secret, "search", row["search_id"]),
            "candidate": pseudonym(secret, "candidate", row["candidate_id"]),
            "action": row["action"],
            "reason_code": reason,
        }))


if __name__ == "__main__":
    main()
