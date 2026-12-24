package io.fetchwise;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PostLoadEvent;
import org.hibernate.event.spi.PostLoadEventListener;

/** Counts the entities that a {@link Trial} loads. */
final class EntityCounter implements PostLoadEventListener {

    private static final long serialVersionUID = 1L;

    static void install(EntityManagerFactory emf) {
        emf.unwrap(SessionFactoryImplementor.class).getServiceRegistry().getService(EventListenerRegistry.class)
                .appendListeners(EventType.POST_LOAD, new EntityCounter());
    }

    @Override
    public void onPostLoad(PostLoadEvent event) {
        Trial trial = Trial.current();
        if (trial != null) {
            trial.entities++;
        }
    }
}
