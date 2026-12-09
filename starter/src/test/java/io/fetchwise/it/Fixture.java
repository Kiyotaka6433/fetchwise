package io.fetchwise.it;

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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** A small library domain with every association LAZY. */
public final class Fixture {

    private Fixture() {
    }

    @SpringBootApplication
    @org.springframework.data.jpa.repository.config.EnableJpaRepositories(considerNestedRepositories = true)
    public static class App {
    }

    @Entity(name = "Publisher")
    public static class Publisher {
        @Id @GeneratedValue Long id;
        String name;
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
    }

    @Entity(name = "Author")
    public static class Author {
        @Id @GeneratedValue Long id;
        String name;
        @ManyToOne(fetch = FetchType.LAZY) Publisher publisher;
        @OneToMany(mappedBy = "author") List<Book> books = new ArrayList<>();
        public List<Book> getBooks() { return books; }
        public Publisher getPublisher() { return publisher; }
    }

    @Entity(name = "Book")
    public static class Book {
        @Id @GeneratedValue Long id;
        String title;
        @ManyToOne(fetch = FetchType.LAZY) Author author;
        @OneToMany(mappedBy = "book") List<Review> reviews = new ArrayList<>();
        public List<Review> getReviews() { return reviews; }
    }

    @Entity(name = "Review")
    public static class Review {
        @Id @GeneratedValue Long id;
        int stars;
        @ManyToOne(fetch = FetchType.LAZY) Book book;
    }

    public interface AuthorRepository extends JpaRepository<Author, Long> {
        Page<Author> findAllBy(Pageable pageable);
    }

    public interface PublisherRepository extends JpaRepository<Publisher, Long> {
    }

    @Service
    public static class Library {
        @PersistenceContext EntityManager em;
        final AuthorRepository authors;

        Library(AuthorRepository authors) {
            this.authors = authors;
        }

        @Transactional
        public void seed(int authorCount, int booksEach, int reviewsEach) {
            for (int a = 0; a < authorCount; a++) {
                Publisher p = new Publisher();
                p.name = "p" + a;
                em.persist(p);
                Author author = new Author();
                author.name = "a" + a;
                author.publisher = p;
                em.persist(author);
                for (int b = 0; b < booksEach; b++) {
                    Book book = new Book();
                    book.title = "b" + b;
                    book.author = author;
                    em.persist(book);
                    for (int r = 0; r < reviewsEach; r++) {
                        Review review = new Review();
                        review.stars = r % 5;
                        review.book = book;
                        em.persist(review);
                    }
                }
            }
        }

        /** Shared helper: every caller below reaches the repository through this one call site. */
        List<Author> load() {
            return authors.findAll();
        }

        @Transactional(readOnly = true)
        public int bookCounts() {
            return load().stream().mapToInt(a -> a.getBooks().size()).sum();
        }

        @Transactional(readOnly = true)
        public int names() {
            return load().stream().mapToInt(a -> a.name.length()).sum();
        }

        @Transactional(readOnly = true)
        public int reviewCounts() {
            return load().stream()
                    .flatMap(a -> a.getBooks().stream())
                    .mapToInt(b -> b.getReviews().size())
                    .sum();
        }

        @Transactional(readOnly = true)
        public int publisherNames() {
            return load().stream().mapToInt(a -> a.getPublisher().getName().length()).sum();
        }

        @Transactional(readOnly = true)
        public int pagedBookCounts(int page, int size) {
            return authors.findAllBy(Pageable.ofSize(size).withPage(page)).stream()
                    .mapToInt(a -> a.getBooks().size()).sum();
        }

        /** No transaction and no open-in-view: the results come back detached. */
        public int detachedNames() {
            return authors.findAll().stream().mapToInt(a -> a.name.length()).sum();
        }

        /** Dirties a publisher, then queries authors and reads their publishers. */
        @Transactional
        public void renamePublisherThenRead(long publisherId) {
            Publisher p = em.find(Publisher.class, publisherId);
            p.name = p.name + "!";
            load().forEach(a -> a.getPublisher().getName());
        }
    }
}
