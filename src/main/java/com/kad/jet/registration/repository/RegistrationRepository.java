package com.kad.jet.registration.repository;

import com.kad.jet.registration.model.Registration;
import com.kad.jet.registration.model.RegistrationStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface RegistrationRepository extends JpaRepository<Registration, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Registration r WHERE r.id = :registrationId")
    Optional<Registration> findByIdWithLock(@Param("registrationId") UUID registrationId);

    Optional<Registration> findByStudentIdAndSemesterId(
            UUID studentId,
            UUID semesterId
    );

    Page<Registration> findByStatus(RegistrationStatus status, Pageable pageable);

    List<Registration> findByStudentId(UUID studentId);

    boolean existsByStudentIdAndSemesterId(
            UUID studentId,
            UUID semesterId
    );


    Page<Registration> findAll(Pageable pageable);

    // All registrations for a semester
    List<Registration> findBySemesterId(UUID semesterId);
}
