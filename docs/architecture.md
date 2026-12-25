# Architecture

```mermaid
flowchart LR
    browser[Browser] -- HTML, SSE --> web[mandatum-web]
    client[API client] -- REST, SSE, WebSocket --> server[mandatum-server]
    web -- REST, SSE --> server
    server --> engine[mandatum-engine]
    engine --> sqlite[(SQLite)]
    server -- users, tokens, admin actions --> sqlite
    web -- sessions, favorites --> postgres[(PostgreSQL)]
```

- `mandatum-engine`: a library with no framework. Its public API is the package `mandatum`; `mandatum.internal` is not for others to use.
- `mandatum-server`: exposes the engine. It has the users, the tokens and the metrics.
- `mandatum-web`: a client of the server's public API, with no access to the engine or its data.

## Orders

Prices and quantities are integers. A symbol has a number of decimals and a currency, which the engine only stores: they are for showing prices.

There are no named order types. An order has these parameters, and each usual type is a combination of them:

| Parameter | |
|---|---|
| `price` | The worst it accepts. None: any |
| `canTake` | It can trade when it enters |
| `canMake` | What does not trade when it enters stays on the book |
| `minFill` | What has to trade when it enters, at least |
| `expiresAt` | When it is canceled |
| `trigger` | The price of the last trade it waits for before it enters |

An order never trades with another of the same participant: the older one is canceled.

## An operation

```mermaid
sequenceDiagram
    participant C as Caller
    participant B as Book
    participant W as Journal writer
    participant L as Listeners
    C->>B: submit (holding the lock of the book)
    B->>W: queue the events
    Note over B: the lock is released
    W->>W: write every queued operation, one fsync
    W->>L: events, in order
    W-->>C: result
```

- Each symbol has its own book and lock, so symbols do not wait for each other to match.
- Matching never waits for the disk. A single thread writes what is queued together, up to 1000 operations, with one fsync for all of them. This is why throughput grows with concurrent callers.
- The result is returned and the events are sent only after they are on disk. Nobody is told about something that a power cut could undo.
- After a failed write the exchange takes no more operations, and `/actuator/health` reports it as down.
- Listeners run in the writer's thread, so they cannot block. The server gives each client a queue and its own thread, and disconnects those that fall 10,000 messages behind.

## Data

The server writes two kinds of files, in `data/server`:

- `history/<day>.db`: orders, trades and changes of a UTC day. Rows are added and never changed. For orders and trades, this is the source of truth. The file of a past day can be moved or deleted.
- `mandatum-server.db`: the state that the history leads to (symbols, open orders, positions, one-minute candles), and the server's own tables. What comes from the history does not wait for the disk: on start, what is missing is applied again. Symbols and settings are only here, so those do wait.

On start only the current state is read, so it does not depend on the size of the history. `PRAGMA user_version` has the version of the format; older ones are upgraded on start.

PostgreSQL has only what belongs to the web: the sessions and the favorite symbols.

## Decisions

- **A single server.** The books are in memory and the order of the operations comes from one process. A file lock prevents a second one on the same data.
- **SQLite for the exchange.** There is one writer and one process, so a separate database would only add a network trip to each fsync.
- **A file per day.** Old history is archived or deleted by moving files, without deletes or vacuum in the live database.
- **PostgreSQL for the web.** Several instances of the web can share the sessions.
- **HTML from the server.** The web renders with Thymeleaf. An SSE stream tells each page which parts changed, and the page asks for them again.
- **Three kinds of event streams.** A trader's own orders (WebSocket and SSE), the public data of a symbol (SSE) and the exchange's status (SSE).
- **No balances.** It is an exchange and not a broker: what participants can afford is checked before their orders get here, and settlement happens afterwards.
