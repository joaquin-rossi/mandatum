# mandatum

Order matching exchange. Java 21, Gradle, Spring Boot.

- `mandatum-engine`: price-time priority order books, persisted in SQLite
- `mandatum-server`: REST, SSE and WebSocket API
- `mandatum-web`: web client

```
docker compose up             # API on :8080, web on :8081 (admin/admin)
                              # API docs on :8080/swagger-ui.html
python3 scripts/bots.py       # two bots trading SPY
gradle :mandatum-engine:test
```

![Market](docs/market.png)

![Price chart, order book and depth of SPY](docs/symbol.png)

## License

Copyright (C) 2026 Joaquín Rossi. [AGPL-3.0-or-later](LICENSE).
