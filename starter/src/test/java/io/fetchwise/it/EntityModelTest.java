package io.fetchwise.it;

import static org.assertj.core.api.Assertions.assertThat;

import io.fetchwise.model.AssociationPath;
import io.fetchwise.model.EntityModel;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(classes = Fixture.App.class, properties = {
        "fetchwise.mode=OBSERVE",
        "spring.jpa.hibernate.ddl-auto=create-drop"})
class EntityModelTest {

    @Autowired EntityManagerFactory emf;

    private List<String> paths(Class<?> root) {
        return new EntityModel(emf, 2).pathsFor(root).stream().map(AssociationPath::path).toList();
    }

    @Test
    void pathsGoTwoHopsDeep() {
        assertThat(paths(Fixture.Author.class))
                .contains("publisher", "books", "books.editor", "books.reviews")
                .allMatch(p -> p.split("\\.").length <= 2);
    }

    @Test
    void backReferencesAreSkippedFromTheInverseSide() {
        // Author.books is mappedBy "author": books.author leads straight back to the root.
        assertThat(paths(Fixture.Author.class)).doesNotContain("books.author");
        assertThat(paths(Fixture.Book.class)).doesNotContain("reviews.book");
    }

    @Test
    void entitiesWithAnEmbeddedIdAreLeftAlone() {
        assertThat(paths(Fixture.Shelf.class)).isEmpty();
    }

    @Test
    void pathsToSiblingsAreKept() {
        // From a book, author.books is the author's other books: different rows the app may read.
        assertThat(paths(Fixture.Book.class)).contains("author", "author.publisher", "author.books");
        assertThat(paths(Fixture.Review.class)).contains("book", "book.author", "book.reviews");
    }
}
