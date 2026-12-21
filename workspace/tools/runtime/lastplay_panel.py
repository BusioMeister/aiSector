"""Loopback-only launcher and control panel for the isolated LastPlay test instance."""
import hashlib
import hmac
import json
import os
from pathlib import Path
import secrets
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import urllib.request
import webbrowser
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


ROOT = Path(__file__).resolve().parents[2]
NO_REDIS = os.environ.get("LASTPLAY_NO_REDIS") == "1"
MONGO_TEST = NO_REDIS or os.environ.get("LASTPLAY_TEST_MONGO") == "1"
RUN = ROOT / ("run/lastplay-no-redis" if NO_REDIS else "run/lastplay-mongo-test" if MONGO_TEST else "run/lastplay-offline")
INPUT = ROOT / "run/lastplay-offline/inputs"
SECTORS = {"Spawn": 25578, "GameWest": 25576, "GameEast": 25577}
HOST = "127.0.0.1"
PORT = 8787
JOIN, TLS, REDIS, MONGO = 25575, 25675, 6381, 27027
ORIGIN = f"http://{HOST}:{PORT}"
MONGO_URI = f"mongodb://{HOST}:{MONGO}"
DATABASE = "lastplay_offline_panel"
FLAGS = getattr(subprocess, "CREATE_NO_WINDOW", 0)
WSL = ["wsl.exe", "-d", "Ubuntu", "--exec"]
PROGRAM_FILES = Path(os.environ.get("ProgramFiles", r"C:\Program Files"))
SPAWN = json.dumps(dict(sector="Spawn", x=2050.5, y=126, z=2050.5, yaw=180, pitch=0))
BUILD = (
    "https://fill-data.papermc.io/v1/objects/{sha}/paper-26.3-256.jar",
    "c86baf83b1fb0eb0d572f39484c242210896c6adf9cc9342d5c16c4de70c9bdc",
)
EVENTS = {
    "spigot": "060087c58ec268eae7dd0eb1f17ac3bea1eaadda1693414141ff64e506091bd7",
    "velocity": "0772f64b51aaf79132c76bb1503707ea0d35433713d5312e67401eaa599d271b",
}


def command(args, *, cwd=ROOT, env=None, timeout=60, log=None):
    kwargs = {"stdout": log, "stderr": subprocess.STDOUT} if log else {"capture_output": True}
    result = subprocess.run(list(map(str, args)), cwd=cwd, env=env, text=True, timeout=timeout,
                            creationflags=FLAGS, **kwargs)
    if result.returncode:
        detail = (result.stderr or result.stdout or "").strip().splitlines() if not log else []
        raise RuntimeError(detail[-1] if detail else f"Polecenie nie powiodło się: {Path(args[0]).name}")
    return result.stdout.strip() if not log else ""


def port_open(port):
    try:
        with socket.create_connection((HOST, port), timeout=.4):
            return True
    except OSError:
        return False


def put_once(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    if not path.exists():
        path.write_text(text, encoding="utf-8")


def download(path, url, sha):
    def digest(file):
        with file.open("rb") as stream:
            return hashlib.file_digest(stream, "sha256").hexdigest()

    if not path.exists():
        pending = path.with_suffix(".download")
        request = urllib.request.Request(url, headers={"User-Agent": "LastPlay-Offline/1.0 (https://github.com/BusioMeister/aiSector)"})
        with urllib.request.urlopen(request, timeout=60) as source, pending.open("wb") as target:
            shutil.copyfileobj(source, target)
        if digest(pending) != sha:
            raise RuntimeError(f"Błędna suma kontrolna: {path.name}")
        pending.replace(path)
    if digest(path) != sha:
        raise RuntimeError(f"Błędna suma kontrolna: {path.name}")


class LastPlay:
    def __init__(self):
        self.lock = threading.Lock()
        self.processes = {}
        self.redis_env = None
        self.redis_owned = False
        self.prepared = False
        self.busy = False
        self.message = "Kopia offline jest zatrzymana."

    def running(self, role):
        process = self.processes.get(role)
        return process is not None and process.poll() is None

    def start(self, role, directory, args):
        previous = self.processes.get(role)
        if previous is not None and previous.stdin is not None:
            previous.stdin.close()
        path = RUN / f"{role}.log"
        if path.exists():
            path.replace(RUN / f"{role}.previous.log")
        with path.open("wb") as output:
            self.processes[role] = subprocess.Popen(
                list(map(str, args)), cwd=directory, stdin=subprocess.PIPE, stdout=output,
                stderr=subprocess.STDOUT, text=True, creationflags=FLAGS)

    def send(self, role, line):
        child = self.processes[role]
        child.stdin.write(line + "\n")
        child.stdin.flush()

    def log(self, role):
        return (RUN / f"{role}.log").read_text(encoding="utf-8", errors="replace")

    def wait(self, test, roles, label, timeout=120):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            if any(not self.running(role) for role in roles):
                raise RuntimeError(f"Proces zakończył się podczas: {label}. Sprawdź logi.")
            if test():
                return
            time.sleep(.5)
        raise RuntimeError(f"Przekroczono czas: {label}. Sprawdź logi.")

    def prepare(self):
        if self.prepared:
            return
        ports = (*SECTORS.values(), JOIN, TLS, MONGO) if NO_REDIS else (*SECTORS.values(), JOIN, TLS, MONGO, REDIS)
        if any(port_open(port) for port in ports):
            raise RuntimeError("Port kopii offline jest zajęty. Nie podłączono działających usług.")
        if not NO_REDIS and command([*WSL, "ss", "-H", "-ltn", f"sport = :{REDIS}"]):
            raise RuntimeError("Port Redis kopii offline jest zajęty w WSL.")
        installed_jdk = next(iter(sorted((PROGRAM_FILES / "Java").glob("jdk-25*"), reverse=True)), None)
        java_home = os.environ.get("LASTPLAY_JAVA_HOME") or installed_jdk or os.environ.get("JAVA_HOME")
        if java_home is None:
            raise RuntimeError("Ustaw LASTPLAY_JAVA_HOME na katalog JDK 25.")
        self.java = Path(java_home) / "bin/java.exe"
        self.mongo = Path(os.environ.get("LASTPLAY_MONGOD") or next(
            iter(sorted((PROGRAM_FILES / "MongoDB/Server").glob("*/bin/mongod.exe"), reverse=True)), "mongod.exe"))
        self.openssl = PROGRAM_FILES / "Git/usr/bin/openssl.exe"
        env = dict(os.environ, JAVA_HOME=str(java_home), PATH=str(self.java.parent) + os.pathsep + os.environ["PATH"])
        INPUT.mkdir(parents=True, exist_ok=True)
        RUN.mkdir(parents=True, exist_ok=True)
        self.message = "Budowanie pluginów i przygotowywanie plików. Pierwsze uruchomienie może potrwać kilka minut."
        with (RUN / "build.log").open("w", encoding="utf-8") as log:
            command(["cmd.exe", "/d", "/c", "mvnw.cmd", "-B", "-ntp", "-DskipTests", "package"],
                    env=env, timeout=600, log=log)
            provided_fork = os.environ.get("LASTPLAY_INSTANT_BUILD")
            fork = Path(provided_fork) if provided_fork else INPUT / "instant"
            if not all(path.is_file() for path in self.instant_jars(fork)):
                if provided_fork or fork.exists():
                    raise RuntimeError(f"Niekompletny build InstantTransfer: {fork}")
                maven = shutil.which("mvn.cmd") or next(iter(Path.home().glob(".m2/wrapper/dists/*/**/bin/mvn.cmd")), None)
                if maven is None:
                    raise RuntimeError("Nie znaleziono Maven po zbudowaniu pluginów.")
                with tempfile.TemporaryDirectory(prefix="instant-build-", dir=INPUT, ignore_cleanup_errors=True) as temp:
                    staging = Path(temp) / "sources"
                    distribution = Path(temp) / "jars"
                    command(["powershell.exe", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File",
                             ROOT / "VelocityPlugin/velocity-fork/build-instant.ps1",
                             "-OutputDirectory", staging, "-MavenCommand", maven], env=env, timeout=1200, log=log)
                    for source, target in zip(self.instant_jars(staging), self.instant_jars(distribution)):
                        target.parent.mkdir(parents=True, exist_ok=True)
                        shutil.copyfile(source, target)
                    distribution.rename(fork)
        self.proxy_jar, instant, agent = self.instant_jars(fork)
        self.paper = INPUT / "paper.jar"
        download(self.paper, BUILD[0].format(sha=BUILD[1]), BUILD[1])
        for role, sha in EVENTS.items():
            name = f"packetevents-{role}-2.14.0.jar"
            download(INPUT / name, f"https://github.com/retrooper/packetevents/releases/download/v2.14.0/{name}", sha)
        put_once(RUN / "Proxy/forwarding.secret", secrets.token_hex(32))
        forwarding = (RUN / "Proxy/forwarding.secret").read_text().strip()
        password = ""
        if not NO_REDIS:
            put_once(RUN / "redis.secret", secrets.token_hex(32))
            password = (RUN / "redis.secret").read_text().strip()
            self.redis_env = dict(os.environ, REDISCLI_AUTH=password,
                                  WSLENV=":".join(filter(None, (os.environ.get("WSLENV"), "REDISCLI_AUTH/u"))))
            (RUN / "redis").mkdir(exist_ok=True)
            self.redis_dir = command([*WSL, "wslpath", "-a", (RUN / "redis").as_posix()])
        for secret in ((forwarding,) if NO_REDIS else (forwarding, password)):
            if len(secret) != 64 or any(c not in "0123456789abcdef" for c in secret):
                raise RuntimeError("Nieprawidłowy plik sekretu kopii offline.")
        self.configure(forwarding, password, instant, agent)
        self.prepared = True

    @staticmethod
    def instant_jars(fork):
        return (fork / "Velocity/proxy/build/libs/velocity-proxy-4.3.1-all.jar",
                fork / "InstantTransfer/proxy-plugin/target/InstantTransfer-0.1.0.jar",
                fork / "InstantTransfer/backend-agent/spigot/target/original-instanttransfer-agent-0.1.0.jar")

    def configure(self, forwarding, password, instant, agent):
        certs = RUN / "certs"
        certs.mkdir(exist_ok=True)
        if not (certs / "ca.pem").exists():
            command([self.openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "3650",
                     "-subj", "/CN=LastPlay-Offline-CA", "-addext", "basicConstraints=critical,CA:TRUE",
                     "-keyout", "ca-key.pem", "-out", "ca.pem"], cwd=certs)
        for role in (*SECTORS, "Proxy"):
            directory = RUN / role
            proxy = role == "Proxy"
            config = directory / "plugins" / ("velocitysector" if proxy else "aiSECTOR")
            tls = config / "tls"
            tls.mkdir(parents=True, exist_ok=True)
            if not (certs / f"{role}.pem").exists():
                command([self.openssl, "req", "-new", "-newkey", "rsa:2048", "-nodes", "-subj", f"/CN={role}",
                         "-keyout", f"{role}-key.pem", "-out", f"{role}.csr"], cwd=certs)
                put_once(certs / f"{role}.ext", "extendedKeyUsage=" +
                         ("serverAuth\nsubjectAltName=IP:127.0.0.1\n" if proxy else "clientAuth\n"))
                command([self.openssl, "x509", "-req", "-in", f"{role}.csr", "-CA", "ca.pem", "-CAkey", "ca-key.pem",
                         "-CAcreateserial", "-days", "3650", "-extfile", f"{role}.ext", "-out", f"{role}.pem"], cwd=certs)
            for name in ("ca.pem", f"{role}.pem", f"{role}-key.pem", *(f"{s}.pem" for s in SECTORS if proxy)):
                shutil.copyfile(certs / name, tls / name)
            options = (f"mode=netty\nhost={HOST}\nport={TLS}\ncertificate=tls/{role}.pem\n"
                       f"private-key=tls/{role}-key.pem\ntrusted-ca=tls/ca.pem\n")
            if proxy:
                options += "".join(f"sector.{s}=tls/{s}.pem\n" for s in SECTORS)
                config_data = ('config-version = "2.9"\nbind = "127.0.0.1:25575"\nonline-mode = false\n'
                               'force-key-authentication = false\nplayer-info-forwarding-mode = "modern"\n'
                               'forwarding-secret-file = "forwarding.secret"\n[servers]\n'
                               + "".join(f'{s} = "{HOST}:{p}"\n' for s, p in SECTORS.items())
                               + 'try = ["Spawn"]\n[forced-hosts]\n"127.0.0.1" = ["Spawn"]\n')
                self.fixed_config(directory / "velocity.toml", config_data)
                shutil.copyfile(ROOT / "VelocityPlugin/target/aiSector-Velocity-2.0.0-SNAPSHOT.jar",
                                directory / "plugins/VelocityPlugin.jar")
                shutil.copyfile(instant, directory / "plugins/InstantTransfer.jar")
                events = INPUT / "packetevents-velocity-2.14.0.jar"
            else:
                self.configure_backend(role, directory, config, forwarding, password, agent)
                events = INPUT / "packetevents-spigot-2.14.0.jar"
            self.fixed_config(config / "sector-netty.properties", options)
            shutil.copyfile(events, directory / "plugins" / events.name)

    @staticmethod
    def fixed_config(path, data):
        put_once(path, data)
        if path.read_text(encoding="utf-8") != data:
            raise RuntimeError(f"Zmieniono konfigurację zarządzaną przez panel: {path.relative_to(RUN)}")

    def configure_backend(self, role, directory, config, forwarding, password, agent):
        redis_cfg = ("redis:\n  enabled: false\n" if NO_REDIS
                     else f'redis:\n  host: "{HOST}"\n  port: {REDIS}\n  password: "{password}"\n')
        cfg = (f'this-sector-name: "{role}"\n{redis_cfg}'
               f'mongodb:\n  uri: "{MONGO_URI}"\n  database: "{DATABASE}"\nglobal-spawn:\n  storage: mongo\n'
               f"  bootstrap-json: '{SPAWN}'\nprivate-messages:\n  storage: mongo\nmoderation:\n  storage: mongo\n")
        if MONGO_TEST:
            cfg += "backups:\n  pending-storage: mongo\nsector-transfers:\n  mongo-seams: true\nguilds:\n  lock-storage: mongo\n"
        put_once(config / "config.yml", cfg)
        # Paper saves and reformats these files. Read only the managed endpoint settings on subsequent launches.
        self.require_lines(config / "config.yml", [
            f'this-sector-name: "{role}"', *redis_cfg.splitlines(), f'  uri: "{MONGO_URI}"', f'  database: "{DATABASE}"'])
        if MONGO_TEST:
            self.require_lines(config / "config.yml", ["  pending-storage: mongo", "  mongo-seams: true", "  lock-storage: mongo"])
        put_once(config / "sectors.yml", (ROOT / "aiSector/src/main/resources/sectors-locked-spawn.yml").read_text())
        put_once(directory / "config/paper-global.yml", 'proxies:\n  velocity:\n    enabled: true\n    online-mode: false\n'
                 f'    secret: "{forwarding}"\n')
        properties = (f"server-ip={HOST}\nserver-port={SECTORS[role]}\nonline-mode=false\nenforce-secure-profile=false\n"
                      "spawn-protection=0\nlevel-name=world\nlevel-type=minecraft:flat\nlevel-seed=42\n"
                      "generator-settings={\"layers\":[{\"block\":\"minecraft:bedrock\",\"height\":1},"
                      "{\"block\":\"minecraft:stone\",\"height\":20}],\"biome\":\"minecraft:plains\"}\n"
                      "view-distance=5\nsimulation-distance=4\n")
        put_once(directory / "server.properties", properties)
        self.require_lines(directory / "server.properties", properties.splitlines()[:4])
        put_once(directory / "eula.txt", "eula=true\n")
        shutil.copyfile(ROOT / "aiSector/target/aiSector-2.0.0-SNAPSHOT.jar", directory / "plugins/aiSector.jar")
        shutil.copyfile(agent, directory / "plugins/InstantTransferAgent.jar")

    @staticmethod
    def require_lines(path, required):
        actual = path.read_text(encoding="utf-8").replace("'", '"').splitlines()
        if not all(line in actual or line.replace('"', "") in actual for line in required):
            raise RuntimeError(f"Niezgodna konfiguracja kopii offline: {path.relative_to(RUN)}")

    def redis(self, *args):
        return command([*WSL, "redis-cli", "-h", HOST, "-p", str(REDIS), *args], env=self.redis_env)

    def dependencies(self):
        if not NO_REDIS and not self.redis_owned:
            if port_open(REDIS) or command([*WSL, "ss", "-H", "-ltn", f"sport = :{REDIS}"]):
                raise RuntimeError("Port Redis kopii offline jest zajęty.")
            (RUN / "redis").mkdir(exist_ok=True)
            password = (RUN / "redis.secret").read_text().strip()
            self.fixed_config(RUN / "redis/redis.conf", f"bind {HOST}\nport {REDIS}\nprotected-mode yes\n"
                              f"requirepass {password}\nappendonly yes\n")
            command([*WSL, "redis-server", f"{self.redis_dir}/redis.conf", "--dir", self.redis_dir, "--daemonize", "yes"])
            self.redis_owned = True
        if not self.running("Mongo"):
            if port_open(MONGO):
                raise RuntimeError("Port MongoDB kopii offline jest zajęty.")
            (RUN / "mongo").mkdir(exist_ok=True)
            self.start("Mongo", RUN, [self.mongo, "--bind_ip", HOST, "--port", MONGO, "--dbpath", RUN / "mongo"])
        self.wait(lambda: port_open(MONGO) and (NO_REDIS or port_open(REDIS)), ["Mongo"], "baza kopii offline", 25)
        if not NO_REDIS and (self.redis("PING") != "PONG" or self.redis("SETNX", "aisector:global_spawn", SPAWN) not in {"0", "1"}):
            raise RuntimeError("Redis kopii offline nie przyjął konfiguracji.")

    def start_sectors(self, sectors):
        self.prepare()
        self.dependencies()
        for role in sectors:
            if self.running(role):
                continue
            if port_open(SECTORS[role]):
                raise RuntimeError(f"Port {role} jest zajęty.")
            self.start(role, RUN / role, [self.java, "-Xms256m", "-Xmx1050m", "-XX:ActiveProcessorCount=2",
                                         "-jar", self.paper, "--nogui"])
        active = [role for role in SECTORS if role in sectors or self.running(role)]
        self.wait(lambda: all("Done (" in self.log(role) and port_open(SECTORS[role]) for role in active),
                  active, "uruchomienie Paper", 240)
        for role in active:
            if "Error occurred while enabling" in self.log(role):
                raise RuntimeError(f"Plugin nie uruchomił się na {role}.")
            self.initialize_arena(role)
        if all(self.running(role) for role in SECTORS) and not self.running("Proxy"):
            self.start_proxy()

    def initialize_arena(self, role):
        marker = RUN / role / ".arena-initialized"
        if marker.exists():
            return
        for nick in ("BusioMeister_", "bifu_420"):
            self.send(role, f"op {nick}")
        if role == "Spawn":
            commands = ("forceload add 2044 2044 2058 2058", "fill 2044 125 2044 2058 125 2058 stone",
                        "setblock 2052 126 2050 sponge", "setblock 2052 127 2050 oak_button[face=floor]",
                        "setworldspawn 2050 126 2050 180 0")
            proof = "spawn point to 2050, 126, 2050"
        else:
            commands = ("forceload add -20 -20 20 20", "fill -20 140 -20 20 140 20 stone", "say LASTPLAY_ARENA_READY")
            proof = "LASTPLAY_ARENA_READY"
        for instruction in commands:
            self.send(role, instruction)
        self.wait(lambda: proof in self.log(role), [role], f"arena {role}", 25)
        marker.touch()

    def start_proxy(self):
        if port_open(JOIN) or port_open(TLS):
            raise RuntimeError("Port proxy lub Netty jest zajęty.")
        redis = ["-Daisector.redis.enabled=false"] if NO_REDIS else [
            f"-Daisector.redis.host={HOST}", f"-Daisector.redis.port={REDIS}",
            f"-Daisector.redis.password={(RUN / 'redis.secret').read_text().strip()}"]
        mongo_seams = ["-Daisector.transfer.mongo-seams=true"] if MONGO_TEST else []
        self.start("Proxy", RUN / "Proxy", [self.java, "-Xms128m", "-Xmx550m", "-XX:ActiveProcessorCount=2",
                   *mongo_seams,
                   "-Dvelocity.seamlessSwitch=true", "-Dvelocity.seamlessSpawn=true", "-Daisector.localOfflineSkins=true",
                   *redis,
                   f"-Daisector.mongodb.uri={MONGO_URI}", f"-Daisector.mongodb.database={DATABASE}",
                   "-Daisector.locked-spawn=Spawn", "-Daisector.moderation.mongo=true", "-Daisector.maintenance.mongo=true",
                   "-jar", self.proxy_jar])
        self.wait(lambda: port_open(JOIN) and "Planned shutdown checkpoints enabled." in self.log("Proxy")
                  and all(f"Netty telemetry received from sector {role}" in self.log("Proxy") for role in SECTORS),
                  ["Proxy", *SECTORS], "uruchomienie proxy i połączenie Netty wszystkich sektorów", 90)

    def stop(self, keep=()):
        if self.running("Proxy"):
            baseline = len(self.log("Proxy"))
            self.send("Proxy", "redeploy-stop 15")
            def checkpoint():
                output = self.log("Proxy")[baseline:]
                if "SAFE_SHUTDOWN_ABORTED " in output:
                    raise RuntimeError("Przerwano wyłączanie: nie wszystkie sektory potwierdziły zapis.")
                return "SAFE_SHUTDOWN_READY " in output
            self.wait(checkpoint, ["Proxy"], "potwierdzenia zapisu", 75)
            self.send("Proxy", "shutdown")
            self.processes["Proxy"].wait(timeout=45)
            # A successful network checkpoint leaves all Paper sectors frozen until they restart.
            stop_roles = list(SECTORS)
        else:
            stop_roles = [role for role in SECTORS if role not in keep]
        living = [role for role in stop_roles if self.running(role)]
        for role in living:
            self.send(role, "stop")
        for role in living:
            self.processes[role].wait(timeout=90)
        if keep:
            self.start_sectors(keep)
            return
        if self.running("Mongo"):
            command([self.java, "-cp", ROOT / "aiSector/target/aiSector-2.0.0-SNAPSHOT.jar",
                     Path(__file__).with_name("StopOfflineMongo.java")], timeout=20)
            self.processes["Mongo"].wait(timeout=25)
        if self.redis_owned:
            self.redis("SHUTDOWN", "SAVE")
            self.redis_owned = False

    def submit(self, action, sector=None):
        with self.lock:
            if self.busy:
                return False
            self.busy = True
        threading.Thread(target=self.work, args=(action, sector), daemon=True).start()
        return True

    def work(self, action, sector):
        try:
            if action == "start":
                self.start_sectors([sector] if sector else list(SECTORS))
                self.message = "Sieć gotowa do gry." if self.running("Proxy") else "Proxy czeka na wszystkie trzy sektory."
            elif sector is None or self.running(sector):
                keep = [role for role in SECTORS if sector and role != sector and self.running(role)]
                self.message = "Zapisywanie i wyłączanie…"
                self.stop(keep)
                self.message = f"Zatrzymano {sector}. Proxy czeka na trzy sektory." if sector else "Kopia została zatrzymana."
        except Exception as error:
            self.message = f"Błąd: {error}"
            print(self.message, flush=True)
        finally:
            with self.lock:
                self.busy = False

    def status(self):
        return dict(busy=self.busy, message=self.message, sectors={role: self.running(role) for role in SECTORS},
                    proxy=self.running("Proxy") and port_open(JOIN))


def main():
    if os.name != "nt":
        raise SystemExit("Ten launcher jest przeznaczony dla Windows i WSL Ubuntu.")
    service = LastPlay()
    token = secrets.token_urlsafe(32)
    page = (Path(__file__).with_name("lastplay_panel.html")).read_text(encoding="utf-8")
    page = page.replace("PANEL_TOKEN", token).replace("PANEL_RUN_DIRECTORY", RUN.relative_to(ROOT).as_posix())

    class Handler(BaseHTTPRequestHandler):
        def reply(self, body, content_type, status=200):
            encoded = body.encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", content_type + "; charset=utf-8")
            self.send_header("Content-Length", str(len(encoded)))
            self.send_header("Cache-Control", "no-store")
            self.send_header("X-Frame-Options", "DENY")
            self.end_headers()
            self.wfile.write(encoded)

        def do_GET(self):
            if self.headers.get("Host") != f"{HOST}:{PORT}":
                self.send_error(403)
            elif self.path == "/":
                self.reply(page, "text/html")
            elif self.path == "/status":
                self.reply(json.dumps(service.status()), "application/json")
            else:
                self.send_error(404)

        def do_POST(self):
            if (self.headers.get("Host") != f"{HOST}:{PORT}" or self.headers.get("Origin") != ORIGIN
                    or not hmac.compare_digest(self.headers.get("X-LastPlay-Token", "").encode(), token.encode())):
                self.send_error(403)
                return
            parts = self.path.strip("/").split("/")
            action = parts[0]
            sector = parts[1] if len(parts) == 2 else None
            if action not in {"start", "stop"} or len(parts) > 2 or (sector is not None and sector not in SECTORS):
                self.send_error(404)
            elif not service.submit(action, sector):
                self.send_error(409, "In progress")
            else:
                self.reply("{}", "application/json", 202)

        def log_message(self, *_):
            pass

    try:
        server = ThreadingHTTPServer((HOST, PORT), Handler)
    except OSError:
        print(f"Panel nie mógł użyć {ORIGIN}. Jeśli już działa, otwórz ten adres.")
        raise
    print(f"Panel: {ORIGIN} | Minecraft 26.3: {HOST}:{JOIN} | Dane i logi: {RUN}", flush=True)
    webbrowser.open(ORIGIN)
    service.submit("start")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("Zamykanie panelu. Czekam na zapis kopii offline.")
        while service.busy:
            time.sleep(.5)
        try:
            service.stop()
        except (RuntimeError, OSError, subprocess.SubprocessError) as error:
            print(error)
            print(f"Panel nadal działa: {ORIGIN}")
            server.serve_forever()
    finally:
        server.server_close()


if __name__ == "__main__":
    main()
