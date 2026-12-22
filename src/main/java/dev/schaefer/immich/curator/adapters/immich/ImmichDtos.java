package dev.schaefer.immich.curator.adapters.immich;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

public final class ImmichDtos {

    private ImmichDtos() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SearchRequest(
            String cursor,
            Integer size,
            String type,
            Boolean withStacked) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SearchResponse(SearchAssets assets) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record SearchAssets(
            List<Asset> items,
            String nextCursor,
            Integer count) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Asset(
            String id,
            String type,
            String originalFileName,
            String fileCreatedAt,
            String localDateTime,
            Boolean isFavorite,
            Boolean isArchived,
            Boolean isTrashed,
            Integer width,
            Integer height) {
    }
}
