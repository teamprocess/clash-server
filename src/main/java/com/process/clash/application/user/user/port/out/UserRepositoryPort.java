package com.process.clash.application.user.user.port.out;

import com.process.clash.application.compete.rival.rival.data.AbleRivalInfoForRival;
import com.process.clash.domain.user.user.entity.User;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface UserRepositoryPort {
    User save(User user);
    void saveAll(List<User> users);
    void saveAndFlush(User user);
    Optional<User> findById(Long id);
    Optional<User> findByIdForUpdate(Long id);
    Optional<User> findByUsername(String username);

    boolean existsByUsername(String username);

    boolean existsByEmail(String email);

    List<AbleRivalInfoForRival> findAbleRivalsWithUserInfo(List<Long> excludedUserIds);

    Optional<User> findByEmail(String email);

    void flush();

    List<User> findAllByIds(List<Long> ids);
    /** ID 순서로 잠그고, 같은 순서로 돌려준다. */
    List<User> findAllByIdsForUpdate(List<Long> ids);
    /** ID 순서로 잠그고, 같은 순서로 돌려준다. */
    List<User> findAllActiveForUpdate();
    List<User> findByIdIn(Set<Long> ids);
    void deleteById(Long id);
    Optional<User> findByIdIncludingDeleted(Long id);
    List<User> findAllOrderByTotalExpDesc();
}
