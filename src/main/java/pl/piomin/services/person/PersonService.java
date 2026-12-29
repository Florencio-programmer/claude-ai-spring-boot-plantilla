package pl.piomin.services.person;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class PersonService {

    private static final Logger log = LoggerFactory.getLogger(PersonService.class);

    private final PersonRepository repository;

    public PersonService(PersonRepository repository) {
        this.repository = repository;
    }

    public Page<PersonResponse> findAll(Pageable pageable) {
        return repository.findAll(pageable).map(PersonResponse::from);
    }

    public PersonResponse findById(Long id) {
        return PersonResponse.from(get(id));
    }

    @Transactional
    public PersonResponse create(PersonCreateRequest r) {
        Person person = repository.saveAndFlush(
                new Person(r.firstName(), r.lastName(), r.email(), r.phone(), r.dateOfBirth()));
        log.info("Person created id={}", person.getId());
        return PersonResponse.from(person);
    }

    @Transactional
    public PersonResponse update(Long id, PersonUpdateRequest r) {
        Person person = get(id);
        if (!person.getVersion().equals(r.version())) {
            throw new OptimisticLockingFailureException("Stale version for person " + id);
        }
        person.update(r.firstName(), r.lastName(), r.email(), r.phone(), r.dateOfBirth());
        repository.flush();
        log.info("Person updated id={}", id);
        return PersonResponse.from(person);
    }

    @Transactional
    public void delete(Long id) {
        repository.delete(get(id));
        log.info("Person deleted id={}", id);
    }

    private Person get(Long id) {
        return repository.findById(id).orElseThrow(
                () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Person " + id + " not found"));
    }
}
