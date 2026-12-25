# Benchmarks

With [JMH](https://github.com/openjdk/jmh), in [`mandatum-engine/src/jmh`](../mandatum-engine/src/jmh/java/mandatum). An operation is an order or a cancellation. December 2026, Apple M5, 16 GB, macOS 27.2, Java 21.

## Matching

One symbol, one thread, nothing recorded. The book has 1000 orders on each side.

| | Operations/s |
|---|---:|
| An order that stays on the book, and its cancellation | 9,098,000 ± 138,000 |
| An order that stays on the book, and another that trades with it | 8,016,000 ± 114,000 |
| Ten orders, and another that trades with all of them | 4,653,000 ± 60,000 |

## With everything on disk

One symbol. Each caller waits until its order is recorded before it sends the next one. macOS writes to the disk itself on each fsync (`F_FULLFSYNC`), which takes about 4 ms and sets the limit: what is sent meanwhile shares the next one.

| Callers | Operations/s |
|---:|---:|
| 1 | 243 ± 3 |
| 16 | 2,559 ± 155 |
| 64 | 8,063 ± 423 |
| 256 | 12,174 ± 2,638 |

```
gradle :mandatum-engine:jmh   # writes mandatum-engine/build/results/jmh/results.json
```
