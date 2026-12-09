package io.fetchwise.spike;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.hibernate.Session;
import org.hibernate.SessionEventListener;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;

/** Throwaway: checks the three Hibernate 7 behaviours the design depends on. */
@SpringBootTest(properties = {
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.hibernate.ddl-auto=create-drop"})
class SpikeTest {

    @SpringBootApplication
    static class App {}

    @Entity(name = "SAuthor")
    static class Author {
        @Id @GeneratedValue Long id;
        String name;
        @OneToMany(mappedBy = "author", fetch = FetchType.LAZY) List<Book> books = new ArrayList<>();
        @ManyToOne(fetch = FetchType.LAZY) Publisher publisher;
    }

    @Entity(name = "SBook")
    static class Book {
        @Id @GeneratedValue Long id;
        String title;
        @ManyToOne(fetch = FetchType.LAZY) Author author;
    }

    @Entity(name = "SPublisher")
    static class Publisher {
        @Id @GeneratedValue Long id;
        String name;
    }

    @Autowired EntityManagerFactory emf;

    @Test
    void hibernateBehaviours() {
        EntityManager setup = emf.createEntityManager();
        setup.getTransaction().begin();
        for (int i = 0; i < 5; i++) {
            Publisher p = new Publisher(); p.name = "p" + i; setup.persist(p);
            Author a = new Author(); a.name = "a" + i; a.publisher = p; setup.persist(a);
            for (int k = 0; k < 3; k++) { Book b = new Book(); b.title = "b" + k; b.author = a; setup.persist(b); }
        }
        setup.getTransaction().commit();
        setup.close();

        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        PersistenceUnitUtil util = emf.getPersistenceUnitUtil();

        EntityManager em = emf.createEntityManager();
        Session session = em.unwrap(Session.class);
        AtomicInteger ended = new AtomicInteger();
        session.addEventListeners(new SessionEventListener() {
            @Override public void end() { ended.incrementAndGet(); }
        });

        List<Author> authors = em.createQuery("select a from SAuthor a", Author.class).getResultList();
        // (b) isLoaded must report lazy associations as not loaded, without loading them.
        stats.clear();
        assertThat(util.isLoaded(authors.get(0), "books")).isFalse();
        assertThat(util.isLoaded(authors.get(0), "publisher")).isFalse();
        assertThat(stats.getPrepareStatementCount()).isZero();

        // (c) A follow-up id-IN join fetch in the same persistence context fills the collections.
        List<Long> ids = authors.stream().map(a -> a.id).toList();
        stats.clear();
        em.createQuery("select distinct a from SAuthor a left join fetch a.books where a.id in :ids", Author.class)
                .setParameter("ids", ids).getResultList();
        em.createQuery("select a from SAuthor a left join fetch a.publisher where a.id in :ids", Author.class)
                .setParameter("ids", ids).getResultList();
        assertThat(stats.getPrepareStatementCount()).isEqualTo(2);
        for (Author a : authors) {
            assertThat(util.isLoaded(a, "books")).isTrue();
            assertThat(util.isLoaded(a, "publisher")).isTrue();
        }
        stats.clear();
        // Fields of a Hibernate proxy are always null; read through unproxy (or getters).
        int total = authors.stream()
                .mapToInt(a -> a.books.size() + ((Publisher) org.hibernate.Hibernate.unproxy(a.publisher)).name.length())
                .sum();
        assertThat(total).isPositive();
        assertThat(stats.getPrepareStatementCount()).isZero();

        // (a) The session-end hook runs when the EntityManager closes.
        em.close();
        assertThat(ended.get()).isEqualTo(1);
        // isLoaded still works on detached entities.
        assertThat(util.isLoaded(authors.get(0), "books")).isTrue();
    }
}
