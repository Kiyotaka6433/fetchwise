package io.fetchwise.outside;

import java.util.List;
import org.springframework.data.repository.ListCrudRepository;

/** Stands in for library code: it calls a repository but lives outside the application's packages. */
public final class ThirdPartyHelper {

    private ThirdPartyHelper() {
    }

    public static <T> List<T> loadAll(ListCrudRepository<T, ?> repository) {
        return repository.findAll();
    }
}
