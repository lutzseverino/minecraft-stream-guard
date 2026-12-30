package com.lutzseverino.streamguard.application;

import com.lutzseverino.streamguard.domain.PlayerAccessRecord;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class InMemoryRepository implements PlayerAccessRepository {

  private final Map<UUID, PlayerAccessRecord> records = new ConcurrentHashMap<>();

  public InMemoryRepository(Map<UUID, PlayerAccessRecord> records) {
    this.records.putAll(records);
  }

  @Override
  public PlayerAccessRecord getOrCreate(UUID playerId, String playerName) {
    return records.getOrDefault(playerId, PlayerAccessRecord.empty(playerId, playerName));
  }

  @Override
  public Optional<PlayerAccessRecord> find(UUID playerId) {
    return Optional.ofNullable(records.get(playerId));
  }

  @Override
  public void save(PlayerAccessRecord accessRecord) {
    records.put(accessRecord.playerId(), accessRecord);
  }

  @Override
  public boolean saveIfUnchanged(PlayerAccessUpdate update) {
    return records.replace(update.expected().playerId(), update.expected(), update.updated());
  }
}
