#!/usr/bin/env python3
"""Two bots that make a market look alive: bot-bid only buys and bot-ask only sells.

Between them they act for everybody in a market:
- Market makers keep orders around the fair price: few at the best prices, and more the further away.
- Investors buy or sell for minutes at a time, and push the price as they do.
- News move the price at once, and bring many trades.
- Everybody else trades at the best prices, more when others do.

    scripts/bots.py [SYMBOL] [--center 10000] [--decimals 2] [--currency USD] [--sign $] [--volatility 1] [--rate 100] [--server http://localhost:8080]

Ctrl+C stops them. Their orders stay on the book, and the next run goes on from the last price,
unless it is far from the center.
"""
import argparse
import json
import math
import random
import time
from base64 import b64encode
from collections import defaultdict
from http.client import HTTPConnection, HTTPException, HTTPSConnection
from urllib.parse import urlsplit

CHANGES_PER_TRADE = 2  # orders added, reduced or canceled for each trade
LEVEL_QTY = 400  # typical quantity at a price
ORDERS = 3  # and in how many orders
TRADE_QTY = 25  # typical quantity of one that takes others
LEVELS = 25  # prices with orders on each side
PAUSED_WAIT = 2  # seconds between attempts while the symbol or the exchange is paused
MAX_WAIT = 10  # seconds between attempts when the server does not answer
PULL = 0.01  # part of the way back to the center covered in a minute


class Client:
    """Keeps one connection to the server for all its requests."""

    def __init__(self, server, user):
        url = urlsplit(server)
        self.connection = (HTTPSConnection if url.scheme == "https" else HTTPConnection)(url.netloc, timeout=10)
        self.password = "Basic " + b64encode(f"{user}:{user}".encode()).decode()
        self.headers = {"Authorization": self.password, "Content-Type": "application/json"}

    def get_token(self):
        """The server takes its time to check a password, but not a token. It lasts for some time."""
        self.headers["Authorization"] = self.password
        self.headers["Authorization"] = "Bearer " + self.send("POST", "/auth/token")["token"]

    def send(self, method, path, body=None, ignore=()):
        """Waits for the server as long as it takes when it does not answer, a bit more after each attempt."""
        data = None if body is None else json.dumps(body).encode()
        wait = 0.5
        while True:
            reused = self.connection.sock is not None
            try:
                self.connection.request(method, path, data, self.headers)
                response = self.connection.getresponse()
                content = response.read()
                if response.status < 500:
                    if wait > 0.5:
                        print("Connected again", flush=True)
                    if response.status < 400:
                        return json.loads(content) if content else None
                    if response.status in ignore:
                        return None
                    if response.status == 401 and self.headers["Authorization"] != self.password:
                        self.get_token()
                        continue
                    raise SystemExit(f"{method} {path}: {response.status} {content.decode()}")
                error = f"{response.status} {response.reason}"
            except (OSError, HTTPException) as e:
                self.connection.close()
                # The server closes a connection that was not used for a while
                if reused and isinstance(e, ConnectionError):
                    continue
                error = e
            print(f"{error}. Trying again in {wait:g} s", flush=True)
            time.sleep(wait)
            wait = min(wait * 2, MAX_WAIT)


class Bot:
    def __init__(self, server, symbol, side):
        self.client = Client(server, "bot-bid" if side == "BUY" else "bot-ask")
        self.client.get_token()
        self.symbol, self.side = symbol, side
        self.away = -1 if side == "BUY" else 1  # where its prices are, seen from the fair price
        self.orders = {}  # id -> (price, qty)
        self.crowds = {}  # price -> how many more orders than usual are there

    def refresh(self):
        self.orders = {o["orderId"]: (o["order"]["price"], o["order"]["qty"])
                       for o in self.client.send("GET", "/orders") if o["symbol"] == self.symbol}

    def submit(self, price, qty):
        order = {"symbol": self.symbol, "side": self.side, "price": max(1, price), "qty": qty}
        paused = False
        # 422: rejected, which is only because the symbol or the exchange is paused
        while (accepted := self.client.send("POST", "/orders", order, ignore=(422,))) is None:
            if not paused:
                print(f"{self.symbol} is paused. Waiting", flush=True)
            paused = True
            time.sleep(PAUSED_WAIT)
        if paused:
            print(f"{self.symbol} is trading again", flush=True)
        self.orders[accepted["orderId"]] = (price, qty)

    def reduce(self, order_id, qty):
        # It may have less left by now
        self.client.send("PATCH", f"/orders/{order_id}", {"qty": qty}, ignore=(404, 409, 422))
        self.orders[order_id] = (self.orders[order_id][0], qty)

    def cancel(self, order_id):
        # It may have been filled in the meantime
        self.client.send("DELETE", f"/orders/{order_id}", ignore=(404, 409))
        del self.orders[order_id]

    def best(self, market):
        """The best price that makes sense for its side."""
        if self.side == "BUY":
            return max(1, math.floor(market.quoted - market.margin))
        return max(2, math.floor(market.quoted + market.margin) + 1)

    def passed(self, price, market):
        return (price - self.best(market)) * self.away < 0

    def wanted(self, price, market):
        """The quantity there should be at a price."""
        distance = abs(price - self.best(market)) / (LEVELS * market.step)
        crowd = drift(self.crowds.get(price, random.gauss(0, 0.15)), 60, 0.03, 0.1)
        self.crowds[price] = crowd
        wall = 1.25 if price % market.round == 0 else 1
        # Always more further away, until the last ones
        return LEVEL_QTY * wall * math.exp(crowd) * (0.25 + 1.3 * math.sqrt(distance)) * min(1, max(0, 5 * (1.05 - distance)))

    def make(self, market):
        """Adds, reduces or cancels an order, where the book differs most from what it should be."""
        levels = defaultdict(list)
        for order_id, (price, qty) in self.orders.items():
            levels[price].append((order_id, qty))
        best = self.best(market)
        prices = {best + i * self.away for i in range(15)} | {best + i * market.step * self.away for i in range(LEVELS)}
        prices = {p for p in prices | set(levels) if p > 0}

        def compare(price):
            wanted = 0 if self.passed(price, market) else self.wanted(price, market)
            gap = wanted - sum(qty for _, qty in levels[price])
            return abs(gap) / (wanted + 1), price, wanted, gap

        _, price, wanted, gap = max(map(compare, [best] + random.sample(sorted(prices), min(8, len(prices)))))
        if gap > 0 and len(levels[price]) < ORDERS * 2:
            self.submit(price, max(1, min(size(wanted / ORDERS), round(gap * 1.2))))
        elif gap > 0:
            # Too many small ones: a larger one will take its place
            self.cancel(min(levels[price], key=lambda o: o[1])[0])
        else:
            order_id, qty = random.choice(levels[price])
            if qty > -gap * 1.2 and qty > 1:
                self.reduce(order_id, max(1, round(qty + gap)))
            else:
                self.cancel(order_id)

    def take(self, other, qty, limit=None):
        """Trades with the other bot's best orders, no further than limit. Returns with how many."""
        waiting = sorted(other.orders.values(), key=lambda o: o[0] * other.away)
        if limit is not None:
            waiting = [o for o in waiting if (o[0] - limit) * other.away <= 0]
        elif waiting:
            # Few want more than there is at the best price, and go for the next ones
            levels = sorted({p for p, _ in waiting}, key=lambda p: p * other.away)[:1 if random.random() < 0.95 else 2]
            waiting = [o for o in waiting if o[0] in levels]
        qty = min(qty, sum(q for _, q in waiting))
        if not qty:
            return 0
        left = qty
        for trades, (price, q) in enumerate(waiting, 1):
            left -= q
            if left <= 0:
                break
        self.submit(price, qty)
        return trades


def size(typical):
    """Many small ones and a few very large, in round numbers when they are not that small."""
    qty = max(1, round(random.lognormvariate(math.log(typical), 1)))
    if qty >= 100:
        return round(qty, -2) if random.random() < 0.7 else round(qty, -1)
    return round(qty, -1) if qty >= 10 and random.random() < 0.7 else qty


def drift(value, memory, noise, seconds):
    """Moves at random, and forgets where it was in about memory seconds."""
    return value * math.exp(-seconds / memory) + random.gauss(0, noise * math.sqrt(seconds))


class Market:
    """The fair price and how busy the market is."""

    def __init__(self, price, center, volatility):
        self.price, self.center = price, center
        self.quoted = price  # what the market makers take as the price
        self.volatility = volatility / 100 / math.sqrt(60)  # in a second
        self.heat = 0.0  # calm and busy periods, of some minutes
        self.burst = 0.0  # what follows news and sudden moves, for some seconds
        self.investors = 0.0  # > 0 when they buy
        self.news = 0.0  # what is left of its move
        self.mood = 0.0  # buyers and sellers come in short runs

    @property
    def activity(self):
        return math.exp(self.heat - 0.18) * (1 + self.burst)

    @property
    def margin(self):
        """How far from the price the best orders are, besides rounding: more when it moves more."""
        return max(0.0, 0.15 * self.price * self.volatility * math.sqrt(self.activity) - 0.5)

    @property
    def step(self):
        """Between the prices with orders, besides the first ones."""
        return max(1, round(self.price * 0.0004))

    @property
    def round(self):
        return 5 * 10 ** math.floor(math.log10(self.step))

    def move(self, seconds):
        self.heat = drift(self.heat, 240, 0.055, seconds)
        self.burst *= math.exp(-seconds / 12)
        self.investors = drift(self.investors, 100, 0.14, seconds)
        self.mood = drift(self.mood, 3, 0.8, seconds)
        if random.random() < seconds / 600:
            surprise = random.gauss(0, 2)
            self.news += surprise * self.volatility * math.sqrt(60)
            self.burst += abs(surprise)

        news = self.news * (1 - math.exp(-seconds / 4))
        self.news -= news
        pull = PULL * seconds / 60 * math.log(self.center / self.price)
        investors = 0.06 * self.investors * self.volatility * self.activity * seconds
        change = random.gauss(0, 0.8 * self.volatility * math.sqrt(self.activity * seconds))
        self.price = max(2.0, self.price * math.exp(pull + news + investors + change))
        # They do not change their orders for less than a tick
        self.quoted = min(max(self.quoted, self.price - 0.4), self.price + 0.4)

    def buyers(self, bid, ask):
        """The part of the trades that buyers start: more of them the closer the fair price is to the ask."""
        place = (self.quoted - (bid + ask) / 2) / max(1, ask - bid)
        return 1 / (1 + math.exp(-(14 * place + 0.4 * self.mood + 0.4 * self.investors)))


def last_price(client, symbol):
    trades = client.send("GET", f"/symbols/{symbol}/trades?limit=1")
    return trades[0]["fill"]["price"] if trades else None


def run(args):
    admin = Client(args.server, "admin")
    # 409: it already exists
    for name in "bot-bid", "bot-ask":
        admin.send("POST", "/admin/users", {"name": name, "password": name, "roles": ["TRADER"]}, ignore=(409,))
    admin.send("POST", f"/admin/symbols/{args.symbol}", ignore=(409,))
    admin.send("PATCH", f"/admin/symbols/{args.symbol}", {"decimals": args.decimals, "currency": {"code": args.currency, "sign": args.sign}})
    buyer, seller = Bot(args.server, args.symbol, "BUY"), Bot(args.server, args.symbol, "SELL")
    price = last_price(buyer.client, args.symbol)
    if price is None or not args.center / 2 < price < args.center * 2:
        price = args.center
    market = Market(price, args.center, args.volatility)
    buyer.refresh()
    seller.refresh()
    print(f"{args.symbol} from {args.sign}{market.price / 10 ** args.decimals:,.{args.decimals}f}. Ctrl+C to stop")

    trades_per_take, others = 1.5, 0
    due = time.monotonic()
    while True:
        # One thing at a time, each at its own moment
        takes, changes = 1 / max(0.5, trades_per_take), CHANGES_PER_TRADE
        seconds = random.expovariate(args.rate * market.activity * (takes + changes))
        due = max(due + seconds, time.monotonic() - 1)
        time.sleep(max(0, due - time.monotonic()))
        market.move(seconds)

        # The price went through these orders: somebody takes what is left of them
        for bot, other in ((buyer, seller), (seller, buyer)):
            if any(other.passed(price, market) for price, _ in other.orders.values()):
                other.refresh()
                passed = sum(qty for price, qty in other.orders.values() if other.passed(price, market))
                if passed:
                    others += bot.take(other, passed, other.best(market) - other.away)
                    other.refresh()

        if random.random() < changes / (takes + changes):
            random.choice((buyer, seller)).make(market)
        else:
            buys = random.random() < market.buyers(buyer.best(market), seller.best(market))
            bot, other = (buyer, seller) if buys else (seller, buyer)
            other.refresh()
            trades_per_take += (bot.take(other, size(TRADE_QTY)) + others - trades_per_take) / 500
            others = 0


def main():
    parser = argparse.ArgumentParser(description="Two bots that trade with each other, for a price that walks at random")
    parser.add_argument("symbol", nargs="?", default="SPY", help="created if it does not exist (default: %(default)s)")
    parser.add_argument("--center", type=int, default=10000, help="the price it stays around (default: %(default)s)")
    parser.add_argument("--decimals", type=int, default=2, help="how many of the price's digits are shown after the point: with 2, 10000 is 100.00 (default: %(default)s)")
    parser.add_argument("--currency", default="USD", help="what the prices are in (default: %(default)s)")
    parser.add_argument("--sign", default="$", help="that of the currency (default: %(default)s)")
    parser.add_argument("--volatility", type=float, default=1, help="typical change in a minute, in percent (default: %(default)s)")
    parser.add_argument("--rate", type=float, default=100, help="typical trades per second (default: %(default)s)")
    parser.add_argument("--server", default="http://localhost:8080", help="(default: %(default)s)")
    try:
        run(parser.parse_args())
    except KeyboardInterrupt:
        print()


if __name__ == "__main__":
    main()
