#!/bin/sh
set -eu

snapshot=$(mktemp -d)
trap 'rm -rf "$snapshot"' EXIT

query() {
    ./scripts/clickhouse.sh energosbyt_ch1 energosbyt --query "$1"
}

for table in "$@"; do
    file="$snapshot/$table.csv"
    cp "data/$table.csv" "$file"
    structure=$(query "SELECT arrayStringConcat(groupArray(concat(name, ' ', type)), ', ') FROM
        (SELECT name, type FROM system.columns WHERE database = currentDatabase() AND table = '$table' ORDER BY position)")
    rows=$(./scripts/clickhouse.sh energosbyt_ch1 energosbyt --input_format_csv_detect_header=0 \
        --external --file - --format CSV --structure "$structure" --name incoming \
        --query 'SELECT count() FROM incoming' < "$file")
    case "$table" in
        dim_realty|dim_users) test "$rows" -eq 1000 ;;
        dim_gauges|fact_gauge_bindings) test "$rows" -ge 1000 ;;
        dim_tariffs) test "$rows" -ge 2 ;;
        fact_invoice) test "$rows" -eq 36000 ;;
    esac || {
        echo "Unexpected row count in $table.csv: $rows" >&2
        exit 1
    }
done

for table in "$@"; do
    query "TRUNCATE TABLE $table ON CLUSTER energosbyt SYNC"
    query "INSERT INTO ${table}_dist SETTINGS distributed_foreground_insert=1 FORMAT CSV" < "$snapshot/$table.csv"
done
