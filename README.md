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

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/market-dark.png">
  <img src="docs/market-light.png" alt="Market">
</picture>

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/symbol-dark.png">
  <img src="docs/symbol-light.png" alt="Price chart, order book and depth of SPY">
</picture>
