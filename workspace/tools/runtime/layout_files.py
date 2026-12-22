"""Shared file preparation for packaging and checking a local layout."""
import hashlib
import os
from pathlib import Path
import socket
import subprocess


REPO = Path(__file__).resolve().parents[2]
TEMP = Path(os.environ["LOCALAPPDATA"]) / "Temp" / "opencode"
JAVA = Path(r"C:\Program Files\Java\jdk-25.0.2\bin")
INPUT = TEMP / "aisector-layout-20261119"
SERVER_HASHES = {
    "paper": "c86baf83b1fb0eb0d572f39484c242210896c6adf9cc9342d5c16c4de70c9bdc",
    "velocity": "0844bcabdcdb4f5b875906fd4c3365bc1bb76918e42bc595ed88ad195258dd75",
}


def command(args):
    return subprocess.run(list(map(str, args)), check=True, capture_output=True, text=True)


def listening(port):
    with socket.socket() as connection:
        connection.settimeout(1)
        return connection.connect_ex(("127.0.0.1", port)) == 0


def digest_tree(path):
    results = {}
    for file in path.rglob("*"):
        if file.is_file() and file.name != "session.lock":
            with file.open("rb") as stream:
                results[file.relative_to(path).as_posix()] = hashlib.file_digest(stream, "sha256").hexdigest()
    return results


def world_files(path, port, seed, extra=""):
    path.mkdir()
    (path / "eula.txt").write_text("eula=true\n")
    (path / "server.properties").write_text(f"""server-ip=127.0.0.1
server-port={port}
online-mode=false
enforce-secure-profile=false
level-name=world
level-seed={seed}
view-distance=3
simulation-distance=3
spawn-protection=0
white-list=true
network-compression-threshold=256
{extra}""", encoding="ascii")
