package io.fetchwise.eager;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.fetchwise.FailOnNPlusOne;
import io.fetchwise.eager.EagerFixture.Owner;
import io.fetchwise.eager.EagerFixture.OwnerRepository;
import io.fetchwise.eager.EagerFixture.Pet;
import io.fetchwise.eager.EagerFixture.PetType;
import io.fetchwise.it.SampleRunner;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;

/** On Spring Boot 3, where {@code @DataJpaTest} lives in another package: {@code @FailOnNPlusOne} in a test of the JPA slice alone, with nothing else to import. */
class DataJpaSliceBoot3Test {

    /** The slice: repositories and entities of this package, and no application class. */
    @Configuration
    @AutoConfigurationPackage
    @EnableJpaRepositories(considerNestedRepositories = true, basePackageClasses = EagerFixture.class)
    static class Slice {
    }

    @DataJpaTest
    @ContextConfiguration(classes = Slice.class)
    @FailOnNPlusOne
    static class Repositories {
        @Autowired OwnerRepository owners;
        @Autowired EntityManager em;

        void eagerList() {
            seed();
            owners.findAll();
        }

        void eagerListJoined() {
            seed();
            owners.findAllWithPetsBy();
        }

        /** Saved, then forgotten, so the query has to load the rows again. */
        private void seed() {
            PetType cat = new PetType();
            cat.name = "cat";
            em.persist(cat);
            for (int o = 0; o < 3; o++) {
                Owner owner = new Owner();
                owner.name = "o" + o;
                em.persist(owner);
                for (int p = 0; p < 2; p++) {
                    Pet pet = new Pet();
                    pet.name = "p" + o + p;
                    pet.owner = owner;
                    pet.type = cat;
                    em.persist(pet);
                }
            }
            em.flush();
            em.clear();
        }
    }

    @Test
    void failsOnAnEagerNPlusOneEvenWhenTheTestCallsTheRepository() {
        assertThatThrownBy(() -> SampleRunner.run(Repositories.class, "eagerList")).isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("OwnerRepository.findAll", "Owner.pets", "EAGER");
    }

    @Test
    void passesOnceTheListIsJoined() {
        SampleRunner.run(Repositories.class, "eagerListJoined");
    }
}
