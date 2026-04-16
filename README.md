# Distributed KV Store — Leaderless / Multi-Leader / Single-Leader Replication

## Сборка и запуск

```bash
mvn clean package
```

### Запуск узлов

```bash
JAR=target/ds_hw_2-1.0-SNAPSHOT-jar-with-dependencies.jar

# 10 узлов (каждый в отдельном терминале)
java -jar $JAR node n01 127.0.0.1 9101
java -jar $JAR node n02 127.0.0.1 9102
# ... и так далее до n10 на порту 9110
```

### Запуск CLI

```bash
java -jar $JAR cli
```

Включение логов на узлах:
```bash
NODE_LOG_ENABLED=true NODE_LOG_LEVEL=DEBUG java -jar $JAR node n01 127.0.0.1 9101
```

## Архитектура

### Процессы

1. **Node** — узел key-value хранилища (TCP-сервер)
2. **CLI / Cluster Controller** — управление кластером и отправка запросов

### Режимы работы

- **`single`** — single-leader из ДЗ №2 (один leader, остальные followers, async/sync/semi-sync)
- **`multi`** — multi-leader (4 leader-узла + 6 follower-узлов, eventual consistency)

### Модули

```
src/main/kotlin/
├── Starter.kt                  # Точка входа
├── cluster/
│   ├── ClusterNode.kt          # Описание узла
│   ├── ClusterMode.kt          # SINGLE / MULTI
│   ├── ReplicationMode.kt      # ASYNC / SYNC / SEMI_SYNC
│   └── Topology.kt             # MESH / RING / STAR
├── node/
│   ├── NodeServer.kt           # TCP-сервер узла
│   ├── LocalKvRequestHandler.kt # Обработка запросов, LWW, Lamport
│   ├── ClusterStateValidator.kt # Валидация конфигурации кластера
│   ├── VersionedValue.kt       # Значение с версией (value, lamport, nodeId)
│   ├── topology/
│   │   ├── TopologyStrategy.kt        # Интерфейс стратегии топологии
│   │   ├── MeshTopologyStrategy.kt    # Mesh: leader -> все остальные
│   │   ├── RingTopologyStrategy.kt    # Ring: следующий сосед в кольце
│   │   └── StarTopologyStrategy.kt    # Star: через центральный узел
│   └── replication/
│       ├── ReplicationStrategy.kt       # Стратегии single-leader
│       └── FollowerReplicationService.kt # Отправка REPL_PUT
├── cli/
│   ├── CommandProvider.kt       # Маршрутизация команд
│   ├── command/                 # CLI-команды
│   └── service/
│       ├── ClusterCommandPrintService.kt # Управление состоянием кластера
│       ├── NodeClientCommandService.kt   # Отправка запросов к нодам
│       └── BenchmarkCommandService.kt    # Бенчмарки
├── protocol/
│   └── WireFormat.kt            # JSON Lines кодек
└── network/
    └── TcpLineClient.kt         # TCP-клиент
```

## Протокол

**Транспорт:** TCP, JSON Lines (один JSON-объект на строку).

### Клиентские запросы

- `CLIENT_PUT` — запись ключа (поля: `requestId`, `clientId`, `key`, `value`)
- `CLIENT_GET` — чтение ключа (поля: `requestId`, `clientId`, `key`)
- `CLIENT_DUMP` — дамп всего хранилища

### Репликационные сообщения

#### REPL_PUT

```json
{
  "type": "REPL_PUT",
  "operationId": "uuid",
  "originNodeId": "node-that-created-op",
  "sourceNodeId": "node-that-sent-this-message",
  "key": "mykey",
  "value": "myvalue",
  "version": { "lamport": 42, "nodeId": "n01" }
}
```

#### REPL_ACK

```json
{
  "type": "REPL_ACK",
  "operationId": "uuid",
  "fromNodeId": "n02",
  "status": "OK"
}
```

### CLUSTER_UPDATE

Включает: `mode`, `topology`, `leaderNodeId`, `leaderNodeIds`, `starCenterId`, `replicationMode`, `replicationFactor`, `semiSyncAcks`, `minReplicationDelayMs`, `maxReplicationDelayMs`, `nodes`.

## Lamport Clock

Каждый узел хранит локальный счётчик `lamportCounter: AtomicLong`.

**При локальном PUT (leader):**
```
L := L + 1
version := (L, selfNodeId)
```

**При получении REPL_PUT с версией (remoteLamport, remoteNodeId):**
```
L := max(L, remoteLamport) + 1
```
В хранилище сохраняется именно пришедшая версия, а не новая локальная.

## Правило сравнения версий (LWW)

```
version = (lamport, nodeId)

(l1, n1) > (l2, n2) если:
  l1 > l2
  или (l1 == l2 && n1 > n2)   // lexicographic tie-break
```

При применении входящей версии:
- Ключа нет → сохранить
- `incoming.version > local.version` → заменить
- Иначе → проигнорировать

## Топологии

### Mesh
Leader после PUT рассылает `REPL_PUT` **всем остальным узлам** напрямую. Остальные узлы не форвардят.
- Плюс: быстрое схождение (1 хоп)
- Минус: N-1 отправок на каждый PUT

### Ring
Узлы образуют кольцо (порядок по сортировке `nodeId`). Каждый узел пересылает обновление следующему соседу.
- Плюс: экономично по трафику (1 отправка на хоп)
- Минус: до N-1 хопов, чувствителен к разрыву

### Star
Центральный узел (`setStarCenter <nodeId>`) является хабом. Нецентральный узел отправляет только в центр, центр рассылает всем остальным.
- Плюс: предсказуемые 2 хопа
- Минус: центр — bottleneck и single point of failure

## Задержка репликации

```
setReplicationDelayMs <min> <max>
```
Задержка применяется **перед обработкой** входящего `REPL_PUT` на приёмнике.

## CLI-команды

### Управление кластером
- `addNode <nodeId> <host> <port>`
- `removeNode <nodeId>`
- `listNodes`
- `setLeader <nodeId>` (single mode)
- `setMode single|multi`
- `setTopology mesh|ring|star`
- `setStarCenter <nodeId>`
- `setReplication async|semi-sync|sync` (single mode)
- `setRF <int>` (single mode)
- `setSemiSyncAcks <int>` (single mode, semi-sync)
- `setReplicationDelayMs <min> <max>`

### Пользовательские команды
- `put <key> <value> [--target <nodeId>] [--client <clientId>]`
- `get <key> [--target <nodeId>] [--client <clientId>]`
- `dump [--target <nodeId>]`

### Отладочные команды
- `getAll <key>` — GET со всех узлов (value + version)
- `clusterDump` — DUMP всех узлов

### Бенчмарки
- `benchmark <totalOps> <threads> <putRatio> [<keySpace>] [--target <nodeId>] [--client <clientId>]`

Результаты сохраняются в `benchmarks/results.csv`.

## Leaderless Mode (HW4)

### Архитектура

В leaderless-режиме **нет фиксированного лидера**. Любой узел (home-реплика или spare) может принять запрос и стать **координатором**.

**Фиксированная модель кластера:** 7 узлов = 5 home-реплик + 2 spare-узла. Все ключи реплицируются на одни и те же 5 home-реплик (без consistent hashing).

### Quorum-модель

- `N = 5` (фиксировано)
- `W` и `R` конфигурируются через CLI (`setQuorum <W> <R>`)
- Обязательно: `W + R > 5`, `1 <= W <= 5`, `1 <= R <= 5`

### Write Path (Strict Quorum)

1. Координатор инкрементирует Lamport clock
2. Создаёт `operationId` и `version = (lamport, nodeId)`
3. Рассылает `REPL_WRITE` всем 5 home-репликам
4. Ждёт W подтверждений от home-реплик
5. При нехватке ACK: `NOT_ENOUGH_REPLICAS`

### Sloppy Quorum (только для записи)

Если в режиме `sloppy` не набрано W ack от home-реплик:
1. Координатор дополнительно отправляет запись на spare-узлы
2. Spare-узлы сохраняют данные как **HintRecord** (не в основной store)
3. ACK от spare-узлов засчитываются в W

### Hinted Handoff

- `runHintedHandoff [--target <nodeId>]` — доставка hints с spare-узла на home-реплику
- После успешной доставки hint удаляется
- Hints не участвуют в чтении и не включаются в Merkle tree

### Read Path + Async Read-Repair

1. Координатор отправляет `READ_QUERY` всем 5 home-репликам
2. Ждёт R ответов, выбирает запись с максимальной версией
3. Возвращает клиенту
4. Асинхронно исправляет stale home-реплики (read-repair)

### Merkle Tree и Anti-Entropy

- 16 бакетов, `bucket = abs(hash(key)) % 16`
- SHA-256 хэш для каждого бакета (записи отсортированы по key)
- `showMerkleRoot <nodeId>` — показать root hash
- `runAntiEntropyCluster` — cluster-wide anti-entropy по home-репликам
- Дерево строится только по основному store (без hints)

### Recovery после потери данных

- `wipeNodeData <nodeId>` — очистить все данные узла
- `runAntiEntropyCluster` — восстановить wiped home-реплику через Merkle-based diff

### Модули leaderless

```
node/leaderless/
├── LeaderlessWriteCoordinator.kt   # Координация quorum-записи
├── LeaderlessReadCoordinator.kt    # Координация quorum-чтения + read-repair
├── LeaderlessReplicationService.kt # Отправка REPL_WRITE/READ_QUERY
├── HintStore.kt                    # In-memory хранилище hints
├── MerkleTree.kt                   # 16-бакетное Merkle-дерево (SHA-256)
└── LeaderlessMetrics.kt            # Метрики (staleReads, readRepairs, hints, ...)
```

### CLI-команды leaderless

- `setHomeReplicas <id1> <id2> <id3> <id4> <id5>`
- `setSpareNodes <id1> <id2>`
- `setQuorum <W> <R>` (W+R>5)
- `setWriteQuorumMode strict|sloppy`
- `dumpHints [--target <nodeId>]`
- `runHintedHandoff [--target <nodeId>]`
- `showMerkleRoot <nodeId>`
- `wipeNodeData <nodeId>`
- `runAntiEntropyCluster`

### Протокол leaderless

**Write:** `REPL_WRITE` / `REPL_WRITE_ACK`
**Read:** `READ_QUERY` / `READ_RESPONSE`
**Handoff:** `HINTED_HANDOFF_TRANSFER` / `HINTED_HANDOFF_ACK`
**Merkle:** `MERKLE_ROOT_REQUEST/RESPONSE`, `MERKLE_DIFF_REQUEST/RESPONSE`, `MERKLE_RECORDS_TRANSFER/ACK`

## Запуск бенчмарков

См. `demo-scenario.md`, раздел "Бенчмарки".
