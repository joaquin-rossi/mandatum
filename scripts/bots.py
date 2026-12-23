#!/usr/bin/env python3
"""Two bots that make a market look alive: bot-bid only buys and bot-ask only sells.

They follow a price that walks at random around a center, in calm and in busy periods. Each one keeps orders on its side
of that price, and takes the other's when the price goes through them or, now and then, just to trade.

    scripts/bots.py [SYMBOL] [--center 100] [--volatility 1] [--rate 10] [--server http://localhost:8080]

Ctrl+C stops them. Their orders stay on the book, and the next run goes on from the last price.
"""
import argparse
import json
import math
import random
import time
import urllib.error
import urllib.request
from base64 import b64encode

STEP = 0.5  # seconds
LEVELS = 25  # orders each bot keeps on the book
TRADES_PER_ORDER = 2  # on average, as an order may take several of the other bot's
PULL = 0.01  # part of the way back to the center covered in a minute


class Client:
    def __init__(self, server, user):
        self.server = server
        self.headers = {"Authorization": "Basic " + b64encode(f"{user}:{user}".encode()).decode(), "Content-Type": "application/json"}

    def send(self, method, path, body=None, ignore=()):
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self.server + path, data, self.headers, method=method)
        try:
            with urllib.request.urlopen(request, timeout=10) as response:
                content = response.read()
                return json.loads(content) if content else None
        except urllib.error.HTTPError as e:
            if e.code in ignore:
                return None
            raise SystemExit(f"{method} {path}: {e.code} {e.read().decode()}")


class Bot:
    def __init__(self, server, symbol, side):
        self.client = Client(server, "bot-bid" if side == "BUY" else "bot-ask")
        self.symbol, self.side = symbol, side
        self.away = -1 if side == "BUY" else 1  # where its prices are, seen from the fair price
        self.orders = {}  # id -> (price, qty)

    def refresh(self):
        self.orders = {o["orderId"]: (o["order"]["price"], o["order"]["qty"])
                       for o in self.client.send("GET", "/orders") if o["symbol"] == self.symbol}

    def submit(self, price, qty):
        order = {"symbol": self.symbol, "side": self.side, "price": max(1, price), "qty": qty}
        self.client.send("POST", "/orders", order)

    def cancel(self, order_id):
        # It may have been filled in the meantime
        self.client.send("DELETE", f"/orders/{order_id}", ignore=(404, 409))
        del self.orders[order_id]

    def distance(self, price, fair):
        return (price - fair) * self.away

    def quote(self, fair, spread, depth, refill):
        for order_id, (price, _) in list(self.orders.items()):
            distance = self.distance(price, fair)
            if distance <= 0 or distance > depth * 6 or random.random() < 0.02:
                self.cancel(order_id)
        best = self.price(fair, spread)
        if all(self.distance(price, best) > 0 for price, _ in self.orders.values()):
            self.submit(best, size(20))
        # Some at a time, so the book refills little by little after a large trade
        for _ in range(min(refill, LEVELS - len(self.orders))):
            distance = random.expovariate(1 / depth)
            # Larger orders wait further away
            self.submit(self.price(fair, spread + distance), size(20 * (1 + distance / depth)))

    def price(self, fair, distance):
        return math.floor(fair - distance) if self.side == "BUY" else math.ceil(fair + distance)

    def take(self, other, qty, limit=None):
        """Buys (or sells) up to qty of the other bot's best orders, no further than limit."""
        price, left = None, qty
        for p, q in sorted(other.orders.values(), key=lambda o: o[0] * other.away):
            if left <= 0 or limit is not None and other.distance(p, limit) > 0:
                break
            price, left = p, left - q
        if price is not None:
            self.submit(price, qty - max(0, left))


def size(typical):
    qty = max(1, round(random.lognormvariate(math.log(typical), 0.8)))
    return round(qty, -1) if qty >= 20 and random.random() < 0.6 else qty


def poisson(mean):
    count, left = 0, random.expovariate(1)
    while left < mean:
        count += 1
        left += random.expovariate(1)
    return count


def pause(ends, parts):
    time.sleep(max(0, (ends - time.monotonic()) / parts))


class Walk:
    """A random walk that a weak pull keeps around the center.

    Its volatility changes slowly, so calm and busy periods follow each other.
    """

    def __init__(self, price, center, volatility):
        self.price, self.center = price, center
        self.step = volatility / 100 * math.sqrt(STEP / 60)
        self.heat = 0.0
        self.pressure = 0.0  # which side trades more: > 0 buyers

    @property
    def activity(self):
        return math.exp(self.heat)

    def move(self):
        self.heat = self.heat * 0.995 + random.gauss(0, 0.06)
        self.pressure = self.pressure * 0.98 + random.gauss(0, 0.1)
        pull = PULL * STEP / 60 * math.log(self.center / self.price)
        self.price = max(2.0, self.price * math.exp(pull + random.gauss(0, self.step * self.activity)))


def last_price(client, symbol):
    trades = client.send("GET", f"/symbols/{symbol}/trades?limit=1")
    return trades[0]["fill"]["price"] if trades else None


def run(args):
    # 409: it already exists
    Client(args.server, "admin").send("POST", f"/admin/symbols/{args.symbol}", ignore=(409,))
    buyer, seller = Bot(args.server, args.symbol, "BUY"), Bot(args.server, args.symbol, "SELL")
    walk = Walk(last_price(buyer.client, args.symbol) or args.center, args.center, args.volatility)
    print(f"{args.symbol} from {walk.price:,.0f}. Ctrl+C to stop")

    while True:
        started = time.monotonic()
        walk.move()
        fair = walk.price
        spread, depth = max(0.5, fair * 0.0002), max(3.0, fair * 0.0015)
        buyer.refresh()
        seller.refresh()

        # The price went through these orders: part of them trade before their owner withdraws the rest
        for bot, other in ((buyer, seller), (seller, buyer)):
            stale = sum(qty for price, qty in other.orders.values() if other.distance(price, fair) < 0)
            if stale:
                bot.take(other, max(1, round(stale * random.uniform(0.3, 1))), fair)

        buyer.refresh()
        seller.refresh()
        refill = 4 + round(args.rate * STEP)
        buyer.quote(fair, spread, depth, refill)
        seller.quote(fair, spread, depth, refill)

        # Spread over the rest of the step
        ends = started + STEP * random.uniform(0.6, 1.4)
        orders = poisson(args.rate / TRADES_PER_ORDER * walk.activity * STEP)
        for left in range(orders, 0, -1):
            pause(ends, left + 1)
            buys = random.random() < 1 / (1 + math.exp(-2 * walk.pressure))
            bot, other = (buyer, seller) if buys else (seller, buyer)
            other.refresh()
            bot.take(other, size(25 * walk.activity))
        pause(ends, 1)


def main():
    parser = argparse.ArgumentParser(description="Two bots that trade with each other, for a price that walks at random")
    parser.add_argument("symbol", nargs="?", default="SPY", help="created if it does not exist (default: %(default)s)")
    parser.add_argument("--center", type=int, default=100, help="the price it stays around (default: %(default)s)")
    parser.add_argument("--volatility", type=float, default=1, help="typical change in a minute, in percent (default: %(default)s)")
    parser.add_argument("--rate", type=float, default=10, help="typical trades per second (default: %(default)s)")
    parser.add_argument("--server", default="http://localhost:8080", help="(default: %(default)s)")
    try:
        run(parser.parse_args())
    except KeyboardInterrupt:
        print()
    except urllib.error.URLError as e:
        raise SystemExit(f"The server does not answer: {e.reason}")


if __name__ == "__main__":
    main()
