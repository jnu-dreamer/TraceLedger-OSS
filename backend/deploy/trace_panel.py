"""Windows 一键入口。只复用本程序创建并核对过的本机回环隧道。"""
import argparse
import hashlib
import http.client
import ipaddress
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time

import psutil

HERE = Path(__file__).resolve().parent
STATE = HERE / ".panel-process.json"
SSH = str(Path(os.environ.get("SystemRoot", "C:/Windows")) / "System32/OpenSSH/ssh.exe")
FLAGS = getattr(subprocess, "CREATE_NO_WINDOW", 0)
PORT = 18660


def ssh_options(key):
    return [SSH, "-F", "NUL", "-T", "-o", "BatchMode=yes", "-o", "IdentitiesOnly=yes",
            "-o", "StrictHostKeyChecking=yes", "-o", "UpdateHostKeys=no", "-o", "ForwardAgent=no",
            "-o", "ConnectTimeout=10", "-o", "ConnectionAttempts=1", "-i", key]


def build_public_url(host, ticket):
    label = r"[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?"
    if (len(host) > 253 or not re.fullmatch(rf"(?:{label}\.)+[a-z]{{2,63}}", host)
            or not re.fullmatch(r"[A-Za-z0-9_-]{43}", ticket)):
        raise ValueError("域名或登录票格式错误")
    return "https://" + host + "/#ticket=" + ticket


def get_ticket(address, key, *, public=False):
    remote = ("cd /opt/traceledger/current && "
              "runuser -u traceledger -- .venv/bin/python -B manage.py ")
    remote += "web-ticket" if public else "ticket"
    result = subprocess.run(ssh_options(key) + ["root@" + str(ipaddress.IPv4Address(address)), remote],
                            capture_output=True, timeout=18, creationflags=FLAGS)
    ticket = result.stdout.strip().decode("ascii")
    if result.returncode or not re.fullmatch(r"[A-Za-z0-9_-]{43}", ticket):
        raise RuntimeError("未取得一次性登录票，请重试。")
    return ticket


def tunnel_args(address, key):
    ip = ipaddress.IPv4Address(address)
    return ssh_options(key) + ["-o", "ExitOnForwardFailure=yes", "-o", "ServerAliveInterval=25",
                               "-o", "ServerAliveCountMax=3", "-N", "-L",
                               "127.0.0.1:18660:127.0.0.1:18741", "root@" + str(ip)]


def same_process(start, actual, recorded, expected):
    return start == recorded and actual == expected


def existing(cmd):
    if not STATE.exists():
        return None
    saved = json.loads(STATE.read_text(encoding="utf-8"))
    try:
        process = psutil.Process(saved["pid"])
        if same_process(process.create_time(), process.cmdline(), saved["start"], cmd):
            return process
    except (psutil.NoSuchProcess, psutil.AccessDenied):
        pass
    return None


def owns_port(process):
    return any(item.status == psutil.CONN_LISTEN and tuple(item.laddr) == ("127.0.0.1", PORT)
               for item in process.net_connections(kind="tcp"))


def is_panel(html):
    return ('<title>智溯记账 · 控制台</title>'.encode() in html and
            b'id="app"' in html and b'src="/assets/index-' in html)


def reachable(process):
    if not process.is_running() or not owns_port(process):
        return False
    conn = http.client.HTTPConnection("127.0.0.1", PORT, timeout=4)
    try:
        conn.request("GET", "/")
        response = conn.getresponse()
        return response.status == 200 and is_panel(response.read(8192))
    except (OSError, http.client.HTTPException):
        return False
    finally:
        conn.close()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=["open", "connect", "stop", "user", "public", "web-code"], default="open", nargs="?")
    action = parser.parse_args().action
    profile = (HERE / "server.json").read_bytes()
    config = json.loads((HERE / "panel-config.json").read_text(encoding="utf-8-sig"))
    if hashlib.sha256(profile).hexdigest() != config["profile_hash"]:
        raise RuntimeError("连接文件已变化，请先核对服务器再更新启动配置。")
    address = json.loads(profile)["address"]
    key = str(Path.home() / ".ssh" / config["key_name"])
    if action in ("public", "web-code"):
        ticket = get_ticket(address, key, public=True)
        url = build_public_url(json.loads(profile)["host"], ticket)
        if action == "public":
            os.startfile(url)
        else:
            print("仅限本人在", url.split("#")[0], "的管理员页面使用。两分钟内有效，请勿转发。")
            print(ticket)
            input("按回车关闭窗口。")
        return
    cmd = tunnel_args(address, key)
    process = existing(cmd)
    if action == "stop":
        if process and process.is_running():
            process.terminate()
            process.wait(timeout=5)
        print("专用隧道已关闭。")
        return
    if not process:
        proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL,
                                stderr=subprocess.DEVNULL, creationflags=FLAGS)
        process = psutil.Process(proc.pid)
        STATE.write_text(json.dumps({"pid": proc.pid, "start": process.create_time()}), encoding="utf-8")
        try:
            for _ in range(48):
                if proc.poll() is not None:
                    raise RuntimeError("SSH 连接失败。请检查网络、已登记的主机密钥和本机端口占用。")
                if reachable(process):
                    break
                time.sleep(0.25)
            else:
                raise RuntimeError("控制台连接超时。")
        except BaseException:
            if proc.poll() is None:
                proc.terminate()
            raise
    if not reachable(process):
        raise RuntimeError("隧道暂时不可用，请关闭专用隧道后重新启动。")
    url = f"http://127.0.0.1:{PORT}/"
    if action == "connect":
        print("SSH tunnel ready on loopback.")
        return
    if action == "open":
        ticket = get_ticket(address, key)
        if not reachable(process):
            raise RuntimeError("隧道暂时不可用，请重试。")
        url += "#ticket=" + ticket
    os.startfile(url)


if __name__ == "__main__":
    try:
        main()
    except RuntimeError as exc:
        print(exc)
        sys.exit(1)
    except Exception as exc:
        print("无法启动控制台，请核对本机配置、SSH 与服务状态。", type(exc).__name__)
        sys.exit(1)
