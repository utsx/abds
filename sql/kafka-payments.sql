CREATE TABLE IF NOT EXISTS kafka_payments_shardSHARD
(
    realty_id UInt64,
    user_id UInt64,
    price UInt64,
    invoice_deadline Date,
    created_at DateTime
)
ENGINE = Kafka
SETTINGS kafka_broker_list = 'energosbyt_kafka:9092',
         kafka_topic_list = 'payments_shardSHARD',
         kafka_group_name = 'clickhouse_payments_shardSHARD',
         kafka_format = 'JSONEachRow',
         kafka_num_consumers = 1,
         kafka_flush_interval_ms = 1000;

CREATE MATERIALIZED VIEW IF NOT EXISTS mv_kafka_to_payments_shardSHARD
TO fact_payments AS SELECT * FROM kafka_payments_shardSHARD;
