package com.example.bootui.errorcontract;

import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import java.util.List;

public final class QuarkusMappingFixtures {

    private QuarkusMappingFixtures() {}

    @Path("/api/villains")
    @Produces(MediaType.APPLICATION_JSON)
    public interface VillainsContract {

        @GET
        List<String> listVillains();

        @DELETE
        void deleteAllVillains();
    }

    public static class VillainResourceFromInterfacePath implements VillainsContract {

        @Override
        public List<String> listVillains() {
            return List.of();
        }

        @Override
        public void deleteAllVillains() {}
    }

    public interface DeletesContract {

        @DELETE
        @Path("/{id}")
        void deleteOne(long id);
    }

    @Path("/api/heroes")
    public static class HeroResourceInheritingVerb implements DeletesContract {

        @Override
        public void deleteOne(long id) {}
    }
}
