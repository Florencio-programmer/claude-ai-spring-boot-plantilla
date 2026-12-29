package pl.piomin.services.person;

import java.time.LocalDate;

public record PersonResponse(Long id, String firstName, String lastName, String email, String phone,
        LocalDate dateOfBirth, Long version) {

    static PersonResponse from(Person p) {
        return new PersonResponse(p.getId(), p.getFirstName(), p.getLastName(), p.getEmail(), p.getPhone(),
                p.getDateOfBirth(), p.getVersion());
    }
}
