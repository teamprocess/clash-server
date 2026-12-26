package com.process.clash.adapter.persistence.rival.battle;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface BattleJpaRepository extends JpaRepository<BattleJpaEntity, Long> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from BattleJpaEntity b where b.id = :id")
    Optional<BattleJpaEntity> findByIdForUpdate(@Param("id") Long id);

    /**
     * 유저가 진행 중인 배틀이 있는지 확인 (만료된 IN_PROGRESS는 제외)
     */
    @Query(value = """
        SELECT CASE WHEN COUNT(*) > 0 THEN TRUE ELSE FALSE END
        FROM battles b
        LEFT JOIN rivals r ON b.fk_rival_id = r.id
        WHERE b.battle_status NOT IN ('REJECTED', 'PENDING', 'DONE', 'CANCELED')
          AND (r.fk_first_user_id = :userId OR r.fk_second_user_id = :userId)
          AND (b.end_at IS NULL OR b.end_at > NOW())
    """, nativeQuery = true)
    boolean existsActiveBattleByUserId(@Param("userId") Long userId);

    @Query(value = """
        SELECT CASE WHEN COUNT(*) > 0 THEN TRUE ELSE FALSE END
        FROM battles b
        WHERE b.battle_status NOT IN ('DONE', 'REJECTED', 'CANCELED')
          AND b.fk_rival_id = :rivalId
          AND b.id NOT IN (
                  SELECT ba.id
                  FROM battles ba
                  WHERE ba.fk_rival_id = :rivalId
                      AND ba.battle_status = 'PENDING'
              )
          AND (b.end_at IS NULL OR b.end_at > NOW())
    """, nativeQuery = true)
    boolean existsActiveBattleByRivalId(@Param("rivalId") Long rivalId);

    /**
     * 유저 관련 모든 배틀 조회
     */
    @Query(value = """
        SELECT b.*
        FROM battles b
        LEFT JOIN rivals r ON b.fk_rival_id = r.id
        WHERE (r.fk_first_user_id = :userId OR r.fk_second_user_id = :userId)
            AND b.battle_status NOT IN ('REJECTED', 'PENDING', 'CANCELED')
        ORDER BY b.started_at DESC
    """, nativeQuery = true)
    List<BattleJpaEntity> findByUserIdWithOutRejected(@Param("userId") Long userId);

    /**
     * 라이벌에 대한 PENDING 배틀 신청 존재 여부
     */
    @Query(value = """
        SELECT CASE WHEN COUNT(*) > 0 THEN TRUE ELSE FALSE END
        FROM battles b
        WHERE b.fk_rival_id = :rivalId
          AND b.battle_status = 'PENDING'
    """, nativeQuery = true)
    boolean existsPendingBattleByRivalId(@Param("rivalId") Long rivalId);

    /**
     * 유저 탈퇴 시 해당 유저가 속한 모든 진행 중인 배틀 REJECTED 처리
     */
    @Modifying
    @Query(value = """
        UPDATE battles b
        SET b.battle_status = 'REJECTED'
        FROM rivals r
        WHERE b.fk_rival_id = r.id
          AND (r.fk_first_user_id = :userId OR r.fk_second_user_id = :userId)
          AND b.battle_status NOT IN ('DONE', 'REJECTED')
    """, nativeQuery = true)
    void rejectAllActiveBattlesByUserId(@Param("userId") Long userId);

    /**
     * 라이벌 삭제 시 해당 라이벌의 모든 활성 배틀 REJECTED 처리
     */
    @Modifying
    @Query(value = """
        UPDATE battles
        SET battle_status = 'REJECTED'
        WHERE fk_rival_id = :rivalId
          AND battle_status NOT IN ('DONE', 'REJECTED', 'CANCELED')
    """, nativeQuery = true)
    void rejectAllActiveBattlesByRivalId(@Param("rivalId") Long rivalId);

    /**
     * 유저 관련 진행 중인 배틀 조회 (Optional)
     */
    @Query(value = """
        SELECT b.*
        FROM battles b
        LEFT JOIN rivals r ON b.fk_rival_id = r.id
        WHERE b.battle_status NOT IN ('DONE', 'REJECTED')
          AND (r.fk_first_user_id = :userId OR r.fk_second_user_id = :userId)
        LIMIT 1
    """, nativeQuery = true)
    Optional<BattleJpaEntity> findActiveByUserId(@Param("userId") Long userId);

    /**
     * 종료 시각이 지났으나 아직 IN_PROGRESS 상태인 배틀 조회 → DONE 처리 (스케줄러용)
     * soft-delete된 라이벌(fk_rival_id IS NULL)은 제외
     * 조회 경로가 먼저 잠근 배틀은 기다린 뒤 조건을 다시 확인하므로, 이미 DONE이 됐으면 결과에서 빠진다
     */
    @Query(value = """
        SELECT b.*
        FROM battles b
        WHERE b.battle_status = 'IN_PROGRESS'
          AND b.fk_rival_id IS NOT NULL
          AND b.end_at < NOW()
        ORDER BY b.id
        FOR UPDATE
    """, nativeQuery = true)
    List<BattleJpaEntity> findExpiredInProgressBattlesForUpdate();

    /**
     * 유저 관련 PENDING 상태 배틀 신청 목록 조회
     */
    @Query(value = """
        SELECT b.*
        FROM battles b
        LEFT JOIN rivals r ON b.fk_rival_id = r.id
        WHERE (r.fk_first_user_id = :userId OR r.fk_second_user_id = :userId)
            AND b.battle_status = 'PENDING'
        ORDER BY b.created_at DESC
    """, nativeQuery = true)
    List<BattleJpaEntity> findPendingBattlesByUserId(@Param("userId") Long userId);
}