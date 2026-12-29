"""在 VPS 本机以服务账户运行，一次性邀请码仅输出一次。"""
import argparse
import os
from pathlib import Path

from ledger import issue_invite


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("invite", "ticket", "web-ticket"))
    parser.add_argument("--days", type=int, choices=range(1, 31), default=7)
    args = parser.parse_args()
    path = Path(os.getenv("TL_DB", "/var/lib/traceledger/ledger.db"))
    if args.action in ("ticket", "web-ticket"):
        from panel import issue_ticket
        print(issue_ticket(path, public=args.action == "web-ticket"))
    else:
        print(issue_invite(path, args.days * 86400))


if __name__ == "__main__":
    main()
