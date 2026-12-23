#!/usr/bin/env python3
"""Two bots that make a market look alive: bot-bid only buys and bot-ask only sells.

They follow a price that walks at random around a center, in calm and in busy periods. Each one keeps orders on its
side of that price, always adding, reducing and canceling some, and takes the other's when the price goes through
them or just to trade.

    scripts/bots.py [SYMBOL] [--center 100] [--volatility 1] [--rate 100] [--server http://localhost:8080]

Ctrl+C stops them. Their orders stay on the book, and the next run goes on from the last price.
"""
import argparse
import json
import math
import random
import time
from base64 import b64encode
from http.client import HTTPConnection, HTTPException, HTTPSConnection
from urllib.parse import urlsplit

ORDERS = 40  # each bot has about this many on the book
CHANGES_PER_TRADE = 1.5  # orders each bot adds, reduces or cancels for each trade
TRADES_PER_ORDER = 2  # on average, as an order may take several of the other bot's
MAX_WAIT = 10  # seconds between attempts when the server does not answer
PULL = 0.01  # part of the way back to the center covered in a minute


class Client:
    """Keeps one connection to the server for all its requests."""

    def __init__(self, server, user):
        url = urlsplit(server)
        self.connection = (HTTPSConnection if url.scheme == "https" else HTTPConnection)(url.netloc, timeout=10)
        self.headers = {"Authorization": "Basic " + b64encode(f"{user}:{user}".encode()).decode(), "Content-Type": "application/json"}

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
        self.symbol, self.side = symbol, side
        self.away = -1 if side == "BUY" else 1  # where its prices are, seen from the fair price
        self.orders = {}  # id -> (price, qty)
        self.mood = 0.0  # > 0: more orders than usual

    def refresh(self):
        self.orders = {o["orderId"]: (o["order"]["price"], o["order"]["qty"])
                       for o in self.client.send("GET", "/orders") if o["symbol"] == self.symbol}

    def submit(self, price, qty):
        order = {"symbol": self.symbol, "side": self.side, "price": max(1, price), "qty": qty}
        self.orders[self.client.send("POST", "/orders", order)["orderId"]] = (price, qty)

    def reduce(self, order_id, price, qty):
        # It may have less left by now
        self.client.send("PATCH", f"/orders/{order_id}", {"qty": qty}, ignore=(404, 409, 422))
        self.orders[order_id] = (price, qty)

    def cancel(self, order_id):
        # It may have been filled in the meantime
        self.client.send("DELETE", f"/orders/{order_id}", ignore=(404, 409))
        del self.orders[order_id]

    def distance(self, price, fair):
        return (price - fair) * self.away

    def stale(self, price, fair):
        # Not at once: a price just past the fair one may stay for a while
        return self.distance(price, fair) < -1

    def withdraw(self, fair, depth):
        """Cancels what the price left behind or too far away."""
        for order_id, (price, _) in list(self.orders.items()):
            if self.stale(price, fair) or self.distance(price, fair) > depth * 6:
                self.cancel(order_id)

    def change(self, fair, spread, depth):
        """Adds an order, or reduces or cancels one, whichever takes it closer to as many as it wants."""
        wanted = ORDERS * math.exp(self.mood)
        if random.random() < 1 - len(self.orders) / wanted / 2:
            # Many at the best price, the rest behind
            distance = 0 if random.random() < 0.3 else random.expovariate(1 / depth)
            # Larger orders wait further away, and now and then there is a very large one
            qty = size(20 * (1 + distance / depth)) * (8 if random.random() < 0.02 else 1)
            self.submit(self.price(fair, spread + distance), qty)
        elif self.orders:
            order_id, (price, qty) = random.choice(list(self.orders.items()))
            if qty > 1 and random.random() < 0.3:
                self.reduce(order_id, price, random.randint(1, qty - 1))
            else:
                self.cancel(order_id)

    def price(self, fair, distance):
        return math.floor(fair - distance) if self.side == "BUY" else math.ceil(fair + distance)

    def take(self, other, qty, limit=None):
        """Buys (or sells) from the other bot's best orders, no further than limit. What they do not have stays on the book."""
        price, left = None, qty
        # Most of the times, only at the best price
        levels = random.choice((1, 1, 1, 2, 3)) if limit is None else math.inf
        for p, q in sorted(other.orders.values(), key=lambda o: o[0] * other.away):
            if p != price:
                levels -= 1
            if left <= 0 or levels < 0 or limit is not None and other.distance(p, limit) > 0:
                break
            price, left = p, left - q
        if price is not None:
            self.submit(price, qty)


def size(typical):
    qty = max(1, round(random.lognormvariate(math.log(typical), 0.8)))
    return round(qty, -1) if qty >= 20 and random.random() < 0.6 else qty


def drift(value, memory, noise, seconds):
    """Moves at random, and forgets where it was in about memory seconds."""
    return value * math.exp(-seconds / memory) + random.gauss(0, noise * math.sqrt(seconds))


class Walk:
    """A random walk that a weak pull keeps around the center.

    Its volatility changes slowly, so calm and busy periods follow each other.
    """

    def __init__(self, price, center, volatility):
        self.price, self.center = price, center
        self.volatility = volatility / 100 / math.sqrt(60)  # in a second
        self.heat = 0.0
        self.pressure = 0.0  # which side trades more: > 0 buyers

    @property
    def activity(self):
        return math.exp(self.heat)

    def move(self, seconds):
        self.heat = drift(self.heat, 100, 0.085, seconds)
        self.pressure = drift(self.pressure, 25, 0.14, seconds)
        pull = PULL * seconds / 60 * math.log(self.center / self.price)
        change = random.gauss(0, self.volatility * self.activity * math.sqrt(seconds))
        self.price = max(2.0, self.price * math.exp(pull + change))


def last_price(client, symbol):
    trades = client.send("GET", f"/symbols/{symbol}/trades?limit=1")
    return trades[0]["fill"]["price"] if trades else None


def run(args):
    # 409: it already exists
    Client(args.server, "admin").send("POST", f"/admin/symbols/{args.symbol}", ignore=(409,))
    buyer, seller = Bot(args.server, args.symbol, "BUY"), Bot(args.server, args.symbol, "SELL")
    walk = Walk(last_price(buyer.client, args.symbol) or args.center, args.center, args.volatility)
    buyer.refresh()
    seller.refresh()
    print(f"{args.symbol} from {walk.price:,.0f}. Ctrl+C to stop")

    takes, changes = 1 / TRADES_PER_ORDER, CHANGES_PER_TRADE * 2
    due = time.monotonic()
    while True:
        # One thing at a time, each at its own moment
        seconds = random.expovariate(args.rate * walk.activity * (takes + changes))
        due = max(due + seconds, time.monotonic() - 1)
        time.sleep(max(0, due - time.monotonic()))
        walk.move(seconds)
        fair = walk.price
        spread, depth = max(0.5, fair * 0.0002), max(4.0, fair * 0.0015)

        # The price went through these orders: part of them trade before their owner withdraws the rest
        for bot, other in ((buyer, seller), (seller, buyer)):
            bot.mood = drift(bot.mood, 25, 0.11, seconds)
            if any(other.stale(price, fair) for price, _ in other.orders.values()):
                other.refresh()
                stale = sum(qty for price, qty in other.orders.values() if other.stale(price, fair))
                if stale:
                    bot.take(other, max(1, round(stale * random.uniform(0.3, 1))), fair)
                    other.refresh()
                other.withdraw(fair, depth)

        if random.random() < changes / (takes + changes):
            random.choice((buyer, seller)).change(fair, spread, depth)
        else:
            buys = random.random() < 1 / (1 + math.exp(-2 * walk.pressure))
            bot, other = (buyer, seller) if buys else (seller, buyer)
            other.refresh()
            bot.take(other, size(25 * walk.activity))


def main():
    parser = argparse.ArgumentParser(description="Two bots that trade with each other, for a price that walks at random")
    parser.add_argument("symbol", nargs="?", default="SPY", help="created if it does not exist (default: %(default)s)")
    parser.add_argument("--center", type=int, default=100, help="the price it stays around (default: %(default)s)")
    parser.add_argument("--volatility", type=float, default=1, help="typical change in a minute, in percent (default: %(default)s)")
    parser.add_argument("--rate", type=float, default=100, help="typical trades per second (default: %(default)s)")
    parser.add_argument("--server", default="http://localhost:8080", help="(default: %(default)s)")
    try:
        run(parser.parse_args())
    except KeyboardInterrupt:
        print()


if __name__ == "__main__":
    main()
