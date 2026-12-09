package io.fetchwise.bench;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.hibernate.engine.FetchTiming;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.samples.petclinic.PetClinicApplication;
import org.springframework.samples.petclinic.owner.Owner;
import org.springframework.samples.petclinic.owner.Pet;
import org.springframework.samples.petclinic.vet.Vet;

/**
 * PetClinic's EAGER and SHIPPED policies are only "the app as shipped" if
 * {@code petclinic-orm-eager.xml} really restores the upstream fetch plan for the four associations
 * the module switched to LAZY.
 */
class PetClinicOrmEagerMappingTest {

    private static final Map<String, Class<?>> ROOTS = Map.of("Owner", Owner.class, "Pet", Pet.class, "Vet", Vet.class);
    private static final List<String> ASSOCIATIONS = List.of("Owner.pets", "Pet.type", "Pet.visits", "Vet.specialties");

    @Test
    void annotationsAloneLeaveEveryAssociationLazy() {
        assertThat(timings(false)).allSatisfy((path, timing) -> assertThat(timing)
                .as(path).isEqualTo(FetchTiming.DELAYED));
    }

    @Test
    void ormEagerXmlRestoresTheUpstreamEagerPlan() {
        assertThat(timings(true)).allSatisfy((path, timing) -> assertThat(timing)
                .as(path).isEqualTo(FetchTiming.IMMEDIATE));
    }

    private static Map<String, FetchTiming> timings(boolean ormEager) {
        List<String> args = new ArrayList<>(List.of(
                "--spring.config.name=petclinic",
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--logging.level.root=WARN",
                "--fetchwise.enabled=false",
                "--spring.datasource.url=jdbc:h2:mem:petclinic_orm_eager_" + ormEager + ";DB_CLOSE_DELAY=-1"));
        if (ormEager) {
            args.add("--spring.jpa.mapping-resources=META-INF/petclinic-orm-eager.xml");
        }
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(PetClinicApplication.class)
                .run(args.toArray(String[]::new))) {
            SessionFactoryImplementor sf = ctx.getBean(EntityManagerFactory.class)
                    .unwrap(SessionFactoryImplementor.class);
            Map<String, FetchTiming> out = new TreeMap<>();
            for (String path : ASSOCIATIONS) {
                String[] parts = path.split("\\.");
                out.put(path, sf.getMappingMetamodel().getEntityDescriptor(ROOTS.get(parts[0]))
                        .findAttributeMapping(parts[1]).getMappedFetchOptions().getTiming());
            }
            return out;
        }
    }
}
