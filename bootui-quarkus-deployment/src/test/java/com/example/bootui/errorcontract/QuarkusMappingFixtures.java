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

    @Path("/api/v2/villains")
    public static class ReRootedVillainResource implements VillainsContract {

        @Override
        public List<String> listVillains() {
            return List.of();
        }

        @Override
        public void deleteAllVillains() {}
    }

    public interface GenericCrud<ID> {

        @GET
        @Path("/{id}")
        String getOne(ID id);

        @DELETE
        @Path("/{id}")
        void remove(ID id);
    }

    @Path("/api/items")
    public static class ItemResource implements GenericCrud<Long> {

        @Override
        public String getOne(Long id) {
            return "";
        }

        // JAX-RS §3.6: declaring @jakarta.ws.rs.POST overrides ALL JAX-RS method annotations on GenericCrud#remove,
        // so @Path("/{id}") from the interface must NOT be inherited onto this method.
        @jakarta.ws.rs.POST
        @Override
        public void remove(Long id) {}
    }
}
