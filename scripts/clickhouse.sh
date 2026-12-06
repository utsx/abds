#!/bin/sh
set -eu
node=$1
shift
exec docker compose --env-file .env.local exec -T "$node" sh -c '
    exec clickhouse-client --user "$CLICKHOUSE_USER" --password "$CLICKHOUSE_PASSWORD" --database "$@"
' clickhouse-client "$@"
