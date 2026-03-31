# Demo Scenarios

## Подготовка

1) Собрать проект:
```bash
mvn clean package
```

2) Поднять 10 нод (в отдельных терминалах):
```bash
JAR=target/ds_hw_2-1.0-SNAPSHOT-jar-with-dependencies.jar
java -jar $JAR node n01 127.0.0.1 9101
java -jar $JAR node n02 127.0.0.1 9102
java -jar $JAR node n03 127.0.0.1 9103
java -jar $JAR node n04 127.0.0.1 9104
java -jar $JAR node n05 127.0.0.1 9105
java -jar $JAR node n06 127.0.0.1 9106
java -jar $JAR node n07 127.0.0.1 9107
java -jar $JAR node n08 127.0.0.1 9108
java -jar $JAR node n09 127.0.0.1 9109
java -jar $JAR node n10 127.0.0.1 9110
```

3) Запустить CLI:
```bash
java -jar $JAR cli
```

4) Зарегистрировать все ноды:
```
addNode n01 127.0.0.1 9101
addNode n02 127.0.0.1 9102
addNode n03 127.0.0.1 9103
addNode n04 127.0.0.1 9104
addNode n05 127.0.0.1 9105
addNode n06 127.0.0.1 9106
addNode n07 127.0.0.1 9107
addNode n08 127.0.0.1 9108
addNode n09 127.0.0.1 9109
addNode n10 127.0.0.1 9110
```

5) Переключить в multi-leader режим:
```
setMode multi
```

6) Проверить состояние:
```
listNodes
```
**Ожидаемо:** n01, n02, n03, n04 — leader; n05..n10 — follower.

---

## Сценарий 1: конфликт на одном ключе

### 1a: Конкурентные PUT на двух разных leader

Ставим большую задержку, чтобы успеть увидеть расхождение до схождения:
```
setTopology mesh
setReplicationDelayMs 5000 10000
```

Пишем на два разных leader-узла один и тот же ключ:
```
put conflict-key valueA --target n01
put conflict-key valueB --target n02
```

Сразу после записи проверяем расхождение:
```
getAll conflict-key
```
**Ожидаемо:** n01 видит `valueA`, n02 видит `valueB`, остальные ноды — `NOT_FOUND` (репликация ещё не завершилась из-за задержки 5-10 секунд).

### 1b: Схождение по LWW

Ждём 15-20 секунд (пока репликация завершится), затем:
```
getAll conflict-key
```
**Ожидаемо:** все ноды видят одно и то же значение — `valueB`. Оба leader-а записали с `lamport=1`, поэтому tie-break по `nodeId`: `n02 > n01` → побеждает `(1, n02)` → `valueB`.

Сбрасываем задержку:
```
setReplicationDelayMs 0 0
```

---

## Сценарий 2: replication lag и stale read

```
setTopology mesh
setReplicationDelayMs 5000 10000
```

Пишем на leader:
```
put lag-key fresh-value --target n01
```

Сразу читаем с follower:
```
get lag-key --target n07
```
**Ожидаемо:** `NOT_FOUND` (данные ещё не доехали из-за задержки 5-10 секунд).

Ждём 15 секунд, повторяем:
```
get lag-key --target n07
```
**Ожидаемо:** `value=fresh-value` (данные доехали).

Проверяем схождение:
```
getAll lag-key
```

Сбрасываем задержку:
```
setReplicationDelayMs 0 0
```

---

## Сценарий 3: mesh vs ring

### 3a: Mesh — быстрое схождение

```
setTopology mesh
setReplicationDelayMs 200 400
put mesh-key meshValue --target n01
```

Ждём 1 секунду:
```
getAll mesh-key
```
**Ожидаемо:** большинство/все ноды уже имеют значение (leader отправляет всем напрямую).

### 3b: Ring — медленное схождение

```
setTopology ring
put ring-key ringValue --target n01
```

Ждём 1 секунду:
```
getAll ring-key
```
**Ожидаемо:** только несколько ближайших нод в кольце получили значение, дальние ещё ждут.

Ждём 5-10 секунд:
```
getAll ring-key
```
**Ожидаемо:** все ноды получили значение, но медленнее, чем mesh.

Сбрасываем задержку:
```
setReplicationDelayMs 0 0
```

---

## Сценарий 4: star как bottleneck / single point of failure

### 4a: Star нормально работает

```
setTopology star
setStarCenter n03
setReplicationDelayMs 0 0
put star-key starValue --target n01
```

Ждём 1 секунду:
```
getAll star-key
```
**Ожидаемо:** все ноды видят значение (n01 -> n03 (center) -> all).

### 4b: Остановка star center

Остановить процесс `n03` (Ctrl+C в его терминале).

```
put star-key2 starValue2 --target n01
```

Ждём 2-3 секунды:
```
getAll star-key2
```
**Ожидаемо:** только n01 видит `starValue2`, остальные ноды не получили обновление, потому что center (n03) мёртв.

Поднять обратно `n03` для следующих сценариев:
```bash
java -jar $JAR node n03 127.0.0.1 9103
```
Перерегистрировать:
```
removeNode n03
addNode n03 127.0.0.1 9103
setStarCenter n03
```

---

## Сценарий 5: ring ломается при падении узла без removeNode

```
setTopology ring
setReplicationDelayMs 200 400
```

Проверяем порядок в кольце (по сортировке nodeId):
n01 -> n02 -> n03 -> n04 -> n05 -> n06 -> n07 -> n08 -> n09 -> n10 -> n01

Остановить `n05` (Ctrl+C), но **НЕ** делать `removeNode`.

```
put ring-break-key breakValue --target n01
```

Ждём 10 секунд:
```
getAll ring-break-key
```
**Ожидаемо:** ноды n01..n04 видят значение (кольцо проходит n01->n02->n03->n04->n05, n05 мёртв — цепочка обрывается). Ноды n06..n10 не получили обновление.

Чиним кольцо — удаляем мёртвую ноду:
```
removeNode n05
```

Пишем заново:
```
put ring-break-key breakValue2 --target n01
```

Ждём 10 секунд:
```
getAll ring-break-key
```
**Ожидаемо:** все живые ноды видят `breakValue2` (кольцо восстановилось).

Сбрасываем задержку:
```
setReplicationDelayMs 0 0
```

Восстанавливаем n05:
```bash
java -jar $JAR node n05 127.0.0.1 9105
```
```
addNode n05 127.0.0.1 9105
```

---

## Сценарий 6: follower отклоняет запись в multi-mode

```
put reject-key rejectValue --target n07
```
**Ожидаемо:** `ERROR NOT_LEADER_FOR_WRITE leaderNodeId=n01`

---

## Бенчмарки

### Часть A: сравнение топологий

```
setMode multi
setReplicationDelayMs 0 0

setTopology mesh
benchmark 200000 16 0.8 10000
benchmark 200000 16 0.2 10000

setTopology ring
benchmark 200000 16 0.8 10000
benchmark 200000 16 0.2 10000

setTopology star
setStarCenter n03
benchmark 200000 16 0.8 10000
benchmark 200000 16 0.2 10000
```

### Часть B: влияние конфликтности

```
setTopology mesh
benchmark 200000 32 1.0 5
benchmark 200000 32 1.0 10000
```

### Часть C: single vs multi

```
setMode single
setLeader n01
setReplication async
setRF 1
benchmark 200000 16 0.8 10000

setReplication sync
setRF 3
benchmark 200000 16 0.8 10000

setMode multi
setTopology mesh
benchmark 200000 16 0.8 10000

setTopology star
setStarCenter n03
benchmark 200000 16 0.8 10000
```
