set -e

JAR="target/ds_hw_2-1.0-SNAPSHOT-jar-with-dependencies.jar"
OPS=5000
THREADS=16

java -jar "$JAR" cli <<'EOF'
addNode n1 127.0.0.1 9101
addNode n2 127.0.0.1 9102
addNode n3 127.0.0.1 9103
setLeader n1

setReplication async
setRF 1
setReplicationDelayMs 950 999
benchmark 5000 16 0.8 --target n1 --client bench-async-rf1-pr0.8
benchmark 5000 16 0.2 --target n1 --client bench-async-rf1-pr0.2

setRF 2
benchmark 5000 16 0.8 --target n1 --client bench-async-rf2-pr0.8
benchmark 5000 16 0.2 --target n1 --client bench-async-rf2-pr0.2

setRF 3
benchmark 5000 16 0.8 --target n1 --client bench-async-rf3-pr0.8
benchmark 5000 16 0.2 --target n1 --client bench-async-rf3-pr0.2

setReplication sync
setRF 1
benchmark 5000 16 0.8 --target n1 --client bench-sync-rf1-pr0.8
benchmark 5000 16 0.2 --target n1 --client bench-sync-rf1-pr0.2

setRF 2
benchmark 5000 16 0.8 --target n1 --client bench-sync-rf2-pr0.8
benchmark 5000 16 0.2 --target n1 --client bench-sync-rf2-pr0.2

setRF 3
benchmark 5000 16 0.8 --target n1 --client bench-sync-rf3-pr0.8
benchmark 5000 16 0.2 --target n1 --client bench-sync-rf3-pr0.2

setReplication async
setRF 3
benchmark 5000 16 0.8 --target n1 --client bench-B-async-rf3-pr0.8
benchmark 5000 16 0.2 --target n1 --client bench-B-async-rf3-pr0.2

setReplication semi-sync
setRF 3
setSemiSyncAcks 1
benchmark 5000 16 0.8 --target n1 --client bench-B-semi-rf3-k1-pr0.8
benchmark 5000 16 0.2 --target n1 --client bench-B-semi-rf3-k1-pr0.2

setReplication sync
setRF 3
benchmark 5000 16 0.8 --target n1 --client bench-B-sync-rf3-pr0.8
benchmark 5000 16 0.2 --target n1 --client bench-B-sync-rf3-pr0.2

exit
EOF

