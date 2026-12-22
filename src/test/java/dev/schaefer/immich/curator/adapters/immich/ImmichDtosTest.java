package dev.schaefer.immich.curator.adapters.immich;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class ImmichDtosTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void deserializesSearchPayloadAndIgnoresUnknownFields() throws Exception {
        String payload = """
                {
                  "assets": {
                    "count": 1,
                    "nextCursor": "cursor-2",
                    "nextPage": null,
                    "total": 1,
                    "items": [
                      {
                        "id": "asset-1",
                        "type": "IMAGE",
                        "originalFileName": "winter.jpg",
                        "fileCreatedAt": "2024-01-03T10:15:30Z",
                        "localDateTime": "2024-01-03T11:15:30",
                        "isFavorite": true,
                        "isArchived": false,
                        "isTrashed": false,
                        "width": 4032,
                        "height": 3024,
                        "checksum": "ignored-checksum",
                        "exifInfo": {"make": "Example"},
                        "owner": {"id": "user-1"}
                      }
                    ],
                    "unknownNestedField": true
                  },
                  "unknownTopLevelField": "ignored"
                }
                """;

        ImmichDtos.SearchResponse response = objectMapper.readValue(payload, ImmichDtos.SearchResponse.class);

        assertNotNull(response.assets());
        assertEquals("cursor-2", response.assets().nextCursor());
        assertEquals(1, response.assets().count());
        assertEquals(1, response.assets().items().size());

        ImmichDtos.Asset asset = response.assets().items().getFirst();
        assertEquals("asset-1", asset.id());
        assertEquals("IMAGE", asset.type());
        assertEquals("winter.jpg", asset.originalFileName());
        assertEquals("2024-01-03T10:15:30Z", asset.fileCreatedAt());
        assertEquals("2024-01-03T11:15:30", asset.localDateTime());
        assertTrue(asset.isFavorite());
        assertFalse(asset.isArchived());
        assertFalse(asset.isTrashed());
        assertEquals(4032, asset.width());
        assertEquals(3024, asset.height());
    }
}
