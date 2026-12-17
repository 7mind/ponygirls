"""Follow the rendered ExecStart and credential references to the files the services consume."""

import json
import os
from pathlib import Path
import shlex
import sys


def read_json(path):
    return json.loads(Path(path).read_text())


def directives(path, field):
    return [line.split("=", 1)[1] for line in Path(path).read_text().splitlines() if line.startswith(field + "=")]


def command(path):
    value, = directives(path, "ExecStart")
    return shlex.split(value)


def server_config(path):
    exe, config_flag, config, role = command(path)
    assert Path(exe).name == "reins-server" and config_flag == "-c" and role == ":reins-server"
    return read_json(config)


def check_services(scope, expected):
    server = Path(scope) / "reins.service"
    gateway = Path(scope) / "reins-tsnet.service"
    config = server_config(server)
    auth = config["auth"]
    loaded = dict(item.split(":", 1) for item in directives(server, "LoadCredential"))

    def source(path):
        if scope == "user":
            return path
        return loaded[str(Path(path).relative_to("/run/credentials/reins.service"))]

    assert auth["allowedOrigin"] == expected["allowedOrigin"]
    assert auth["jdbcUrl"] == expected["database"]["jdbcUrl"]
    assert auth["databaseUser"] == expected["database"]["user"]
    assert source(auth["databasePasswordFile"]) == expected["database"]["passwordFile"]
    assert {u["id"] for u in auth["users"]} == expected["users"].keys()
    for user in auth["users"]:
        declared = expected["users"][user["id"]]
        assert user["userType"] == declared["type"] and user["displayName"] == declared["displayName"]
        assert user.get("login") == declared.get("login")
        if "login" in declared:
            assert user["admin"] == declared["admin"] and source(user["passwordHashFile"]) == declared["passwordHashFile"]
        assert {t["id"]: source(t["hashFile"]) for t in user["tokens"]} == {
            key: value["tokenHashFile"] for key, value in declared["tokens"].items()
        }
    accounts = auth["accounts"]
    assert source(accounts["keyFile"]) == expected["accounts"]["keyFile"]
    for key in ("issuer", "reservedUsernames"):
        assert accounts[key] == expected["accounts"][key]
    for block in ("signup", "enrollment"):
        for key, value in expected["accounts"][block].items():
            assert accounts[block]["enabled" if key == "enable" else key] == value
    assert accounts["enabled"] == expected["accounts"]["enable"]

    exe, *args = command(gateway)
    assert Path(exe).name == "reins-tsnet" and len(args) % 2 == 0
    flags = dict(zip(args[::2], args[1::2], strict=True))
    assert config["listen"]["port"] == expected["port"]
    assert flags["--target"] == f'http://127.0.0.1:{config["listen"]["port"]}'
    assert flags["--origin"] == auth["allowedOrigin"] and flags["--socket"] == config["gateway"]["socket"]
    assert gateway.name in directives(server, "Wants") and server.name in directives(gateway, "BindsTo")
    assert not directives(gateway, "LoadCredential")
    assert directives(server, "User") == directives(gateway, "User")
    if scope == "system":
        assert directives(server, "User") == ["reins"]
        for kind, root, flag in (("Runtime", "/run", "--socket"), ("State", "/var/lib", "--state-dir")):
            name, = directives(gateway, kind + "Directory")
            assert Path(flags[flag]).is_relative_to(Path(root) / name)
            assert directives(gateway, kind + "DirectoryMode") == ["0700"]
    else:
        assert not loaded and not directives(server, "User")
        assert all(Path(flags[key]).is_relative_to("/home/fixture") for key in ("--socket", "--state-dir"))


fixture = read_json(sys.argv[1])
assert os.environ["PI_REINS_URL"] == fixture["pairing"]["url"]
assert os.environ["PI_REINS_TOKEN_FILE"] == fixture["pairing"]["tokenFile"]
for key, path in (("inbox", os.environ["PI_INBOX_POSTGRES_CONFIG"]), ("localInbox", sys.argv[2])):
    inbox = fixture[key]
    del inbox["enable"]
    assert read_json(path) == dict(inbox, version=1)
for scope in ("user", "system"):
    check_services(scope, fixture["server"])
direct = server_config(sys.argv[3])
assert not direct["gateway"]["socket"] and not direct["auth"].get("accounts", {}).get("enabled")
