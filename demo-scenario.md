# Demo Scenarios

## Подготовка

1) Собрать проект:
```bash
mvn clean package
```

2) Поднять 3 ноды (в отдельных терминалах):
```bash
JAR=target/ds_hw_2-1.0-SNAPSHOT-jar-with-dependencies.jar
java -jar $JAR node n1 127.0.0.1 9101
java -jar $JAR node n2 127.0.0.1 9102
java -jar $JAR node n3 127.0.0.1 9103
```

3) Запустить CLI:
```bash
java -jar $JAR cli
```

4) Зарегистрировать ноды в CLI:
```
addNode n1 127.0.0.1 9101
addNode n2 127.0.0.1 9102
addNode n3 127.0.0.1 9103
setLeader n1
```

---

## Сценарий 1: follower отклоняет запись

Отправляем `put` на follower `n2`:
```
put k1 v1 --target n2
```

**Ожидаемый результат:** `ERROR NOT_LEADER leaderNodeId=n1`

---

## Сценарий 2: async + lag + stale read

```
setReplication async
setRF 3
setReplicationDelayMs 500 900
put asyncKey value --target n1
```

Сразу читаем с follower:
```
get asyncKey --target n3
```
**Ожидаемо:** `NOT_FOUND` (данные ещё не доехали из-за задержки)

Ждём ~1-2 секунды, повторяем:
```
get asyncKey --target n3
```
**Ожидаемо:** `OK value=value` (данные доехали)

Сбрасываем задержку:
```
setReplicationDelayMs 0 0
```

---

## Сценарий 3: sync + RF

### 3a: RF=3, все 3 ноды живы — запись проходит

```
setReplication sync
setRF 3
put syncKey v1 --target n1
```
**Ожидаемо:** `OK` (лидер + 2 follower-а подтвердили)

### 3b: Останавливаем 1 follower, RF=2 — запись проходит

Остановить процесс `n3` (Ctrl+C в его терминале).

```
setRF 2
put syncKey v2 --target n1
```
**Ожидаемо:** `OK` (лидер + 1 оставшийся follower достаточно)

### 3c: RF=3 при 1 остановленном follower — запись НЕ проходит

```
setRF 3
put syncKey v3 --target n1
```
**Ожидаемо:** `ERROR NOT_ENOUGH_REPLICAS` (нужно 2 follower ACK, но жив только 1)

### 3d: Останавливаем 2 follower-а, RF>=2 — запись НЕ проходит

Остановить также процесс `n2` (Ctrl+C в его терминале).

```
setRF 2
put syncKey v4 --target n1
```
**Ожидаемо:** `ERROR NOT_ENOUGH_REPLICAS` (нужен 1 follower ACK, но live followers = 0)

Поднять обратно `n2` и `n3` для следующих сценариев.

---

## Сценарий 4: semi-sync — быстрое OK, догоняем в фоне

Поднять все 3 ноды, перерегистрировать если нужно.

```
setReplication semi-sync
setRF 3
setSemiSyncAcks 1
setReplicationDelayMs 400 800
put semiKey value --target n1
```
**Ожидаемо:** `OK` приходит быстро — после 1 ACK от быстрого follower.

Сразу проверяем медленный follower:
```
get semiKey --target n3
```
**Ожидаемо:** может вернуть `NOT_FOUND` (ещё не догнался)

Ждём ~1-2 секунды:
```
get semiKey --target n3
```
**Ожидаемо:** `OK value=value` (фоновая догонка завершилась)

Проверяем что значение есть на всех нодах:
```
dump --target n1
dump --target n2
dump --target n3
```

Сбрасываем задержку:
```
setReplicationDelayMs 0 0
```

---

## Сценарий 5: бенчмарк

```
setReplication sync
setRF 3
setReplicationDelayMs 0 0
benchmark 2000 16 0.8 --target n1 --client bench
```
**Ожидаемо:** результат выводится в консоль и добавляется строка в `benchmarks/results.csv`.
