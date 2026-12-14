package com.kad.jet.finance.repository;

import com.kad.jet.finance.model.CreditBalance;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface CreditBalanceRepository extends JpaRepository<CreditBalance, UUID> {
    List<CreditBalance> findByStudentIdAndIsAppliedFalseOrderByCreatedAtAscIdAsc(
            UUID studentId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT credit FROM CreditBalance credit " +
            "WHERE credit.student.id = :studentId " +
            "AND credit.isApplied = false " +
            "ORDER BY credit.createdAt ASC, credit.id ASC")
    List<CreditBalance> findUnappliedByStudentIdForUpdate(
            @Param("studentId") UUID studentId);

    List<CreditBalance> findByStudentIdAndSourceSemesterId(UUID studentId, UUID sourceSemesterId);
}
