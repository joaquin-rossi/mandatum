"""Trades once through the API of a server that was just started, and looks for the trade in the web."""
import json
import re
import time
from base64 import b64encode
from http.cookiejar import CookieJar
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import HTTPCookieProcessor, Request, build_opener, urlopen

SERVER, WEB = "http://localhost:8080", "http://localhost:8081"


def send(user, method, path, body=None):
    headers = {"Authorization": "Basic " + b64encode(f"{user}:{user}".encode()).decode(), "Content-Type": "application/json"}
    with urlopen(Request(SERVER + path, None if body is None else json.dumps(body).encode(), headers, method=method), timeout=10) as response:
        content = response.read().decode()
    return json.loads(content) if content.startswith(("{", "[")) else content


def order(side, qty):
    return {"symbol": "SPY", "side": side, "price": 68512, "qty": qty}


for url in SERVER, WEB:
    with urlopen(url + "/actuator/health", timeout=10) as response:
        assert json.load(response)["status"] == "UP"

send("admin", "POST", "/admin/symbols/SPY?decimals=2")
for name in "alice", "bob":
    send("admin", "POST", "/admin/users", {"name": name, "password": name, "roles": ["TRADER"]})
assert send("alice", "POST", "/orders", order("SELL", 10))["filled"] == 0
assert send("bob", "POST", "/orders", order("BUY", 4))["filled"] == 4

assert "mandatum_orders_seconds_count 2" in send("admin", "GET", "/actuator/prometheus")
try:
    send("alice", "GET", "/actuator/prometheus")
    raise SystemExit("The metrics are only for administrators")
except HTTPError as e:
    assert e.code == 403

browser = build_opener(HTTPCookieProcessor(CookieJar()))
login = browser.open(WEB + "/login", timeout=10).read().decode()
csrf = re.search(r'name="_csrf"[^>]*value="([^"]+)"', login).group(1)
browser.open(WEB + "/login", urlencode({"username": "bob", "password": "bob", "_csrf": csrf}).encode(), timeout=10)
for page in "/", "/market/SPY", "/trading":
    # The web gets the trade a moment later
    for attempt in range(20):
        if "$685.12" in browser.open(WEB + page, timeout=10).read().decode():
            break
        time.sleep(0.5)
    else:
        raise SystemExit(f"The trade is not in {page}")
print("OK")
