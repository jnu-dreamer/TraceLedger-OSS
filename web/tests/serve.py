"""仅用于本地 Playwright 的隔离实例，使用空临时库。"""
import os
import sys
import tempfile
from pathlib import Path
import uvicorn

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "backend"))
from ledger import create_app, issue_invite
import panel

with tempfile.TemporaryDirectory() as folder:
    os.environ.pop("TL_AI_KEY", None)
    os.environ["TL_WEB_HOST"] = "ledger.example.org"
    panel.LOCAL = "127.0.0.1:18661"
    path = Path(folder) / "test.db"
    app = create_app(path)
    print(panel.issue_ticket(path), issue_invite(path, 300), flush=True)
    uvicorn.run(app, host="127.0.0.1", port=18661, access_log=False, log_level="error")
