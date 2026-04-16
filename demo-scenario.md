# Demo Scenarios

## Подготовка

Поднять 7 нод и CLI:
```bash
JAR=target/ds_hw_2-1.0-SNAPSHOT-jar-with-dependencies.jar
for i in 1 2 3 4 5 6 7; do java -jar $JAR node n0$i 127.0.0.1 $((9100+i)) & done
java -jar $JAR cli
```

Настроить кластер:
```
addNode n01 127.0.0.1 9101
addNode n02 127.0.0.1 9102
addNode n03 127.0.0.1 9103
addNode n04 127.0.0.1 9104
addNode n05 127.0.0.1 9105
addNode n06 127.0.0.1 9106
addNode n07 127.0.0.1 9107
setMode leaderless
setHomeReplicas n01 n02 n03 n04 n05
setSpareNodes n06 n07
```

---

## Сценарий 1 (HW4): strict quorum и stale read

```
setQuorum 3 3
setWriteQuorumMode strict
setReplicationDelayMs 2000 3000

put key1 value1 --target n01
getAll key1
```
**Ожидаемо:** часть home-реплик ещё не получила данные (stale из-за задержки).

```
get key1 --target n02
```
**Ожидаемо:** координатор опрашивает R=3 реплик, выбирает новейшую версию, возвращает `value1`. Запускается async read-repair.

Подождать 5 секунд:
```
getAll key1
```
**Ожидаемо:** все home-реплики показывают `value1` (after read-repair + replication).

```
setReplicationDelayMs 0 0
```

---

## Сценарий 2 (HW4): sloppy quorum + hinted handoff

Остановить n05 (Ctrl+C или kill).

```
setQuorum 4 2
setWriteQuorumMode sloppy

put hint-key hint-value --target n01

dumpHints --target n06
dumpHints --target n07
```
**Ожидаемо:** hints на spare-нодах с `intendedHomeNodeId=n05`.

Перезапустить n05:
```bash
java -jar $JAR node n05 127.0.0.1 9105 &
```

Обновить конфигурацию и доставить hints:
```
setQuorum 4 2
runHintedHandoff --target n06
runHintedHandoff --target n07
dumpHints --target n06
dumpHints --target n07
dump --target n05
```
**Ожидаемо:** hints доставлены на n05, spare-ноды пустые.

---

## Сценарий 3 (HW4): cluster-wide anti-entropy

```
setQuorum 3 3
setWriteQuorumMode strict
setReplicationDelayMs 2000 3000

put ae-key1 val1 --target n01
put ae-key2 val2 --target n02
put ae-key3 val3 --target n03

setReplicationDelayMs 0 0
```

Проверить Merkle root:
```
showMerkleRoot n01
showMerkleRoot n02
showMerkleRoot n03
showMerkleRoot n04
showMerkleRoot n05
```
**Ожидаемо:** root hash может различаться из-за задержки.

```
runAntiEntropyCluster

showMerkleRoot n01
showMerkleRoot n02
showMerkleRoot n03
showMerkleRoot n04
showMerkleRoot n05
```
**Ожидаемо:** все root hash совпадают.

---

## Сценарий 4 (HW4): восстановление wiped home-реплики

```
setQuorum 3 3
setWriteQuorumMode strict

put wipe-key1 wipe-val1 --target n01
put wipe-key2 wipe-val2 --target n02
put wipe-key3 wipe-val3 --target n03

showMerkleRoot n03
dump --target n03

wipeNodeData n03

showMerkleRoot n03
dump --target n03
```
**Ожидаемо:** после wipe n03 пустая, другой Merkle root.

```
runAntiEntropyCluster

showMerkleRoot n03
dump --target n03
```
**Ожидаемо:** n03 восстановлена через Merkle-based anti-entropy.

---

## Сценарий 5 (HW4): smoke-check старых режимов

### Single mode:
```
setMode single
setLeader n01
setReplication async

put single-key single-val --target n01
get single-key --target n01
```
**Ожидаемо:** PUT и GET работают в single mode.

### Multi mode:
```
setMode multi
setTopology mesh

put multi-key multi-val --target n01
getAll multi-key
```
**Ожидаемо:** PUT и GET работают в multi mode.

### Возврат в leaderless:
```
setMode leaderless
```

---

## Бенчмарки HW4

### Часть A: сравнение quorum-конфигураций (strict)
```
setMode leaderless
setHomeReplicas n01 n02 n03 n04 n05
setSpareNodes n06 n07
setWriteQuorumMode strict
setReplicationDelayMs 0 0

setQuorum 3 3
benchmark 10000 8 0.8 1000
benchmark 10000 8 0.2 1000

setQuorum 4 2
benchmark 10000 8 0.8 1000
benchmark 10000 8 0.2 1000

setQuorum 5 1
benchmark 10000 8 0.8 1000
benchmark 10000 8 0.2 1000
```

### Часть B: strict vs sloppy при отказе home-реплики
Остановить n05, затем:
```
setQuorum 3 3
setWriteQuorumMode strict
benchmark 10000 8 0.8 1000

setWriteQuorumMode sloppy
benchmark 10000 8 0.8 1000
```

### Часть C: recovery benchmark
```
setQuorum 3 3
setWriteQuorumMode strict

put bench-key-0 v0 --target n01
put bench-key-1 v1 --target n02
put bench-key-2 v2 --target n03

wipeNodeData n03
runAntiEntropyCluster
```
