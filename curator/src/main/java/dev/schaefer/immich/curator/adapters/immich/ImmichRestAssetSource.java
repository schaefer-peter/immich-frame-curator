package dev.schaefer.immich.curator.adapters.immich;

import dev.schaefer.immich.curator.config.CuratorConfig;
import dev.schaefer.immich.curator.config.ImmichConfig;
import dev.schaefer.immich.curator.config.ImmichDownloadConfig;
import dev.schaefer.immich.curator.config.ImmichSearchConfig;
import dev.schaefer.immich.curator.domain.CaptureDates;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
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
    private static final int DEFAULT_DOWNLOAD_ATTEMPTS = 3;
    private static final long DEFAULT_DOWNLOAD_RETRY_DELAY_MS = 500;

    private final ImmichApiClient client;
    private final ImmichDownloadClient downloadClient;
    private final ImmichConfig config;
    private final ZoneId zone;
    private final int maxPages;
    private final Clock clock;
    private final int downloadMaxAttempts;
    private final long downloadRetryDelayMs;

    @Inject
    public ImmichRestAssetSource(
            @RestClient ImmichApiClient client,
            @RestClient ImmichDownloadClient downloadClient,
            ImmichConfig config,
            CuratorConfig curatorConfig,
            ImmichSearchConfig searchConfig,
            ImmichDownloadConfig downloadConfig,
            Clock clock) {
        this(
                client,
                downloadClient,
                config,
                ZoneId.of(curatorConfig.timezone()),
                searchConfig.maxPages(),
                clock,
                downloadConfig.maxAttempts(),
                downloadConfig.retryDelayMs());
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
        this(
                client,
                unavailableDownloadClient(),
                config,
                zone,
                maxPages,
                clock,
                DEFAULT_DOWNLOAD_ATTEMPTS,
                DEFAULT_DOWNLOAD_RETRY_DELAY_MS);
    }

    public ImmichRestAssetSource(
            ImmichApiClient client,
            ImmichDownloadClient downloadClient,
            ImmichConfig config,
            ZoneId zone,
            int maxPages,
            Clock clock,
            int downloadMaxAttempts,
            long downloadRetryDelayMs) {
        this.client = Objects.requireNonNull(client, "client");
        this.downloadClient = Objects.requireNonNull(downloadClient, "downloadClient");
        this.config = Objects.requireNonNull(config, "config");
        this.zone = Objects.requireNonNull(zone, "zone");
        if (maxPages < 1) {
            throw new IllegalArgumentException("maxPages must be at least 1");
        }
        if (downloadMaxAttempts < 1) {
            throw new IllegalArgumentException("downloadMaxAttempts must be at least 1");
        }
        if (downloadRetryDelayMs < 0) {
            throw new IllegalArgumentException("downloadRetryDelayMs must not be negative");
        }
        this.maxPages = maxPages;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.downloadMaxAttempts = downloadMaxAttempts;
        this.downloadRetryDelayMs = downloadRetryDelayMs;
    }

    @Override
    public List<ImmichAsset> fetchAssets() {
        return fetchWithStats().assets();
    }

    @Override
    public Optional<byte[]> downloadOriginal(String assetId) {
        if (isBlank(assetId)) {
            return Optional.empty();
        }
        String apiKey = requireApiKey();
        for (int attempt = 1; attempt <= downloadMaxAttempts; attempt++) {
            Response response = null;
            try {
                response = downloadClient.downloadOriginal(apiKey, assetId);
                if (response != null) {
                    int status = response.getStatus();
                    if (status >= 200 && status < 300) {
                        byte[] bytes = response.readEntity(byte[].class);
                        return Optional.of(bytes == null ? new byte[0] : bytes);
                    }
                    if (!isTransientStatus(status)) {
                        LOG.warnf(
                                "Skipping Immich asset %s: original download failed with HTTP %d",
                                assetId,
                                status);
                        return Optional.empty();
                    }
                    LOG.warnf(
                            "Transient HTTP %d downloading Immich asset %s (attempt %d/%d)",
                            status,
                            assetId,
                            attempt,
                            downloadMaxAttempts);
                } else {
                    LOG.warnf(
                            "Empty response downloading Immich asset %s (attempt %d/%d)",
                            assetId,
                            attempt,
                            downloadMaxAttempts);
                }
            } catch (RuntimeException failure) {
                if (isPermanentFailure(failure)) {
                    LOG.warnf(
                            "Skipping Immich asset %s: original download failed permanently: %s",
                            assetId,
                            failure.getMessage());
                    return Optional.empty();
                }
                LOG.warnf(
                        failure,
                        "Transient error downloading Immich asset %s (attempt %d/%d)",
                        assetId,
                        attempt,
                        downloadMaxAttempts);
            } finally {
                if (response != null) {
                    response.close();
                }
            }
            if (attempt < downloadMaxAttempts && !sleepBeforeRetry()) {
                break;
            }
        }
        LOG.warnf(
                "Skipping Immich asset %s: original download failed after %d attempt(s)",
                assetId,
                downloadMaxAttempts);
        return Optional.empty();
    }

    private static ImmichDownloadClient unavailableDownloadClient() {
        return (apiKey, assetId) -> Response.status(Response.Status.NOT_IMPLEMENTED).build();
    }

    private static boolean isTransientStatus(int status) {
        return status == 408 || status == 429 || status >= 500;
    }

    private static boolean isPermanentFailure(RuntimeException failure) {
        if (failure instanceof WebApplicationException webFailure) {
            Response response = webFailure.getResponse();
            return response != null && !isTransientStatus(response.getStatus());
        }
        return false;
    }

    private boolean sleepBeforeRetry() {
        if (downloadRetryDelayMs == 0) {
            return true;
        }
        try {
            Thread.sleep(downloadRetryDelayMs);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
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
                dto.isFavorite(),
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
