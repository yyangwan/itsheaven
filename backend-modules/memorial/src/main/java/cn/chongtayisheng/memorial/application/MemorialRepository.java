package cn.chongtayisheng.memorial.application;

import cn.chongtayisheng.memorial.domain.Memorial;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MemorialRepository {
    Memorial save(Memorial memorial);

    Memorial update(Memorial memorial);

    Optional<Memorial> findById(UUID id);

    List<Memorial> findByOwnerId(UUID ownerId, int limit);
}
