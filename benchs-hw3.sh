#!/usr/bin/env bash
set -e

JAR="target/ds_hw_2-1.0-SNAPSHOT-jar-with-dependencies.jar"
OPS=200000
CSV="benchmarks/results.csv"

rm -f "$CSV"

pkill -f "ds_hw_2.*node" 2>/dev/null || true
sleep 1

echo "=== Starting 10 nodes ==="
for i in $(seq 1 10); do
    PORT=$((9100 + i))
    java -jar "$JAR" node "n$i" 127.0.0.1 "$PORT" &
    echo "Started node n$i on port $PORT (pid $!)"
done
sleep 2

echo ""
echo "=== Part A: Topology comparison (mode=multi) ==="
echo "=== Part B: Conflict impact ==="
echo "=== Part C: Single vs Multi ==="
echo ""

java -jar "$JAR" cli <<'EOF'

addNode n1 127.0.0.1 9101
addNode n2 127.0.0.1 9102
addNode n3 127.0.0.1 9103
addNode n4 127.0.0.1 9104
addNode n5 127.0.0.1 9105
addNode n6 127.0.0.1 9106
addNode n7 127.0.0.1 9107
addNode n8 127.0.0.1 9108
addNode n9 127.0.0.1 9109
addNode n10 127.0.0.1 9110
listNodes

setReplicationDelayMs 0 0

setMode multi
setTopology mesh

benchmark 200000 16 0.8 10000 --target n1 --client A-mesh-wr
benchmark 200000 16 0.2 10000 --target n1 --client A-mesh-rd

setTopology ring
benchmark 200000 16 0.8 10000 --target n1 --client A-ring-wr
benchmark 200000 16 0.2 10000 --target n1 --client A-ring-rd

setTopology star
setStarCenter n1
benchmark 200000 16 0.8 10000 --target n1 --client A-star-wr
benchmark 200000 16 0.2 10000 --target n1 --client A-star-rd

setTopology mesh
benchmark 200000 32 1.0 5 --target n1 --client B-conflict-small
benchmark 200000 32 1.0 10000 --target n1 --client B-conflict-large

setMode single
setLeader n1
setReplication async
setRF 1
benchmark 200000 16 0.8 10000 --target n1 --client C-single-async-rf1

setReplication sync
setRF 3
benchmark 200000 16 0.8 10000 --target n1 --client C-single-sync-rf3

setMode multi
setTopology mesh
benchmark 200000 16 0.8 10000 --target n1 --client C-multi-mesh

setTopology star
setStarCenter n1
benchmark 200000 16 0.8 10000 --target n1 --client C-multi-star

exit
EOF

echo ""
echo "=== Benchmarks complete ==="
echo "Results: $CSV"

pkill -f "ds_hw_2.*node" 2>/dev/null || true
echo "All nodes stopped"
