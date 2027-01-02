package com.automationcenter.repository;

import com.automationcenter.entity.Machine;
import com.automationcenter.entity.MachineStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface MachineRepository extends JpaRepository<Machine, Long> {
    List<Machine> findByOwnerId(Long ownerId);
    Optional<Machine> findByIdAndOwnerId(Long id, Long ownerId);

    /** Touches only the status: saving the whole entity after a slow ping would undo edits made meanwhile. */
    @Transactional
    @Modifying
    @Query("update Machine m set m.status = :status, m.lastSeen = coalesce(:lastSeen, m.lastSeen) where m.id = :id")
    void updateStatus(Long id, MachineStatus status, LocalDateTime lastSeen);
}
