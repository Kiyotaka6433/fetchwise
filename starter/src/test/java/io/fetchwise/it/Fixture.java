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

    /** A list inside an embeddable, as in Conduit's {@code Article.contents.tags}. */
    @jakarta.persistence.Embeddable
    public static class Cast {
        @jakarta.persistence.ManyToMany java.util.Set<Publisher> sponsors = new java.util.HashSet<>();
    }

    @Entity(name = "Play")
    public static class Play {
        @Id @GeneratedValue Long id;
        @jakarta.persistence.Embedded Cast cast = new Cast();
        @ManyToOne(fetch = FetchType.LAZY) Author director;
        public String directorName() { return director.getName(); }
        public int sponsorCount() { return cast.sponsors.size(); }
    }

    public interface PlayRepository extends JpaRepository<Play, Long> {
        Page<Play> findAllByOrderById(Pageable page);
    }

    public interface BookRepository extends JpaRepository<Book, Long> {
        List<Book> findByAuthor(Author author);

        List<Book> findByAuthor(Author author, Pageable page);
    }

    public interface AuthorRepository extends JpaRepository<Author, Long> {
        Page<Author> findAllBy(Pageable pageable);

        /** {@code findAll} after taking the report's advice. */
        @org.springframework.data.jpa.repository.EntityGraph(attributePaths = "books")
        List<Author> findAllWithBooksBy();
    }

    public interface PublisherRepository extends JpaRepository<Publisher, Long> {
        long countByNameStartingWith(String prefix);

        org.springframework.data.domain.Slice<Publisher> findAllBy(Pageable page);

        @org.springframework.data.jpa.repository.Modifying
        @org.springframework.data.jpa.repository.Query("update Publisher p set p.name = :name where p.id = :id")
        int rename(@org.springframework.data.repository.query.Param("id") long id,
                   @org.springframework.data.repository.query.Param("name") String name);
    }

    /** Repository calls in loops: the N+1 that no association shows. */
    @Service
    public static class Loops {
        @PersistenceContext EntityManager em;
        final AuthorRepository authors;
        final BookRepository books;
        final PublisherRepository publishers;

        Loops(AuthorRepository authors, BookRepository books, PublisherRepository publishers) {
            this.authors = authors;
            this.books = books;
            this.publishers = publishers;
        }

        private List<Long> ids() {
            return em.createQuery("select p.id from Publisher p order by p.id", Long.class).getResultList();
        }

        /** Loops that never touch a repository. */
        @Transactional(readOnly = true)
        public void nameOfEachPublisher() {
            for (Long id : ids()) {
                em.createQuery("select p.name from Publisher p where p.id = :id", String.class)
                        .setParameter("id", id).getSingleResult();
            }
        }

        @Transactional(readOnly = true)
        public void findEachPublisher() {
            for (Long id : ids()) {
                em.find(Publisher.class, id);
            }
        }

        @Transactional(readOnly = true)
        public void countAgainAndAgain() {
            for (int i = 0; i < 4; i++) {
                em.createQuery("select count(p) from Publisher p", Long.class).getSingleResult();
            }
        }

        @Transactional(readOnly = true)
        public int booksOfQueriedAuthors() {
            return em.createQuery("select a from Author a", Author.class).getResultList().stream()
                    .mapToInt(a -> a.getBooks().size()).sum();
        }

        @Transactional(readOnly = true)
        public void queriedPageByPage() {
            for (int page = 0; page < 5; page++) {
                em.createQuery("select p from Publisher p order by p.id", Publisher.class)
                        .setFirstResult(page).setMaxResults(1).getResultList();
            }
        }

        @Transactional
        public void persistFive() {
            for (int i = 0; i < 5; i++) {
                em.persist(new Play());
            }
        }

        @Transactional(readOnly = true)
        public void sameQuery(int times) {
            for (int i = 0; i < times; i++) {
                publishers.countByNameStartingWith("p");
            }
        }

        @Transactional(readOnly = true)
        public int oneByOne(int count) {
            return ids().stream().limit(count).mapToInt(id -> publishers.findById(id).orElseThrow().getName().length()).sum();
        }

        /** The second round finds every publisher in the persistence context. */
        @Transactional(readOnly = true)
        public void sameTwoAgainAndAgain() {
            List<Long> ids = ids().subList(0, 2);
            for (int i = 0; i < 10; i++) {
                ids.forEach(publishers::findById);
            }
        }

        @Transactional(readOnly = true)
        public void threeSeparateLines() {
            publishers.countByNameStartingWith("a");
            publishers.countByNameStartingWith("b");
            publishers.countByNameStartingWith("c");
        }

        /** One helper, called once from each of three places: no loop. */
        @Transactional(readOnly = true)
        public void helperFromThreePlaces() {
            startingWith("a");
            startingWith("b");
            startingWith("c");
        }

        @Transactional(readOnly = true)
        public void helperFromThreePlacesWithOneValue() {
            startingWith("a");
            startingWith("a");
            startingWith("a");
        }

        private long startingWith(String prefix) {
            return publishers.countByNameStartingWith(prefix);
        }

        @Transactional(readOnly = true)
        public void pageByPage() {
            Pageable page = Pageable.ofSize(5);
            while (page.isPaged()) {
                page = publishers.findAllBy(page).nextPageable();
            }
        }

        @Transactional(readOnly = true)
        public void firstBookOfEachAuthor() {
            for (Author author : authors.findAll()) {
                books.findByAuthor(author, Pageable.ofSize(1));
            }
        }

        @Transactional
        public void writes() {
            for (Long id : ids()) {
                publishers.rename(id, "x");
            }
            for (int i = 0; i < 5; i++) {
                publishers.save(new Publisher());
            }
            publishers.flush();
        }

        /** The entities' own {@code equals} must not run: it may load things or fail. */
        @Transactional(readOnly = true)
        public void booksOfEachAuthor() {
            for (Author author : authors.findAll()) {
                books.findByAuthor(author);
            }
        }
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

        @Transactional
        public void seedPlays(int count, int sponsorsEach) {
            List<Publisher> sponsors = em.createQuery("select p from Publisher p order by p.id", Publisher.class)
                    .setMaxResults(sponsorsEach).getResultList();
            List<Author> authors = em.createQuery("select a from Author a order by a.id", Author.class).getResultList();
            for (int i = 0; i < count; i++) {
                Play play = new Play();
                play.cast.sponsors.addAll(sponsors);
                play.director = authors.get(i % authors.size());
                em.persist(play);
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

        @Transactional(readOnly = true)
        public long firstPublisherId() {
            return em.createQuery("select min(p.id) from Publisher p", Long.class).getSingleResult();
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
