package dev.schaefer.immich.curator.adapters.immich;

import dev.schaefer.immich.curator.adapters.immich.ImmichDtos.SearchRequest;
import dev.schaefer.immich.curator.adapters.immich.ImmichDtos.SearchResponse;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

@RegisterRestClient(configKey = "immich")
@Path("/api")
public interface ImmichApiClient {

    @POST
    @Path("search/metadata")
    @Consumes(MediaType.APPLICATION_JSON)
    @Produces(MediaType.APPLICATION_JSON)
    SearchResponse searchMetadata(
            @HeaderParam("x-api-key") String apiKey,
            SearchRequest request);
}
