package ru.itmo.energosbyt;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

final class Streamer {
    private static final String PROGRESS = "streamer_progress";

    static void run() throws IOException {
        var invoices = invoicesByMonth();
        var properties = new Properties();
        properties.setProperty("bootstrap.servers", System.getenv("KAFKA_HOST") + ":" + System.getenv("KAFKA_PORT"));
        properties.setProperty("linger.ms", "25");
        properties.setProperty("batch.size", "65536");
        properties.setProperty("compression.type", "lz4");
        properties.setProperty("transactional.id", "energosbyt-streamer");

        try (var producer = new KafkaProducer<>(properties, new StringSerializer(), new StringSerializer())) {
            producer.initTransactions();
            YearMonth completed = lastCompletedMonth(properties.getProperty("bootstrap.servers"));
            for (var entry : invoices.entrySet()) {
                YearMonth month = entry.getKey();
                if (completed != null && !month.isAfter(completed)) {
                    continue;
                }
                producer.beginTransaction();
                for (Invoice invoice : entry.getValue()) {
                    publish(producer, month, invoice);
                }
                producer.send(new ProducerRecord<>(PROGRESS, "month", month.toString()));
                producer.commitTransaction();
            }
        }
    }

    private static YearMonth lastCompletedMonth(String broker) {
        var settings = Map.<String, Object>of("bootstrap.servers", broker,
                "isolation.level", "read_committed", "enable.auto.commit", false);
        try (var consumer = new KafkaConsumer<>(settings, new StringDeserializer(), new StringDeserializer())) {
            var partition = new TopicPartition(PROGRESS, 0);
            var partitions = List.of(partition);
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            long end = consumer.endOffsets(partitions).get(partition);
            YearMonth completed = null;
            while (consumer.position(partition) < end) {
                for (var record : consumer.poll(Duration.ofSeconds(1))) {
                    completed = YearMonth.parse(record.value());
                }
            }
            return completed;
        }
    }

    private static void publish(KafkaProducer<String, String> producer, YearMonth month, Invoice invoice) {
        long id = invoice.realty();
        long shard = (id - 1) % 3 + 1;
        for (int day = 1; day <= month.lengthOfMonth(); day++) {
            LocalDate date = month.atDay(day);
            String reading = """
                    {"realty_id":%d,"user_id":%d,"tariff_id":%d,"gauge_id":%d,"reading_date":"%s","day_kw":%d,"night_kw":%d,"created_at":"%s 18:00:00"}
                    """.formatted(id, invoice.user(), invoice.tariff(), invoice.gauge(), date,
                    Consumption.day(id, date), Consumption.night(id, date), date).strip();
            producer.send(new ProducerRecord<>("gauges_shard" + shard, reading));
        }
        if (id % 10 == 0) {
            return;
        }
        LocalDate first = invoice.created().toLocalDate().plusDays(1);
        long amount = id % 7 == 0 ? invoice.price() / 2 : invoice.price();
        pay(producer, shard, invoice, amount, first);
        if (amount < invoice.price()) {
            pay(producer, shard, invoice, invoice.price() - amount, first.plusDays(1));
        }
    }

    private static void pay(KafkaProducer<String, String> producer, long shard, Invoice invoice,
                            long amount, LocalDate date) {
        String payment = """
                {"realty_id":%d,"user_id":%d,"price":%d,"invoice_deadline":"%s","created_at":"%s 12:00:00"}
                """.formatted(invoice.realty(), invoice.user(), amount, invoice.deadline(), date).strip();
        producer.send(new ProducerRecord<>("payments_shard" + shard, payment));
    }

    private static Map<YearMonth, List<Invoice>> invoicesByMonth() throws IOException {
        var objects = new HashSet<Long>();
        try (var rows = csv("dim_realty")) {
            for (var row : rows) {
                objects.add(Long.parseLong(row.get(0)));
            }
        }
        var installations = new HashSet<Binding>();
        try (var rows = csv("fact_gauge_bindings")) {
            for (var row : rows) {
                if (row.get(3).equals("1")) {
                    installations.add(new Binding(Long.parseLong(row.get(1)), Long.parseLong(row.get(0))));
                }
            }
        }
        var invoices = new TreeMap<YearMonth, List<Invoice>>();
        try (var rows = csv("fact_invoice")) {
            for (var row : rows) {
                var invoice = new Invoice(Long.parseLong(row.get(0)), Long.parseLong(row.get(1)),
                        Long.parseLong(row.get(2)), Long.parseLong(row.get(3)), Long.parseLong(row.get(6)),
                        LocalDate.parse(row.get(7)), LocalDateTime.parse(row.get(8).replace(' ', 'T')));
                if (!objects.contains(invoice.realty())
                        || !installations.contains(new Binding(invoice.realty(), invoice.gauge()))) {
                    throw new IOException("Unknown realty or gauge in invoice " + row.getRecordNumber());
                }
                YearMonth month = YearMonth.from(invoice.deadline()).minusMonths(1);
                invoices.computeIfAbsent(month, ignored -> new ArrayList<>()).add(invoice);
            }
        }
        return invoices;
    }

    private static CSVParser csv(String table) throws IOException {
        return CSVParser.parse(Path.of("data", table + ".csv"), StandardCharsets.UTF_8, CSVFormat.DEFAULT);
    }

    private record Binding(long realty, long gauge) {
    }

    private record Invoice(long realty, long user, long tariff, long gauge, long price,
                           LocalDate deadline, LocalDateTime created) {
    }
}
