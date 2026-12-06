package ru.itmo.energosbyt;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.Future;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.serialization.StringSerializer;

final class Streamer {
    static void run() throws Exception {
        var payments = payments();
        var properties = new Properties();
        properties.setProperty("bootstrap.servers", System.getenv("KAFKA_HOST") + ":" + System.getenv("KAFKA_PORT"));
        properties.setProperty("linger.ms", "25");
        properties.setProperty("batch.size", "65536");
        properties.setProperty("compression.type", "lz4");
        properties.setProperty("acks", "all");

        try (var producer = new KafkaProducer<>(properties, new StringSerializer(), new StringSerializer())) {
            LocalDate start = LocalDate.of(2023, 11, 1);
            LocalDate end = LocalDate.of(2026, 11, 1);
            for (LocalDate date = start; date.isBefore(end); date = date.plusDays(1)) {
                var batch = new ArrayList<Future<RecordMetadata>>();
                for (int id = 1; id <= 1000; id++) {
                    int shard = (id - 1) % 3 + 1;
                    int gauge = id % 10 == 0 && !date.isBefore(LocalDate.of(2025, 5, 1))
                            ? 1000 + id / 10 : id;
                    int day = 2 + (id + date.getDayOfYear()) % 10;
                    int night = 1 + (id + date.getDayOfMonth()) % 5;
                    String reading = """
                            {"realty_id":%d,"user_id":%d,"tariff_id":1,"gauge_id":%d,"reading_date":"%s","day_kw":%d,"night_kw":%d,"created_at":"%s 18:00:00"}
                            """.formatted(id, id, gauge, date, day, night, date).strip();
                    batch.add(producer.send(new ProducerRecord<>("gauges_shard" + shard, reading)));
                }
                for (Payment payment : payments.getOrDefault(date, List.of())) {
                    int shard = (payment.realtyId() - 1) % 3 + 1;
                    String message = """
                            {"realty_id":%d,"user_id":%d,"price":%d,"invoice_deadline":"%s","created_at":"%s 12:00:00"}
                            """.formatted(payment.realtyId(), payment.userId(), payment.price(),
                            payment.deadline(), date).strip();
                    batch.add(producer.send(new ProducerRecord<>("payments_shard" + shard, message)));
                }
                for (Future<RecordMetadata> result : batch) {
                    result.get();
                }
            }
        }
    }

    private static Map<LocalDate, List<Payment>> payments() throws Exception {
        var schedule = new HashMap<LocalDate, List<Payment>>();
        try (var csv = Files.newBufferedReader(Path.of("data/fact_invoice.csv"))) {
            String row;
            while ((row = csv.readLine()) != null) {
                String[] columns = row.split(",");
                int id = Integer.parseInt(columns[0]);
                if (id % 10 == 0) {
                    continue;
                }
                int user = Integer.parseInt(columns[1]);
                long price = Long.parseLong(columns[6]);
                LocalDate deadline = LocalDate.parse(columns[7]);
                LocalDate first = deadline.minusDays(11);
                long firstAmount = id % 7 == 0 ? price / 2 : price;
                schedule.computeIfAbsent(first, ignored -> new ArrayList<>())
                        .add(new Payment(id, user, firstAmount, deadline));
                if (firstAmount < price) {
                    schedule.computeIfAbsent(first.plusDays(1), ignored -> new ArrayList<>())
                            .add(new Payment(id, user, price - firstAmount, deadline));
                }
            }
        }
        return schedule;
    }

    private record Payment(int realtyId, int userId, long price, LocalDate deadline) {
    }
}
