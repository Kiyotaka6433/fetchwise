package io.fetchwise.bench;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import javax.sql.DataSource;

/**
 * PetClinic's data set, generated from a seed and inserted with JDBC on top of the app's own
 * {@code data.sql} (10 owners, 6 vets, 6 pet types). Generated rows start at id 1000, so rows the
 * app inserts through its identity columns never collide with them.
 */
final class PetClinicWorld {

    static final int OWNERS = 400;
    static final int MAX_PETS = 4;
    static final int MAX_VISITS = 6;
    static final int TYPES = 6;
    static final int ID_BASE = 1000;
    static final LocalDate EPOCH = LocalDate.of(2020, 1, 1);

    /** Surnames are shared by many owners, so a search by last name returns several pages. */
    static final List<String> SURNAMES = List.of("Smith", "Johnson", "Williams", "Brown", "Jones", "Garcia",
            "Miller", "Davis", "Rodriguez", "Martinez", "Hernandez", "Lopez", "Gonzalez", "Wilson", "Anderson",
            "Thomas", "Taylor", "Moore", "Jackson", "Martin", "Lee", "Perez", "Thompson", "White", "Harris",
            "Sanchez", "Clark", "Ramirez", "Lewis", "Robinson");
    private static final List<String> FIRST = List.of("James", "Mary", "Robert", "Patricia", "John", "Jennifer",
            "Michael", "Linda", "David", "Elizabeth", "William", "Barbara", "Richard", "Susan", "Joseph", "Jessica");
    private static final List<String> PET_NAMES = List.of("Leo", "Basil", "Rosy", "Jewel", "Iggy", "George",
            "Samantha", "Max", "Lucky", "Mulligan", "Freddy", "Sly", "Bella", "Luna", "Charlie", "Milo", "Daisy");

    final List<Integer> ownerIds = new ArrayList<>();
    /** Pet ids per owner, in the same order as {@link #ownerIds}. */
    final List<List<Integer>> petIds = new ArrayList<>();
    final Zipf ownerPopularity = new Zipf(OWNERS, 0.9);
    final Zipf surnamePopularity = new Zipf(SURNAMES.size(), 1.0);

    private final Random random;

    PetClinicWorld(long seed) {
        this.random = new Random(seed);
    }

    void insert(DataSource dataSource) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try (PreparedStatement owner = c.prepareStatement(
                    "insert into owners (id, first_name, last_name, address, city, telephone) values (?, ?, ?, ?, ?, ?)");
                 PreparedStatement pet = c.prepareStatement(
                         "insert into pets (id, name, birth_date, type_id, owner_id) values (?, ?, ?, ?, ?)");
                 PreparedStatement visit = c.prepareStatement(
                         "insert into visits (id, pet_id, visit_date, description) values (?, ?, ?, ?)")) {
                int petId = ID_BASE;
                int visitId = ID_BASE;
                for (int o = 0; o < OWNERS; o++) {
                    int ownerId = ID_BASE + o;
                    ownerIds.add(ownerId);
                    owner.setInt(1, ownerId);
                    owner.setString(2, FIRST.get(random.nextInt(FIRST.size())));
                    owner.setString(3, SURNAMES.get(surnamePopularity.sample(random)));
                    owner.setString(4, (100 + o) + " Main St.");
                    owner.setString(5, "Madison");
                    owner.setString(6, String.format("608555%04d", o));
                    owner.addBatch();

                    List<Integer> pets = new ArrayList<>();
                    int petCount = 1 + random.nextInt(MAX_PETS);
                    List<String> names = new ArrayList<>(PET_NAMES);
                    for (int p = 0; p < petCount; p++) {
                        int id = petId++;
                        pets.add(id);
                        pet.setInt(1, id);
                        pet.setString(2, names.remove(random.nextInt(names.size())));
                        pet.setDate(3, Date.valueOf(EPOCH.minusDays(random.nextInt(3000))));
                        pet.setInt(4, 1 + random.nextInt(TYPES));
                        pet.setInt(5, ownerId);
                        pet.addBatch();
                        int visits = random.nextInt(MAX_VISITS + 1);
                        for (int v = 0; v < visits; v++) {
                            visit.setInt(1, visitId++);
                            visit.setInt(2, id);
                            visit.setDate(3, Date.valueOf(EPOCH.plusDays(random.nextInt(1500))));
                            visit.setString(4, "checkup " + v);
                            visit.addBatch();
                        }
                    }
                    petIds.add(pets);
                }
                owner.executeBatch();
                pet.executeBatch();
                visit.executeBatch();
            }
            c.commit();
        }
    }
}
