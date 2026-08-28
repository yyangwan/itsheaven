package cn.chongtayisheng.api.memorial;

import cn.chongtayisheng.memorial.application.MemorialRepository;
import cn.chongtayisheng.memorial.domain.Memorial;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcMemorialRepository implements MemorialRepository {
    private final NamedParameterJdbcTemplate jdbc;
    private final TextCipher cipher;

    public JdbcMemorialRepository(NamedParameterJdbcTemplate jdbc, TextCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @Override
    public Memorial save(Memorial memorial) {
        var params = Map.<String, Object>ofEntries(
                Map.entry("id", memorial.id()),
                Map.entry("ownerId", memorial.ownerId()),
                Map.entry("sourceType", memorial.sourceType().name()),
                Map.entry("status", memorial.status().name()),
                Map.entry("privacyLevel", memorial.privacyLevel().name()),
                Map.entry("planType", memorial.planType().name()),
                Map.entry("retentionUntil", Timestamp.from(memorial.retentionUntil())),
                Map.entry("createdAt", Timestamp.from(memorial.createdAt())),
                Map.entry("updatedAt", Timestamp.from(memorial.updatedAt())));
        jdbc.update("""
                INSERT INTO memorial (
                    id, owner_id, source_type, status, privacy_level, plan_type,
                    retention_until, created_at, updated_at, version)
                VALUES (
                    :id, :ownerId, :sourceType, :status, :privacyLevel, :planType,
                    :retentionUntil, :createdAt, :updatedAt, 0)
                """, params);

        var pet = memorial.pet();
        var petParams = new java.util.HashMap<String, Object>();
        petParams.put("memorialId", memorial.id());
        petParams.put("name", cipher.encrypt(pet.name()));
        petParams.put("species", pet.species());
        petParams.put("breed", cipher.encrypt(pet.breed()));
        petParams.put("sex", pet.sex());
        petParams.put("birthDate", pet.birthDate() == null ? null : Date.valueOf(pet.birthDate()));
        petParams.put("birthPrecision", pet.birthDate() == null ? null : "DAY");
        petParams.put("deathDate", pet.deathDate() == null ? null : Date.valueOf(pet.deathDate()));
        petParams.put("deathPrecision", pet.deathDate() == null ? null : "DAY");
        petParams.put("epitaph", cipher.encrypt(pet.epitaph()));
        petParams.put("updatedAt", Timestamp.from(memorial.updatedAt()));
        jdbc.update("""
                INSERT INTO pet_profile (
                    memorial_id, name_ciphertext, species, breed_ciphertext, sex,
                    birth_value, birth_precision, death_value, death_precision,
                    epitaph_ciphertext, updated_at)
                VALUES (
                    :memorialId, :name, :species, :breed, :sex,
                    :birthDate, :birthPrecision,
                    :deathDate, :deathPrecision,
                    :epitaph, :updatedAt)
                """, petParams);
        return memorial;
    }

    @Override
    public Memorial update(Memorial memorial) {
        jdbc.update("""
                UPDATE memorial
                   SET updated_at = :updatedAt,
                       version = version + 1
                 WHERE id = :id
                   AND owner_id = :ownerId
                   AND status <> 'DELETED'
                """, Map.of(
                "id", memorial.id(),
                "ownerId", memorial.ownerId(),
                "updatedAt", Timestamp.from(memorial.updatedAt())));

        var pet = memorial.pet();
        var petParams = new java.util.HashMap<String, Object>();
        petParams.put("memorialId", memorial.id());
        petParams.put("name", cipher.encrypt(pet.name()));
        petParams.put("species", pet.species());
        petParams.put("breed", cipher.encrypt(pet.breed()));
        petParams.put("sex", pet.sex());
        petParams.put("birthDate", pet.birthDate() == null ? null : Date.valueOf(pet.birthDate()));
        petParams.put("birthPrecision", pet.birthDate() == null ? null : "DAY");
        petParams.put("deathDate", pet.deathDate() == null ? null : Date.valueOf(pet.deathDate()));
        petParams.put("deathPrecision", pet.deathDate() == null ? null : "DAY");
        petParams.put("epitaph", cipher.encrypt(pet.epitaph()));
        petParams.put("updatedAt", Timestamp.from(memorial.updatedAt()));
        jdbc.update("""
                UPDATE pet_profile
                   SET name_ciphertext = :name,
                       species = :species,
                       breed_ciphertext = :breed,
                       sex = :sex,
                       birth_value = :birthDate,
                       birth_precision = :birthPrecision,
                       death_value = :deathDate,
                       death_precision = :deathPrecision,
                       epitaph_ciphertext = :epitaph,
                       updated_at = :updatedAt
                 WHERE memorial_id = :memorialId
                """, petParams);
        return findById(memorial.id()).orElse(memorial);
    }

    @Override
    public Optional<Memorial> findById(UUID id) {
        return jdbc.query("""
                SELECT m.id, m.owner_id, m.source_type, m.status, m.privacy_level,
                       m.plan_type, m.retention_until, m.version, m.created_at, m.updated_at,
                       p.name_ciphertext, p.species, p.breed_ciphertext, p.sex,
                       p.birth_value, p.death_value, p.epitaph_ciphertext
                  FROM memorial m
                  JOIN pet_profile p ON p.memorial_id = m.id
                 WHERE m.id = :id AND m.status <> 'DELETED'
                """, Map.of("id", id), this::map).stream().findFirst();
    }

    @Override
    public List<Memorial> findByOwnerId(UUID ownerId, int limit) {
        return jdbc.query("""
                SELECT m.id, m.owner_id, m.source_type, m.status, m.privacy_level,
                       m.plan_type, m.retention_until, m.version, m.created_at, m.updated_at,
                       p.name_ciphertext, p.species, p.breed_ciphertext, p.sex,
                       p.birth_value, p.death_value, p.epitaph_ciphertext
                  FROM memorial m
                  JOIN pet_profile p ON p.memorial_id = m.id
                 WHERE m.owner_id = :ownerId
                   AND m.status <> 'DELETED'
                 ORDER BY m.updated_at DESC, m.id DESC
                 LIMIT :limit
                """, Map.of("ownerId", ownerId, "limit", limit), this::map);
    }

    private Memorial map(ResultSet resultSet, int rowNumber) throws SQLException {
        var pet = new Memorial.PetProfile(
                cipher.decrypt(resultSet.getBytes("name_ciphertext")),
                resultSet.getString("species"),
                cipher.decrypt(resultSet.getBytes("breed_ciphertext")),
                resultSet.getString("sex"),
                resultSet.getObject("birth_value", java.time.LocalDate.class),
                resultSet.getObject("death_value", java.time.LocalDate.class),
                cipher.decrypt(resultSet.getBytes("epitaph_ciphertext")));
        return new Memorial(
                resultSet.getObject("id", UUID.class),
                resultSet.getObject("owner_id", UUID.class),
                Memorial.SourceType.valueOf(resultSet.getString("source_type")),
                Memorial.Status.valueOf(resultSet.getString("status")),
                Memorial.PrivacyLevel.valueOf(resultSet.getString("privacy_level")),
                Memorial.PlanType.valueOf(resultSet.getString("plan_type")),
                resultSet.getTimestamp("retention_until").toInstant(),
                resultSet.getInt("version"),
                pet,
                resultSet.getTimestamp("created_at").toInstant(),
                resultSet.getTimestamp("updated_at").toInstant());
    }
}
