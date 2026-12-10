package io.github.jdubois.bootui.quarkus.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.example.bootui.errorcontract.QuarkusMappingFixtures.DeletesContract;
import com.example.bootui.errorcontract.QuarkusMappingFixtures.GenericCrud;
import com.example.bootui.errorcontract.QuarkusMappingFixtures.HeroResourceInheritingVerb;
import com.example.bootui.errorcontract.QuarkusMappingFixtures.ItemResource;
import com.example.bootui.errorcontract.QuarkusMappingFixtures.ReRootedVillainResource;
import com.example.bootui.errorcontract.QuarkusMappingFixtures.VillainResourceFromInterfacePath;
import com.example.bootui.errorcontract.QuarkusMappingFixtures.VillainsContract;
import io.github.jdubois.bootui.quarkus.mappings.RawMapping;
import jakarta.ws.rs.core.MediaType;
import java.io.IOException;
import java.util.List;
import org.jboss.jandex.Index;
import org.jboss.jandex.Indexer;
import org.junit.jupiter.api.Test;

class BootUiQuarkusProcessorMappingsTest {

    private static Index indexOf(Class<?>... classes) throws IOException {
        Indexer indexer = new Indexer();
        for (Class<?> type : classes) {
            indexer.indexClass(type);
        }
        return indexer.complete();
    }

    @Test
    void resolvesConcreteHandlerClassAndInheritedVerbsFromJaxRsInterfaces() throws IOException {
        List<RawMapping> mappings = BootUiQuarkusProcessor.scanMappings(indexOf(
                VillainsContract.class,
                VillainResourceFromInterfacePath.class,
                DeletesContract.class,
                HeroResourceInheritingVerb.class));

        assertThat(mappings)
                .extracting(RawMapping::method, RawMapping::pattern, RawMapping::handler, RawMapping::produces)
                .containsExactlyInAnyOrder(
                        tuple(
                                "GET",
                                "/api/villains",
                                VillainResourceFromInterfacePath.class.getName() + "#listVillains",
                                MediaType.APPLICATION_JSON),
                        tuple(
                                "DELETE",
                                "/api/villains",
                                VillainResourceFromInterfacePath.class.getName() + "#deleteAllVillains",
                                MediaType.APPLICATION_JSON),
                        tuple(
                                "DELETE",
                                "/api/heroes/{id}",
                                HeroResourceInheritingVerb.class.getName() + "#deleteOne",
                                null));
    }

    @Test
    void honorsJaxRsSection36OverrideErasedGenericsAndConcreteReRootedPaths() throws IOException {
        List<RawMapping> reRooted =
                BootUiQuarkusProcessor.scanMappings(indexOf(VillainsContract.class, ReRootedVillainResource.class));
        assertThat(reRooted)
                .as("interface @Path is not emitted separately when its concrete implementor declares @Path")
                .extracting(RawMapping::method, RawMapping::pattern, RawMapping::handler)
                .containsExactlyInAnyOrder(
                        tuple("GET", "/api/v2/villains", ReRootedVillainResource.class.getName() + "#listVillains"),
                        tuple(
                                "DELETE",
                                "/api/v2/villains",
                                ReRootedVillainResource.class.getName() + "#deleteAllVillains"));

        List<RawMapping> generics = BootUiQuarkusProcessor.scanMappings(indexOf(GenericCrud.class, ItemResource.class));
        assertThat(generics)
                .extracting(RawMapping::method, RawMapping::pattern, RawMapping::handler)
                .containsExactlyInAnyOrder(
                        tuple("GET", "/api/items/{id}", ItemResource.class.getName() + "#getOne"),
                        tuple("POST", "/api/items", ItemResource.class.getName() + "#remove"));
    }
}
