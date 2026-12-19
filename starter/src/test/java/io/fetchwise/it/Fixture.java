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
        public String getName() { return name; }
    }

    @Entity(name = "Book")
    public static class Book {
        @Id @GeneratedValue Long id;
        String title;
        @ManyToOne(fetch = FetchType.LAZY) Author author;
        @ManyToOne(fetch = FetchType.LAZY) Publisher editor;
        @OneToMany(mappedBy = "book") List<Review> reviews = new ArrayList<>();
        public List<Review> getReviews() { return reviews; }
        public Publisher getEditor() { return editor; }
        public Author getAuthor() { return author; }
    }

    @Entity(name = "Review")
    public static class Review {
        @Id @GeneratedValue Long id;
        int stars;
        @ManyToOne(fetch = FetchType.LAZY) Book book;
    }

    /** Composite key: fetchwise must leave it alone, its prefetch queries need a single-column id. */
    @jakarta.persistence.Embeddable
    public record ShelfKey(int room, int number) implements java.io.Serializable {
    }

    @Entity(name = "Shelf")
    public static class Shelf {
        @jakarta.persistence.EmbeddedId ShelfKey id;
        @ManyToOne(fetch = FetchType.LAZY) Publisher sponsor;
    }

    public interface BookRepository extends JpaRepository<Book, Long> {
    }

    public interface AuthorRepository extends JpaRepository<Author, Long> {
        Page<Author> findAllBy(Pageable pageable);

        /** {@code findAll} after taking the report's advice. */
        @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "books")
        List<Author> findAllWithBooksBy();
    }

    public interface PublisherRepository extends JpaRepository<Publisher, Long> {
    }

    @Service
    public static class Library {
        @PersistenceContext EntityManager em;
        final AuthorRepository authors;
        final BookRepository books;

        Library(AuthorRepository authors, BookRepository books) {
            this.authors = authors;
            this.books = books;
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
                    Publisher editor = new Publisher();
                    editor.name = "e" + a + "-" + b;
                    em.persist(editor);
                    book.editor = editor;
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

        /** Two calls in one session return the same authors; their books are still loaded only once. */
        @Transactional(readOnly = true)
        public int loadTwiceThenReadBooks() {
            load();
            return load().stream().mapToInt(a -> a.getBooks().size()).sum();
        }

        @Transactional(readOnly = true)
        public int bookCountsWithTheSuggestedFix() {
            return authors.findAllWithBooksBy().stream().mapToInt(a -> a.getBooks().size()).sum();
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

        /** Reads every book's author. With one author that is one lazy load, however many books there are. */
        @Transactional(readOnly = true)
        public int authorNameLengths() {
            return books.findAll().stream().mapToInt(b -> b.getAuthor().getName().length()).sum();
        }

        /** Every author is loaded, but only the first one's books are read. */
        @Transactional(readOnly = true)
        public int firstAuthorBookCount() {
            return load().get(0).getBooks().size();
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

        /** One author by id, then every book's editor: a depth-2 to-one behind a lazy parent. */
        @Transactional(readOnly = true)
        public int oneAuthorEditorNames(long authorId) {
            return authors.findById(authorId).orElseThrow().getBooks().stream()
                    .mapToInt(b -> b.getEditor().getName().length())
                    .sum();
        }

        /** One author by id, then every review of every book: a depth-2 path behind a lazy parent. */
        @Transactional(readOnly = true)
        public int oneAuthorReviewCount(long authorId) {
            return authors.findById(authorId).orElseThrow().getBooks().stream()
                    .mapToInt(b -> b.getReviews().size())
                    .sum();
        }

        @Transactional(readOnly = true)
        public long firstAuthorId() {
            return em.createQuery("select min(a.id) from Author a", Long.class).getSingleResult();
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
