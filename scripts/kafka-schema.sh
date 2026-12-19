#!/bin/sh
set -eu
if [ "$1" = create ]; then
    docker compose --env-file .env.local exec -T energosbyt_kafka kafka-topics --bootstrap-server localhost:9092 --create --if-not-exists --topic streamer_progress --partitions 1 --replication-factor 1 --config cleanup.policy=compact
else
    docker compose --env-file .env.local exec -T energosbyt_kafka kafka-topics --bootstrap-server localhost:9092 --delete --if-exists --topic streamer_progress
fi
for shard in 1 2 3; do
    node=energosbyt_ch$((shard * 2 - 1))
    for stream in gauges payments; do
        topic="${stream}_shard$shard"
        if [ "$1" = create ]; then
            docker compose --env-file .env.local exec -T energosbyt_kafka kafka-topics --bootstrap-server localhost:9092 --create --if-not-exists --topic "$topic" --partitions 1 --replication-factor 1
            sed "s/SHARD/$shard/g" "sql/kafka-$stream.sql" | ./scripts/clickhouse.sh "$node" energosbyt --multiquery
        else
            docker compose --env-file .env.local exec -T energosbyt_kafka kafka-topics --bootstrap-server localhost:9092 --delete --if-exists --topic "$topic"
            group="clickhouse_$topic"
            attempts=0
            while :; do
                groups=$(docker compose --env-file .env.local exec -T energosbyt_kafka kafka-consumer-groups --bootstrap-server localhost:9092 --list)
                if ! printf '%s\n' "$groups" | grep -Fxq "$group"; then
                    break
                fi
                if [ "$attempts" -ge 20 ]; then
                    printf 'Consumer group still exists: %s\n' "$group" >&2
                    exit 1
                fi
                docker compose --env-file .env.local exec -T energosbyt_kafka kafka-consumer-groups --bootstrap-server localhost:9092 --delete --group "$group"
                attempts=$((attempts + 1))
            done
        fi
    done
done
