export CLICKHOUSE_UID = $(shell id -u)
export CLICKHOUSE_GID = $(shell id -g)
COMPOSE = docker compose --env-file .env.local
DATABASE = $(shell sed -n 's/^CLICKHOUSE_DATABASE=//p' .env.local)
TABLES = dim_realty dim_gauges dim_tariffs dim_users fact_gauge_bindings fact_invoice

.PHONY: run stop gen load setup teardown

run:
	mkdir -p data volume/kafka volume/prometheus volume/grafana $(addprefix volume/energosbyt_ch,1 2 3 4 5 6) $(addprefix volume/energosbyt_keeper,1 2 3)
	chmod a+w volume/kafka
	$(COMPOSE) up -d --build --wait

stop:
	$(COMPOSE) down

gen:
	mkdir -p data
	$(COMPOSE) run --rm --no-deps app --generate

schema:
	./scripts/clickhouse.sh energosbyt_ch1 default --query 'CREATE DATABASE IF NOT EXISTS energosbyt ON CLUSTER energosbyt'
	./scripts/clickhouse.sh energosbyt_ch1 energosbyt --multiquery < sql/schema.sql

kafka-schema:
	./scripts/kafka-schema.sh create

load:
	@set -e; for table in $(TABLES); do \
		./scripts/clickhouse.sh energosbyt_ch1 energosbyt --query "TRUNCATE TABLE $$table ON CLUSTER energosbyt SYNC"; \
		./scripts/clickhouse.sh energosbyt_ch1 energosbyt --query "INSERT INTO $$table""_dist SETTINGS distributed_foreground_insert=1 FORMAT CSV" < "data/$$table.csv"; \
	done

setup:
	$(MAKE) schema
	$(MAKE) kafka-schema
	$(MAKE) gen
	$(MAKE) load

streamer-start:
	$(COMPOSE) up -d --no-deps streamer

streamer-stop:
	$(COMPOSE) stop -t 30 streamer

teardown: streamer-stop
	./scripts/clickhouse.sh energosbyt_ch1 default --query 'DROP DATABASE IF EXISTS energosbyt ON CLUSTER energosbyt SYNC'
	./scripts/kafka-schema.sh delete

.PHONY: schema kafka-schema streamer-start streamer-stop
