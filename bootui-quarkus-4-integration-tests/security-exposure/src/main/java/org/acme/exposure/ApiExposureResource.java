package org.acme.exposure;

import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;

@Path("/api-exposure-fixture")
public class ApiExposureResource {
    @GET
    public String get() {
        return "ok";
    }
}
