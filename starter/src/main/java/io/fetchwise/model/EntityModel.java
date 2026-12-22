package io.fetchwise.model;

import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.metamodel.Attribute;
import jakarta.persistence.metamodel.EmbeddableType;
import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.ManagedType;
import jakarta.persistence.metamodel.Metamodel;
import jakarta.persistence.metamodel.PluralAttribute;
import jakarta.persistence.metamodel.SingularAttribute;
import jakarta.persistence.metamodel.Type;
import jakarta.persistence.FetchType;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Member;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** Candidate association paths per root entity class, read once from the JPA metamodel. */
public final class EntityModel {

    private final Metamodel metamodel;
    private final int maxDepth;
    private final Map<Class<?>, List<AssociationPath>> cache = new ConcurrentHashMap<>();

    public EntityModel(EntityManagerFactory emf, int maxDepth) {
        this.metamodel = emf.getMetamodel();
        this.maxDepth = maxDepth;
    }

    /** All paths up to {@code maxDepth} from this entity class; empty if it isn't a supported entity. */
    public List<AssociationPath> pathsFor(Class<?> entityClass) {
        return cache.computeIfAbsent(entityClass, this::build);
    }

    /** Entity name for a class, e.g. {@code Article}, if it is a mapped entity. */
    public Optional<String> entityName(Class<?> entityClass) {
        return entity(entityClass).map(EntityType::getName);
    }

    private List<AssociationPath> build(Class<?> entityClass) {
        List<AssociationPath> out = new ArrayList<>();
        entity(entityClass).ifPresent(type -> addPaths(type, null, "", out));
        return List.copyOf(out);
    }

    private Optional<EntityType<?>> entity(Class<?> javaType) {
        try {
            return Optional.of(metamodel.entity(javaType));
        } catch (IllegalArgumentException notAnEntity) {
            return Optional.empty();
        }
    }

    private void addPaths(EntityType<?> owner, AssociationPath parent, String prefix, List<AssociationPath> out) {
        Optional<String> idAttribute = singleId(owner);
        if (idAttribute.isEmpty()) {
            return;
        }
        walk(owner, owner, parent, prefix, "", new ArrayList<>(), idAttribute.get(), out);
    }

    /**
     * The {@code mappedBy} of a collection or one-to-one member, or null. A path that only walks back
     * along it ({@code books.author} from {@code Author}) reaches entities that are already loaded, so
     * it is never a real prefetch candidate and would always look "used".
     */
    private static String mappedBy(Member member) {
        if (!(member instanceof AnnotatedElement element)) {
            return null;
        }
        OneToMany oneToMany = element.getAnnotation(OneToMany.class);
        ManyToMany manyToMany = element.getAnnotation(ManyToMany.class);
        OneToOne oneToOne = element.getAnnotation(OneToOne.class);
        String value = oneToMany != null ? oneToMany.mappedBy()
                : manyToMany != null ? manyToMany.mappedBy()
                : oneToOne != null ? oneToOne.mappedBy() : null;
        return value == null || value.isEmpty() ? null : value;
    }

    /** Whether the association is mapped EAGER: to-ones are by default, collections only if they say so. */
    private static boolean eager(Member member) {
        if (!(member instanceof AnnotatedElement element)) {
            return false;
        }
        ManyToOne manyToOne = element.getAnnotation(ManyToOne.class);
        OneToOne oneToOne = element.getAnnotation(OneToOne.class);
        OneToMany oneToMany = element.getAnnotation(OneToMany.class);
        ManyToMany manyToMany = element.getAnnotation(ManyToMany.class);
        FetchType fetch = manyToOne != null ? manyToOne.fetch()
                : oneToOne != null ? oneToOne.fetch()
                : oneToMany != null ? oneToMany.fetch()
                : manyToMany != null ? manyToMany.fetch() : FetchType.LAZY;
        return fetch == FetchType.EAGER;
    }

    /**
     * Walks one entity's attributes, descending through embeddables. {@code relative} and
     * {@code members} track the path from the owner entity, so {@code contents.tags} comes out with
     * owner {@code Article}.
     */
    private void walk(EntityType<?> owner, ManagedType<?> type, AssociationPath parent, String prefix,
                      String relative, List<Member> members, String idAttribute, List<AssociationPath> out) {
        for (Attribute<?, ?> attribute : type.getAttributes()) {
            Member member = attribute.getJavaMember();
            if (member instanceof AccessibleObject accessible) {
                accessible.setAccessible(true);
            }
            List<Member> chain = new ArrayList<>(members);
            chain.add(member);
            String rel = relative.isEmpty() ? attribute.getName() : relative + "." + attribute.getName();

            if (attribute.getPersistentAttributeType() == Attribute.PersistentAttributeType.EMBEDDED
                    && attribute instanceof SingularAttribute<?, ?> singular
                    && singular.getType() instanceof EmbeddableType<?> embeddable) {
                walk(owner, embeddable, parent, prefix, rel, chain, idAttribute, out);
                continue;
            }
            if (!attribute.isAssociation()) {
                continue;
            }
            if (parent != null && relative.isEmpty() && attribute.getName().equals(parent.mappedBy())) {
                continue; // the back-reference to the parent's owner
            }
            Class<?> target;
            boolean collection;
            if (attribute instanceof PluralAttribute<?, ?, ?> plural) {
                if (plural.getElementType().getPersistenceType() != Type.PersistenceType.ENTITY) {
                    continue;
                }
                target = plural.getElementType().getJavaType();
                collection = true;
            } else {
                target = ((SingularAttribute<?, ?>) attribute).getType().getJavaType();
                collection = false;
            }
            AssociationPath path = new AssociationPath(prefix + rel, parent, owner.getName(), idAttribute,
                    rel, chain, collection, target, mappedBy(member), eager(member));
            out.add(path);
            if (path.depth() < maxDepth) {
                entity(target).ifPresent(t -> addPaths(t, path, path.path() + ".", out));
            }
        }
    }

    /** The id attribute, if it is one basic column; embedded and {@code @IdClass} keys are not supported. */
    private static Optional<String> singleId(EntityType<?> type) {
        if (!type.hasSingleIdAttribute()) {
            return Optional.empty();
        }
        return type.getSingularAttributes().stream()
                .filter(SingularAttribute::isId)
                .filter(id -> id.getType().getPersistenceType() == Type.PersistenceType.BASIC)
                .map(Attribute::getName)
                .findFirst();
    }
}
