package com.process.clash.adapter.persistence.user.user;

import com.process.clash.application.compete.rival.rival.data.AbleRivalInfoForRival;
import com.process.clash.domain.user.user.enums.UserStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.Set;

@Repository
public interface UserJpaRepository extends JpaRepository<UserJpaEntity, Long> {

    Optional<UserJpaEntity> findByUsername(String username);

    boolean existsByUsername(String username);

    boolean existsByEmail(String email);

    List<UserJpaEntity> findByIdIn(List<Long> ids);

    Optional<UserJpaEntity> findByEmail(String email);

    List<UserJpaEntity> findByIdIn(Set<Long> ids);

    @Query("""
        select new com.process.clash.application.compete.rival.rival.data.AbleRivalInfoForRival(
            u.id,
            u.username,
            u.name,
            ug.gitHubId,
            u.profileImage
        )
        from UserJpaEntity u
        left join UserGitHubJpaEntity ug on u.id = ug.user.id
        where u.id not in :excludedUserIds
    """)
    List<AbleRivalInfoForRival> findAbleRivalsWithUserInfo(
            @Param("excludedUserIds") List<Long> excludedUserIds
    );

    @Query(value = "SELECT * FROM users WHERE id = :id", nativeQuery = true)
    Optional<UserJpaEntity> findByIdIncludingDeleted(@Param("id") Long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserJpaEntity u where u.id = :id")
    Optional<UserJpaEntity> findByIdForUpdate(@Param("id") Long id);

    // 여러 행을 잠글 때는 교착을 막기 위해 항상 ID 순서로 잠근다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserJpaEntity u where u.id in :ids order by u.id")
    List<UserJpaEntity> findAllByIdsForUpdate(@Param("ids") List<Long> ids);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from UserJpaEntity u where u.userStatus = :userStatus order by u.id")
    List<UserJpaEntity> findAllByUserStatusForUpdate(@Param("userStatus") UserStatus userStatus);

    List<UserJpaEntity> findAllByUserStatusOrderByTotalExpDesc(UserStatus userStatus);
}
