package dev.schaefer.immich.curator.adapters.immich;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

@RegisterRestClient(configKey = "immich")
@Path("/api")
public interface ImmichDownloadClient {

    @GET
    @Path("assets/{assetId}/original")
    @Produces(MediaType.WILDCARD)
    Response downloadOriginal(
            @HeaderParam("x-api-key") String apiKey,
            @PathParam("assetId") String assetId);
}
