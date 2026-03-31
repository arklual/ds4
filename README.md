# Distributed KV Store — Multi-Leader Replication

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

## Запуск бенчмарков

См. `demo-scenario.md`, раздел "Бенчмарки".
