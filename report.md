# Benchmark Report
## HW4: Leaderless Replication Benchmarks

Кластер: 7 узлов (5 home-реплик `n01..n05` + 2 spare `n06`, `n07`), `delay = 0`, одно-поточный клиент, `keySpace = 100`, `ops = 300`. Данные в `benchmarks/results.csv`, графики генерируются `benchmarks/plot_hw4.py`.

### Часть A: Сравнение quorum-конфигураций (strict mode)

6 обязательных прогонов: 3 пары `(W, R)` × 2 workload.

| W | R | Workload | Ops | Throughput (ops/s) | Avg (ms) | p50 (ms) | p95 (ms) | p99 (ms) |
|---|---|----------|-----|--------------------:|----------:|----------:|----------:|----------:|
| 3 | 3 | write-heavy (0.8) | 300 | 896.3  | 1.10 | 1.03 | 1.47 | 2.12 |
| 3 | 3 | read-heavy (0.2)  | 300 | 942.9  | 1.05 | 1.03 | 1.22 | 2.03 |
| 4 | 2 | write-heavy (0.8) | 300 | 998.0  | 0.98 | 0.97 | 1.15 | 1.24 |
| 4 | 2 | read-heavy (0.2)  | 300 | 954.7  | 1.04 | 1.00 | 1.23 | 1.80 |
| 5 | 1 | write-heavy (0.8) | 300 | 1006.7 | 0.97 | 0.95 | 1.17 | 1.30 |
| 5 | 1 | read-heavy (0.2)  | 300 | 995.1  | 0.99 | 0.98 | 1.14 | 1.23 |

![Part A: Throughput by Quorum Config](benchmarks/plots/hw4_part_a_throughput.png)

![Part A: Latency by Quorum Config (write-heavy)](benchmarks/plots/hw4_part_a_latency.png)

#### Анализ

Меньший `W` (и `R`) — меньше хвост латентности (p99 2.12 → 1.24 ms), быстрее happy-path, но хрупче: `(5,1)` ломается при падении одной home-реплики. `(4,2)` — сбалансированная середина.

---

### Часть B: Strict vs Sloppy при отказе home-реплик

Расширенный сценарий относительно спеки (`W=3`, 1 нода упала → strict и sloppy по факту неразличимы, т.к. 4 живых home уже покрывают `W=3`). Чтобы получить ненулевой signal, используем более жёсткий профиль: **`W=4`, падают 2 home-реплики (n04, n05)**. Остаются 3 home-реплики и 2 spare.

| Mode    | Ops | Throughput (ops/s) | Avg (ms) | p95 (ms) | Errors | Error rate |
|---------|----:|--------------------:|---------:|---------:|-------:|-----------:|
| strict  | 300 | 1.18 | 848.6 | 1507.8 | 254 | 84.7% |
| sloppy  | 100 | 1.33 | 754.3 | 1509.4 |  33 | 33.0% |

![Part B: Strict vs Sloppy (W=4, 2 home down)](benchmarks/plots/hw4_part_b_strict_vs_sloppy.png)

#### Анализ

Strict при нехватке home всегда таймаутит (3 alive < W=4). Sloppy после таймаута фолбэчит на spare с `intendedHomeNodeId` — error rate 33% против 85%. `dumpHints` показывает 100+ hints `...->n04`; после `runHintedHandoff` они уезжают на восстановленную home-реплику.

---

### Часть C: Recovery wiped-ноды через Merkle-based anti-entropy

Сценарий: положили 10 ключей через strict quorum, сняли Merkle root со всех 5 home-реплик, сделали `wipeNodeData n03`, запустили `runAntiEntropyCluster` и проверили, что n03 восстановилась.

| Шаг | n01 root | n02 root | n03 root | n04 root | n05 root | Комментарий |
|-----|----------|----------|----------|----------|----------|--------|
| Before wipe | `f963c87e…` | `f963c87e…` | `f963c87e…` | `c000909c…` | `c000909c…` | 3 реплики сошлись по 10 «свежим» ключам + остаточные `bench-key-*` из прошлых прогонов; n04/n05 догоняют асинхронно и пока отстают |
| After `wipeNodeData n03` | `f963c87e…` | `f963c87e…` | `ce47b6a1…` | `c000909c…` | `c000909c…` | root n03 = SHA-256 по 16 пустым бакетам |
| After `runAntiEntropyCluster` | `f963c87e…` | `f963c87e…` | `f963c87e…` | `f963c87e…` | `f963c87e…` | все 5 home-реплик сошлись |

Anti-entropy pass отсинхронил:

| Пара | Direction | Applied records |
|------|-----------|----------------:|
| n01 ↔ n03 | n01 → n03 | 60 |
| n01 ↔ n04 | n01 → n04 | 50 |
| n01 ↔ n05 | n01 → n05 | 50 |
| **Total** | | **160** |

После anti-entropy `get key-1 --target n03` вернул `value=value-1 lamport=2036 versionNodeId=n01` — запись действительно восстановлена, а не просто выровнен корень хэша.

![Part C: Merkle Root Evolution During Recovery](benchmarks/plots/hw4_part_c_recovery.png)

#### Анализ

Merkle-дифф шлёт только «грязные» бакеты (O(diff), не O(N)). Read-repair чинит только читаемые ключи, поэтому после `wipeNodeData` без anti-entropy нода осталась бы пустой навсегда.

---

## Выводы (все ДЗ)
- **Leaderless** — любой узел координатор, но каждая операция требует quorum (W или R ack). Trade-off через W/R.
- **Sloppy quorum** — повышает доступность записи при отказах, но добавляет latency и требует hinted handoff для eventual convergence.
- **Anti-entropy + Merkle tree** — единственный способ гарантированно синхронизировать данные между репликами, включая восстановление после полной потери данных.
