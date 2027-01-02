package com.automationcenter.config;

import com.automationcenter.converter.AesGcmConverter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Idempotent upgrades for databases created by earlier versions. Hibernate only adds
 * columns, so widening types and encrypting values already stored in plaintext happens here. Runs before
 * scheduled tasks and queue listeners start, so none of them sees the old data.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class StartupMigration implements SmartInitializingSingleton {

    private record SecretColumn(String table, String column) {}

    private static final List<SecretColumn> SECRET_COLUMNS = List.of(
            new SecretColumn("users", "infisical_client_secret"),
            new SecretColumn("users", "webhook_secret"),
            new SecretColumn("deployments", "application_configs"),
            new SecretColumn("deployments", "repo_configs"));

    private final JdbcTemplate jdbc;
    private final AesGcmConverter converter;

    @Override
    @Transactional
    public void afterSingletonsInstantiated() {
        jdbc.execute("ALTER TABLE container_env_vars ALTER COLUMN env_value TYPE TEXT");
        encryptPlaintextSecrets();
        ensureAdminExists();
        disableProxyCommandsOfNonAdmins();
    }

    private void encryptPlaintextSecrets() {
        int migrated = 0;
        for (SecretColumn c : SECRET_COLUMNS) {
            var rows = jdbc.queryForList("SELECT id, " + c.column() + " AS secret FROM " + c.table()
                    + " WHERE " + c.column() + " IS NOT NULL AND " + c.column() + " NOT LIKE 'ENC:%'");
            for (var row : rows) {
                jdbc.update("UPDATE " + c.table() + " SET " + c.column() + " = ? WHERE id = ?",
                        converter.convertToDatabaseColumn((String) row.get("secret")), row.get("id"));
                migrated++;
            }
        }
        var envRows = jdbc.queryForList("SELECT container_deployment_id, env_key, env_value FROM container_env_vars"
                + " WHERE env_value IS NOT NULL AND env_value NOT LIKE 'ENC:%'");
        for (var row : envRows) {
            jdbc.update("UPDATE container_env_vars SET env_value = ? WHERE container_deployment_id = ? AND env_key = ?",
                    converter.convertToDatabaseColumn((String) row.get("env_value")),
                    row.get("container_deployment_id"), row.get("env_key"));
            migrated++;
        }
        if (migrated > 0) log.info("Encrypted {} secret value(s) that were stored in plaintext", migrated);
    }

    /** Installs that predate roles have no administrator: the oldest real account becomes one. */
    private void ensureAdminExists() {
        int promoted = jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ("
                + "SELECT MIN(id) FROM users WHERE email <> ?)"
                + " AND NOT EXISTS (SELECT 1 FROM users WHERE role = 'ADMIN')", DataSeeder.DEMO_EMAIL);
        if (promoted > 0) log.warn("No administrator found: promoted the oldest account to ADMIN");
    }

    /** A proxy command runs on the Arise host, so only administrators may have one. */
    private void disableProxyCommandsOfNonAdmins() {
        int disabled = jdbc.update("UPDATE machines SET tunnel_type = 'DIRECT' WHERE tunnel_type = 'PROXY_COMMAND'"
                + " AND owner_id IN (SELECT id FROM users WHERE role <> 'ADMIN')");
        if (disabled > 0) log.warn("Disabled the proxy command of {} machine(s) owned by non-administrators", disabled);
    }
}
