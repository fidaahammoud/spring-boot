package pl.piomin.services.account.repository;

import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import pl.piomin.services.account.model.Account;

public interface AccountRepository extends JpaRepository<Account, Long> {

    List<Account> findByCustomerIdOrderById(Long customerId);

    boolean existsByNumber(String number);

    boolean existsByNumberAndIdNot(String number, Long id);

    /**
     * Reads the account and locks its row until the transaction ends (SELECT ... FOR UPDATE),
     * so two concurrent withdrawals cannot both read the same balance and lose an update.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.id = :id")
    Optional<Account> findByIdForUpdate(@Param("id") Long id);

}
