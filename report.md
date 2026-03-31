# Benchmark Report

## Конфигурация

- Кластер: 10 узлов (4 leader + 6 follower)
- Задержка репликации: 0 ms (для throughput-бенчмарков)

## Данные

см. `benchmarks/results.csv`

## Часть A: Сравнение топологий (mode=multi)

| topology | putRatio | threads | keySpace | totalOps | throughput (ops/sec) | avg (ms) | p50 (ms) | p75 (ms) | p95 (ms) | p99 (ms) |
|----------|----------|---------|----------|----------|----------------------|----------|----------|----------|----------|----------|
| mesh     | 0.8      | 16      | 10000    | 200000   | 4307                 | 3.71     | 2.97     | 3.89     | 6.13     | 19.77    |
| mesh     | 0.2      | 16      | 10000    | 200000   | 4770                 | 3.35     | 2.94     | 3.80     | 5.79     | 7.88     |
| ring     | 0.8      | 16      | 10000    | 200000   | 4279                 | 3.74     | 2.75     | 3.68     | 5.97     | 19.73    |
| ring     | 0.2      | 16      | 10000    | 200000   | 4861                 | 3.29     | 2.79     | 3.65     | 5.69     | 7.80     |
| star     | 0.8      | 16      | 10000    | 200000   | 4350                 | 3.68     | 2.66     | 3.61     | 5.89     | 18.86    |
| star     | 0.2      | 16      | 10000    | 200000   | 4759                 | 3.36     | 2.52     | 3.42     | 5.67     | 8.25     |

![Part A: Throughput by Topology](benchmarks/plots/part_a_throughput.png)

![Part A: Latency Percentiles by Topology](benchmarks/plots/part_a_latency.png)

### Анализ

Throughput у топологий сопоставим (~4300-4860 ops/sec) — бенчмарк меряет клиентскую сторону, а репликация идёт асинхронно в фоне. Read-heavy быстрее: GET не порождает репликацию. Ring чуть медленнее на записи (4279 ops/sec) из-за последовательной передачи по кольцу. p99 ~19-20 ms при write-heavy — хвостовая задержка от GC и TCP contention на localhost.

## Часть B: Влияние конфликтности (mode=multi, topology=mesh)

| putRatio | threads | keySpace | totalOps | throughput (ops/sec) | avg (ms) | p50 (ms) | p75 (ms) | p95 (ms) | p99 (ms) |
|----------|---------|----------|----------|----------------------|----------|----------|----------|----------|----------|
| 1.0      | 32      | 5        | 200000   | 4031                 | 7.93     | 3.79     | 5.51     | 8.75     | 41.92    |
| 1.0      | 32      | 10000    | 200000   | 3588                 | 8.85     | 3.03     | 4.77     | 9.54     | 48.64    |

![Part B: Conflict Impact](benchmarks/plots/part_b_conflict.png)

### Анализ

keySpace=5 даёт чуть выше throughput (4031 vs 3588) — меньше ключей, HashMap компактнее, лучше ложится в кэш. keySpace=10000 — выше p99 (48.6 vs 41.9 ms) из-за большего объёма хранилища и сериализации. p50 в обоих случаях низкий (3-4 ms), хвост раздувается от 32 потоков при 100% PUT. Конфликты при keySpace=5 разрешаются через LWW: больший lamport побеждает, при равенстве — по nodeId.

## Часть C: Single-leader vs Multi-leader

| mode   | topology | replMode | rf | threads | totalOps | throughput (ops/sec) | avg (ms) | p50 (ms) | p95 (ms) | p99 (ms) |
|--------|----------|----------|----|---------|----------|----------------------|----------|----------|----------|----------|
| single | -        | async    | 1  | 16      | 200000   | 3614                 | 4.42     | 2.11     | 6.97     | 21.95    |
| single | -        | sync     | 3  | 16      | 200000   | 3713                 | 4.31     | 2.14     | 6.39     | 20.29    |
| multi  | mesh     | -        | -  | 16      | 200000   | 4307                 | 3.71     | 2.97     | 6.13     | 19.77    |
| multi  | star     | -        | -  | 16      | 200000   | 4350                 | 3.68     | 2.66     | 5.89     | 18.86    |

![Part C: Single vs Multi comparison](benchmarks/plots/part_c_comparison.png)

### Анализ

Multi-leader на ~20% быстрее по throughput (4307-4350 vs 3614-3713 ops/sec) — запись распределена между 4 leader-ами. Single-leader выигрывает по p50 (2.11 vs 2.66-2.97 ms) — нет Lamport clock. Single sync RF=3 чуть быстрее async RF=1 — синхронная репликация лучше утилизирует TCP при 16 потоках.

## Графики из ДЗ 2

![throughput_vs_rf_write_heavy.png](benchmarks/plots/throughput_vs_rf_write_heavy.png)

![throughput_vs_rf_read_heavy.png](benchmarks/plots/throughput_vs_rf_read_heavy.png)

![p95_vs_rf_read_heavy.png](benchmarks/plots/p95_vs_rf_read_heavy.png)

![p95_vs_rf_write_heavy.png](benchmarks/plots/p95_vs_rf_write_heavy.png)

![RF=3 mode comparison](benchmarks/plots/rf3_mode_comparison.png)

## Выводы

- **Multi-leader** — throughput выше на ~20% (4 точки записи вместо одной), но появляются конфликты, разрешаемые через LWW.
- **Single-leader** — проще, ниже медианная задержка, но упирается в один узел на запись.
- **Mesh** — быстрое схождение (1 хоп), дорого по трафику (O(N) отправок).
- **Ring** — экономичен, но медленный (до N-1 хопов) и ломается при падении узла без `removeNode`.
- **Star** — 2 хопа, предсказуемый, но центр = bottleneck и single point of failure.
- **keySpace=5** — больше конфликтов, но LWW разрешает их детерминированно; keySpace=10000 — конфликтов почти нет, но выше overhead на хранение.
