package dev.schaefer.immich.curator.adapters.immich;

import dev.schaefer.immich.curator.config.ImmichConfig;
import dev.schaefer.immich.curator.domain.ImmichAsset;
import dev.schaefer.immich.curator.ports.ImmichAssetSource;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.eclipse.microprofile.rest.client.inject.RestClient;

@ApplicationScoped
public class ImmichRestAssetSource implements ImmichAssetSource {

    private static final int PAGE_SIZE = 1000;

    private final ImmichApiClient client;
    private final ImmichConfig config;

    @Inject
    public ImmichRestAssetSource(@RestClient ImmichApiClient client, ImmichConfig config) {
        this.client = client;
        this.config = config;
    }

    @Override
    public List<ImmichAsset> fetchAssets() {
        String apiKey = requireApiKey();
        Map<String, ImmichAsset> assetsById = new LinkedHashMap<>();
        String cursor = null;

        while (true) {
            ImmichDtos.SearchResponse response = client.searchMetadata(
                    apiKey, new ImmichDtos.SearchRequest(cursor, PAGE_SIZE, null, true));
            if (response == null || response.assets() == null || response.assets().items() == null) {
                break;
            }
            for (ImmichDtos.Asset dto : response.assets().items()) {
                toDomain(dto).ifPresent(asset -> assetsById.putIfAbsent(asset.id(), asset));
            }
            String nextCursor = response.assets().nextCursor();
            if (nextCursor == null || nextCursor.isBlank() || nextCursor.equals(cursor)) {
                break;
            }
            cursor = nextCursor;
        }
        return List.copyOf(assetsById.values());
    }

    private String requireApiKey() {
        return config.apiKey()
                .filter(key -> !key.isBlank())
                .orElseThrow(() -> new IllegalStateException(
                        "immich.api-key is not configured; set IMMICH_API_KEY"));
    }

    private static Optional<ImmichAsset> toDomain(ImmichDtos.Asset dto) {
        if (dto == null || isBlank(dto.id())) {
            return Optional.empty();
        }
        Instant takenAt = parseInstant(isBlank(dto.fileCreatedAt()) ? dto.localDateTime() : dto.fileCreatedAt());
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
                dto.height()));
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
}
