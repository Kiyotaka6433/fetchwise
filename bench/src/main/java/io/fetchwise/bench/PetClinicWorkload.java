package io.fetchwise.bench;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * What the PetClinic front desk does all day: look owners up, open their page, and book visits.
 * Every request goes to a server-rendered page, so the template decides what gets read. The sequence
 * depends only on the seed.
 */
final class PetClinicWorkload {

    enum Group {
        LIST("GET /owners?page", 12),
        SEARCH("GET /owners?lastName", 14),
        OWNER("GET /owners/{id}", 30),
        EDIT_OWNER("GET /owners/{id}/edit", 6),
        NEW_PET("GET /owners/{id}/pets/new", 3),
        EDIT_PET("GET /owners/{id}/pets/{petId}/edit", 4),
        VISIT_FORM("GET /owners/{id}/pets/{petId}/visits/new", 8),
        BOOK_VISIT("POST /owners/{id}/pets/{petId}/visits/new", 4),
        VETS("GET /vets.html", 4);

        final String label;
        final int weight;

        Group(String label, int weight) {
            this.label = label;
            this.weight = weight;
        }
    }

    private static final String FORM = "application/x-www-form-urlencoded";
    private static final LocalDate FIRST_BOOKING = LocalDate.of(2099, 1, 1);

    private final PetClinicWorld world;
    private final Random random;
    private final int totalWeight;
    private int bookings;

    PetClinicWorkload(PetClinicWorld world, long seed) {
        this.world = world;
        this.random = new Random(seed);
        int sum = 0;
        for (Group g : Group.values()) {
            sum += g.weight;
        }
        this.totalWeight = sum;
    }

    List<Request> next(int n) {
        List<Request> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            out.add(next());
        }
        return out;
    }

    private Request next() {
        int x = random.nextInt(totalWeight);
        Group group = Group.values()[0];
        for (Group g : Group.values()) {
            x -= g.weight;
            if (x < 0) {
                group = g;
                break;
            }
        }
        int o = world.ownerPopularity.sample(random);
        int owner = world.ownerIds.get(o);
        List<Integer> pets = world.petIds.get(o);
        int pet = pets.get(random.nextInt(pets.size()));
        String surname = PetClinicWorld.SURNAMES.get(world.surnamePopularity.sample(random));
        int listPage = 1 + Math.min(79, (int) (random.nextDouble() * random.nextDouble() * 80));
        String base = "/owners/" + owner;
        return switch (group) {
            case LIST -> Request.get(group.label, "/owners?page=" + listPage, null);
            case SEARCH -> Request.get(group.label, "/owners?lastName=" + surname + "&page=1", null);
            case OWNER -> Request.get(group.label, base, null);
            case EDIT_OWNER -> Request.get(group.label, base + "/edit", null);
            case NEW_PET -> Request.get(group.label, base + "/pets/new", null);
            case EDIT_PET -> Request.get(group.label, base + "/pets/" + pet + "/edit", null);
            case VISIT_FORM -> Request.get(group.label, base + "/pets/" + pet + "/visits/new", null);
            case BOOK_VISIT -> new Request(group.label, "POST", base + "/pets/" + pet + "/visits/new",
                    "date=" + FIRST_BOOKING.plusDays(bookings) + "&description=booked+" + (bookings++)
                            + "&petId=" + pet, FORM, null);
            case VETS -> Request.get(group.label, "/vets.html?page=" + (1 + random.nextInt(2)), null);
        };
    }
}
