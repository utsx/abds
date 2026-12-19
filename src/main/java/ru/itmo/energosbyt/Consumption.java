package ru.itmo.energosbyt;

import java.time.LocalDate;

final class Consumption {
    static int day(long id, LocalDate date) {
        return 2 + (int) ((id + date.getDayOfYear()) % 10);
    }

    static int night(long id, LocalDate date) {
        return 1 + (int) ((id + date.getDayOfMonth()) % 5);
    }

    private Consumption() {
    }
}
