# mandatum

[![CI](https://github.com/joaquin-rossi/mandatum/actions/workflows/ci.yml/badge.svg)](https://github.com/joaquin-rossi/mandatum/actions/workflows/ci.yml)
[![CodeQL](https://github.com/joaquin-rossi/mandatum/actions/workflows/codeql.yml/badge.svg)](https://github.com/joaquin-rossi/mandatum/actions/workflows/codeql.yml)

Order matching exchange. Java 21, Gradle, Spring Boot.

- `mandatum-engine`: price-time priority order books, persisted in SQLite
- `mandatum-server`: REST, SSE and WebSocket API
- `mandatum-web`: web client

See the [architecture](docs/architecture.md) and the [benchmarks](docs/benchmarks.md).

```
docker compose up             # API on :8080, web on :8081 (admin/admin)
                              # API docs on :8080/swagger-ui.html
python3 scripts/bots.py       # two bots trading SPY
gradle build                  # compile, test and check the format
gradle spotlessApply          # fix the format
gradle :mandatum-engine:jmh   # benchmarks
```

Docker is enough to run it. To build it: Gradle 9.9, which downloads Java 21 if it is missing. The bots need Python 3.

![Market](docs/market.png)

![Price chart, order book and depth of SPY](docs/symbol.png)

## License

Copyright (C) 2026 Joaquín Rossi. [AGPL-3.0-or-later](LICENSE).
