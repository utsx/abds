CREATE TABLE IF NOT EXISTS kafka_gauge_readings_shardSHARD
(
    realty_id UInt64,
    user_id UInt64,
    tariff_id UInt64,
    gauge_id UInt64,
    reading_date Date,
    day_kw UInt32,
    night_kw UInt32,
    created_at DateTime
)
ENGINE = Kafka
SETTINGS kafka_broker_list = 'energosbyt_kafka:9092',
         kafka_topic_list = 'gauges_shardSHARD',
         kafka_group_name = 'clickhouse_gauges_shardSHARD',
         kafka_format = 'JSONEachRow',
         kafka_num_consumers = 1,
         kafka_flush_interval_ms = 1000;

CREATE MATERIALIZED VIEW IF NOT EXISTS mv_kafka_to_meter_readings_shardSHARD
TO fact_meter_readings AS SELECT * FROM kafka_gauge_readings_shardSHARD;
