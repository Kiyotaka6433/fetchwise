package io.fetchwise.eager;

import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.Id;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.PersistenceContext;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A clinic mapped the way many applications are: a list of pets and each pet's type are EAGER. */
public final class EagerFixture {

    private EagerFixture() {
    }

    @SpringBootApplication
    @org.springframework.data.jpa.repository.config.EnableJpaRepositories(considerNestedRepositories = true)
    public static class App {
    }

    @Entity(name = "Owner")
    public static class Owner {
        @Id @GeneratedValue Long id;
        String name;
        @OneToMany(mappedBy = "owner", fetch = FetchType.EAGER) List<Pet> pets = new ArrayList<>();
    }

    @Entity(name = "Pet")
    public static class Pet {
        @Id @GeneratedValue Long id;
        String name;
        @ManyToOne(fetch = FetchType.LAZY) Owner owner;
        @ManyToOne PetType type; // EAGER, as every to-one is unless it says otherwise
    }

    @Entity(name = "PetType")
    public static class PetType {
        @Id @GeneratedValue Long id;
        String name;
    }

    public interface OwnerRepository extends JpaRepository<Owner, Long> {
        /** {@code findAll} after taking the report's advice. */
        @EntityGraph(attributePaths = "pets")
        List<Owner> findAllWithPetsBy();
    }

    public interface PetRepository extends JpaRepository<Pet, Long> {
    }

    @Service
    public static class Clinic {
        @PersistenceContext EntityManager em;
        final OwnerRepository owners;
        final PetRepository pets;

        Clinic(OwnerRepository owners, PetRepository pets) {
            this.owners = owners;
            this.pets = pets;
        }

        @Transactional
        public void seed(int ownerCount, int petsEach, int typeCount) {
            List<PetType> types = new ArrayList<>();
            for (int t = 0; t < typeCount; t++) {
                PetType type = new PetType();
                type.name = "t" + t;
                em.persist(type);
                types.add(type);
            }
            for (int o = 0; o < ownerCount; o++) {
                Owner owner = new Owner();
                owner.name = "o" + o;
                em.persist(owner);
                for (int p = 0; p < petsEach; p++) {
                    Pet pet = new Pet();
                    pet.name = "p" + o + "-" + p;
                    pet.owner = owner;
                    pet.type = types.get((o * petsEach + p) % typeCount);
                    em.persist(pet);
                }
            }
        }

        @Transactional(readOnly = true)
        public int petCountWithoutARepository() {
            return em.createQuery("select o from Owner o", Owner.class).getResultList().stream()
                    .mapToInt(o -> o.pets.size()).sum();
        }

        @Transactional(readOnly = true)
        public int petCount() {
            return owners.findAll().stream().mapToInt(o -> o.pets.size()).sum();
        }

        @Transactional(readOnly = true)
        public int petCountWithTheSuggestedFix() {
            return owners.findAllWithPetsBy().stream().mapToInt(o -> o.pets.size()).sum();
        }

        @Transactional(readOnly = true)
        public int typeNames() {
            return (int) pets.findAll().stream().map(p -> p.type.name).distinct().count();
        }

        @Transactional(readOnly = true)
        public int firstOwnerPetCount() {
            Long first = em.createQuery("select min(o.id) from Owner o", Long.class).getSingleResult();
            return owners.findById(first).orElseThrow().pets.size();
        }
    }
}
