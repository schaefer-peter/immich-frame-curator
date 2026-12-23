package dev.schaefer.immich.curator.adapters.immich;

import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.config.ImmichConfig;
import dev.schaefer.immich.curator.config.ImmichSearchConfig;
import dev.schaefer.immich.curator.domain.CaptureDates;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.eclipse.microprofile.rest.client.inject.RestClient;
import org.jboss.logging.Logger;

@ApplicationScoped
public class ImmichRestAssetSource implements ImmichAssetSource {

    private static final Logger LOG = Logger.getLogger(ImmichRestAssetSource.class);

    private static final int PAGE_SIZE = 1000;
    private static final int DEFAULT_MAX_PAGES = 100;

    private final ImmichApiClient client;
    private final ImmichConfig config;
    private final ZoneId zone;
    private final int maxPages;
    private final Clock clock;

    @Inject
    public ImmichRestAssetSource(
            @RestClient ImmichApiClient client,
            ImmichConfig config,
            CuratorConfig curatorConfig,
            ImmichSearchConfig searchConfig,
            Clock clock) {
        this(
                client,
                config,
                ZoneId.of(curatorConfig.timezone()),
                searchConfig.maxPages(),
                clock);
    }

    public ImmichRestAssetSource(ImmichApiClient client, ImmichConfig config) {
        this(client, config, ZoneOffset.UTC);
    }

    public ImmichRestAssetSource(ImmichApiClient client, ImmichConfig config, ZoneId zone) {
        this(client, config, zone, DEFAULT_MAX_PAGES, Clock.systemUTC());
    }

    public ImmichRestAssetSource(
            ImmichApiClient client, ImmichConfig config, ZoneId zone, int maxPages) {
        this(client, config, zone, maxPages, Clock.systemUTC());
    }

    public ImmichRestAssetSource(
            ImmichApiClient client,
            ImmichConfig config,
            ZoneId zone,
            int maxPages,
            Clock clock) {
        this.client = Objects.requireNonNull(client, "client");
        this.config = Objects.requireNonNull(config, "config");
        this.zone = Objects.requireNonNull(zone, "zone");
        if (maxPages < 1) {
            throw new IllegalArgumentException("maxPages must be at least 1");
        }
        this.maxPages = maxPages;
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public List<ImmichAsset> fetchAssets() {
        return fetchWithStats().assets();
    }

    FetchResult fetchWithStats() {
        String apiKey = requireApiKey();
        int currentYear = LocalDate.now(clock).getYear();
        Map<String, ImmichAsset> assetsById = new LinkedHashMap<>();
        int currentPage = 1;
        int pagesFetched = 0;
        boolean safetyCapReached = false;
        int skippedImplausibleDates = 0;

        while (true) {
            ImmichDtos.SearchResponse response = client.searchMetadata(
                    apiKey, new ImmichDtos.SearchRequest(currentPage, PAGE_SIZE, null, true));
            pagesFetched++;
            if (response == null || response.assets() == null || response.assets().items() == null) {
                break;
            }
            for (ImmichDtos.Asset dto : response.assets().items()) {
                Optional<ImmichAsset> domain = toDomain(dto);
                if (domain.isEmpty()) {
                    continue;
                }
                ImmichAsset asset = domain.get();
                if (!CaptureDates.isPlausible(CaptureDates.resolve(asset, zone), currentYear)) {
                    skippedImplausibleDates++;
                    continue;
                }
                assetsById.putIfAbsent(asset.id(), asset);
            }
            String nextPage = response.assets().nextPage();
            if (nextPage == null || nextPage.isBlank()) {
                break;
            }
            int nextPageNumber;
            try {
                nextPageNumber = Integer.parseInt(nextPage.trim());
            } catch (NumberFormatException invalid) {
                LOG.warnf("Ignoring invalid Immich nextPage value '%s'", nextPage);
                break;
            }
            if (nextPageNumber <= currentPage) {
                LOG.warnf("Ignoring non-advancing Immich nextPage value '%s'", nextPage);
                break;
            }
            if (pagesFetched >= maxPages) {
                safetyCapReached = true;
                break;
            }
            currentPage = nextPageNumber;
        }

        if (safetyCapReached) {
            LOG.warnf(
                    "Fetched %d Immich metadata page(s); safety limit immich.search.max-pages=%d reached",
                    pagesFetched,
                    maxPages);
        } else {
            LOG.infof("Fetched %d Immich metadata page(s)", pagesFetched);
        }
        if (skippedImplausibleDates > 0) {
            LOG.infof("Skipped %d Immich asset(s) with implausible capture dates", skippedImplausibleDates);
        }
        return new FetchResult(
                List.copyOf(assetsById.values()), pagesFetched, safetyCapReached, skippedImplausibleDates);
    }

    private String requireApiKey() {
        return config.apiKey()
                .filter(key -> !key.isBlank())
                .orElseThrow(() -> new IllegalStateException(
                        "immich.api-key is not configured; set IMMICH_API_KEY"));
    }

    private Optional<ImmichAsset> toDomain(ImmichDtos.Asset dto) {
        if (dto == null || isBlank(dto.id())) {
            return Optional.empty();
        }
        LocalDateTime localDateTime = parseLocalDateTime(dto.localDateTime());
        Instant fileCreatedAt = parseInstant(dto.fileCreatedAt());
        Instant takenAt = localDateTime != null
                ? localDateTime.atZone(zone).toInstant()
                : fileCreatedAt;
        if (takenAt == null) {
            return Optional.empty();
        }
        String fileName = isBlank(dto.originalFileName()) ? dto.id() + ".jpg" : dto.originalFileName();
        return Optional.of(new ImmichAsset(
                dto.id(),
                dto.type(),
                fileName,
                takenAt,
                Boolean.TRUE.equals(dto.isFavorite()),
                Boolean.TRUE.equals(dto.isArchived()),
                Boolean.TRUE.equals(dto.isTrashed()),
                dto.width(),
                dto.height(),
                localDateTime));
    }

    private static LocalDateTime parseLocalDateTime(String value) {
        if (isBlank(value)) {
            return null;
        }
        try {
            return LocalDateTime.parse(value);
        } catch (DateTimeParseException ignored) {
            try {
                return OffsetDateTime.parse(value).toLocalDateTime();
            } catch (DateTimeParseException stillInvalid) {
                return null;
            }
        }
    }

    private static Instant parseInstant(String value) {
        if (isBlank(value)) {
            return null;
        }
        try {
            return OffsetDateTime.parse(value).toInstant();
        } catch (DateTimeParseException ignored) {
            try {
                return Instant.parse(value);
            } catch (DateTimeParseException ignoredAgain) {
                try {
                    return LocalDateTime.parse(value).toInstant(ZoneOffset.UTC);
                } catch (DateTimeParseException stillInvalid) {
                    return null;
                }
            }
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    record FetchResult(
            List<ImmichAsset> assets,
            int pagesFetched,
            boolean safetyCapReached,
            int skippedImplausibleDates) {
    }
}
