package dev.schaefer.immich.curator.domain;

import java.time.LocalDate;
import java.time.ZoneId;

public final class CaptureDates {

    public static final int MIN_CAPTURE_YEAR = 1900;

    private CaptureDates() {
    }

    public static LocalDate resolve(ImmichAsset asset, ZoneId zone) {
        if (asset.localDateTime() != null) {
            return asset.localDateTime().toLocalDate();
        }
        return LocalDate.ofInstant(asset.takenAt(), zone);
    }

    public static boolean isPlausible(LocalDate date, int currentYear) {
        return date != null && date.getYear() >= MIN_CAPTURE_YEAR && date.getYear() <= currentYear;
    }
}
