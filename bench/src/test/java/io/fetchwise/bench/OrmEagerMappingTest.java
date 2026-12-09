package io.fetchwise.bench;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.raeperd.realworld.RealWorldApplication;
import io.github.raeperd.realworld.domain.article.Article;
import io.github.raeperd.realworld.domain.article.comment.Comment;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.hibernate.engine.FetchTiming;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.metamodel.mapping.AttributeMapping;
import org.hibernate.metamodel.mapping.EmbeddableValuedModelPart;
import org.hibernate.persister.entity.EntityPersister;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * The EAGER policy is only "the app as shipped" if {@code orm-eager.xml} really restores the
 * upstream fetch plan. This reads the fetch timing Hibernate resolved for each of the five
 * associations, with and without the mapping file.
 */
class OrmEagerMappingTest {

    private static final List<String> ASSOCIATIONS = List.of(
            "Article.author", "Article.userFavorited", "Article.contents.tags", "Comment.article", "Comment.author");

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
        List<String> args = new java.util.ArrayList<>(List.of(
                "--server.port=0",
                "--spring.main.banner-mode=off",
                "--logging.level.root=WARN",
                "--fetchwise.enabled=false",
                "--spring.datasource.url=jdbc:h2:mem:orm_eager_" + ormEager + ";DB_CLOSE_DELAY=-1"));
        if (ormEager) {
            args.add("--spring.jpa.mapping-resources=META-INF/orm-eager.xml");
        }
        try (ConfigurableApplicationContext ctx = new SpringApplicationBuilder(RealWorldApplication.class)
                .run(args.toArray(String[]::new))) {
            SessionFactoryImplementor sf = ctx.getBean(EntityManagerFactory.class)
                    .unwrap(SessionFactoryImplementor.class);
            Map<String, FetchTiming> out = new TreeMap<>();
            for (String path : ASSOCIATIONS) {
                out.put(path, timing(sf, path));
            }
            assertThat(out).hasSize(ASSOCIATIONS.size());
            return out;
        }
    }

    private static FetchTiming timing(SessionFactoryImplementor sf, String path) {
        String[] parts = path.split("\\.");
        Class<?> root = parts[0].equals("Article") ? Article.class : Comment.class;
        EntityPersister persister = sf.getMappingMetamodel().getEntityDescriptor(root);
        AttributeMapping attribute = persister.findAttributeMapping(parts[1]);
        for (int i = 2; i < parts.length; i++) {
            attribute = ((EmbeddableValuedModelPart) attribute).getEmbeddableTypeDescriptor()
                    .findAttributeMapping(parts[i]);
        }
        return attribute.getMappedFetchOptions().getTiming();
    }
}
