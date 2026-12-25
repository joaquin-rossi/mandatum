# mandatum

Order matching exchange, used mainly through its API. Not a broker: no balances, margin or P&L.

- `mandatum-engine`: the matching and its persistence, with no framework. The API is the package `mandatum`
- `mandatum-server`: REST, SSE and WebSocket API over the engine
- `mandatum-web`: a client of that API, with Thymeleaf and plain JavaScript

[docs/architecture.md](docs/architecture.md) has how it works and why. Update it when that changes.

## Commands

Gradle is installed, there is no wrapper.

```
gradle build                   # also fails on Error Prone warnings and on the format
gradle spotlessApply           # fixes the format
gradle :mandatum-engine:test --tests '*BookTest*'
gradle :mandatum-engine:jmh    # benchmarks, some minutes
docker compose up --watch      # API on :8080, web on :8081, data in ./data
```

`./data` and those ports may be in use by a running exchange. To try something, start the jars with other ports and another `--mandatum.data-dir`. Never open the SQLite files of a running one.

## Code

- Everything in English: code, UI, comments and commits.
- Few comments, only for what the code cannot say.
- Tests only in `mandatum-engine`.
- Prices and quantities are integers everywhere. Decimals and currency are only for showing them.
- Orders have generic parameters (`price`, `canTake`, `canMake`, `minFill`, `expiresAt`, `trigger`). Do not add names like FOK, IOC, GTC or stop, in the code nor in the UI.
- Nothing is confirmed or told to anyone before it is on disk. Listeners run in the journal's thread and must not block.
- A change in the tables of the engine needs a new version in `SqliteJournal`, its upgrade and a test of it.
- The streams stay separate: own orders, data of a symbol, status of the exchange.
- Traders never see who is on the other side of a trade. Only admins do.

## UI

- What has a fixed size goes first, and lists that grow go last. Never reserve empty space, and never move what is already on the page.
- Quantity before price, always: text, tables and inputs. The order book is the exception: its sides mirror each other.
- Lists of unknown length are tables with pages, never `x, y, z` in a line nor infinite scroll.
- No taglines or filler text.
- It has to work at 320 px wide, and in light and dark.
