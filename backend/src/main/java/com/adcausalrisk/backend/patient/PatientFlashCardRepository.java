package com.adcausalrisk.backend.patient;

import com.adcausalrisk.backend.patient.entity.PatientFlashCard;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface PatientFlashCardRepository extends JpaRepository<PatientFlashCard, Long> {

    List<PatientFlashCard> findByMemoIdOrderByCreatedAtAscIdAsc(Long memoId);

    Optional<PatientFlashCard> findByIdAndMemoId(Long id, Long memoId);

    void deleteByMemoId(Long memoId);

    long countByMemoId(Long memoId);

    @Query("""
            SELECT c FROM PatientFlashCard c
            JOIN PatientMemo m ON m.id = c.memoId
            WHERE m.userId = :userId AND c.nextReviewAt <= :now
            ORDER BY CASE WHEN c.cardState = NEW THEN 0
                          WHEN c.cardState = REVIEW THEN 1 ELSE 2 END,
                     c.nextReviewAt, c.id
            """)
    List<PatientFlashCard> findDueForUser(@Param("userId") long userId, @Param("now") Instant now,
                                         Pageable page);
}
