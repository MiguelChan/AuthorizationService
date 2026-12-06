package com.mchan.authorization.service.authorization.components;

import static org.assertj.core.api.Assertions.assertThat;

import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Administrator;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Change;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Effect;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Publication;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Target;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Update;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Exercises policy persistence and evaluation against an isolated migrated database. */
@EnabledIfEnvironmentVariable(named = "LEDGER_POLICY_TEST_URL", matches = "jdbc:postgresql://127\\.0\\.0\\.1:[0-9]+/ledger_policy_probe")
class LedgerApplicationPoliciesDatabaseTests {

    @Test
    void exactLedgerPolicy_should_blockAnActiveAllowAndReplayAnEarlierUpdateWithoutReapplyingIt() {
        var dataSource = new DriverManagerDataSource(System.getenv("LEDGER_POLICY_TEST_URL"), "probe", "fixture-only");
        var jdbc = new JdbcTemplate(dataSource);
        var transactions = new TransactionTemplate(new JdbcTransactionManager(dataSource));
        var policies = new LedgerApplicationPolicies(jdbc);
        transactions.executeWithoutResult(transaction -> {
            jdbc.update("""
                INSERT INTO auth_db.profiles VALUES
                  ('operator', 'Operator', 'Test', 'operator@example.com', '1234567890')
                """);
            jdbc.update("""
                INSERT INTO auth_db.applications(application_id,profile_id,app_name,short_description,redirect_url,is_active)
                VALUES (1,'operator','Consumer','consumer','https://consumer.example',true),
                       (2,'operator','Suppliers','suppliers','https://suppliers.example',true),
                       (3,'operator','Accounts','accounts','https://accounts.example',true)
                """);
            jdbc.update("""
                INSERT INTO auth_db.application_endpoints(endpoint_id,application_id,http_method,path,action)
                VALUES (10,2,'POST','/finance.suppliers.v1.SuppliersService/CreateSupplier','suppliers.create'),
                       (11,3,'POST','/finance.other.v1.SuppliersService/CreateSupplier','suppliers.create')
                """);
        });
        var administrator = new Administrator(3, "https://issuer.example", "operator");
        var ledgerA = new Target(1, "suppliers.create", "A");
        var ledgerB = new Target(1, "suppliers.create", "B");
        var allow = new Change(ledgerA, Effect.ALLOW, true);
        String method = "/finance.suppliers.v1.SuppliersService/CreateSupplier";
        assertThat(transactions.<Publication>execute(ignored -> policies.publish(2, "suppliers.create", method)))
            .isEqualTo(Publication.PUBLISHED);
        assertThat(transactions.<Publication>execute(ignored -> policies.publish(2, "suppliers.create", method)))
            .isEqualTo(Publication.PUBLISHED);
        assertThat(transactions.<Publication>execute(ignored -> policies.publish(
            3, "suppliers.create", "/finance.other.v1.SuppliersService/CreateSupplier")))
            .isEqualTo(Publication.CONFLICT);
        assertThat(transactions.<Publication>execute(ignored -> policies.publish(
            2, "suppliers.create", "/finance.suppliers.v1.SuppliersService/Unsupported")))
            .isEqualTo(Publication.CONFLICT);
        assertThat(policies.allows(2, 10, ledgerA)).isFalse();

        assertThat(transactions.<Update>execute(ignored -> policies.set(administrator, "allow", allow))).isEqualTo(Update.APPLIED);
        assertThat(policies.allows(2, 10, ledgerA)).isTrue();
        assertThat(policies.allows(2, 10, ledgerB)).isFalse();
        assertThat(policies.allows(3, 11, ledgerA)).isFalse();
        assertThat(policies.allows(2, 11, ledgerA)).isFalse();

        var block = new Change(ledgerA, Effect.DENY, true);
        assertThat(transactions.<Update>execute(ignored -> policies.set(administrator, "block", block))).isEqualTo(Update.APPLIED);
        assertThat(policies.allows(2, 10, ledgerA)).isFalse();
        assertThat(transactions.<Update>execute(ignored -> policies.set(administrator, "allow", allow))).isEqualTo(Update.REPLAYED);
        assertThat(transactions.<Update>execute(ignored -> policies.set(
            administrator, "block", new Change(ledgerA, Effect.DENY, false)))).isEqualTo(Update.CONFLICT);
        assertThat(policies.allows(2, 10, ledgerA)).isFalse();
        assertThat(transactions.<Update>execute(ignored -> policies.set(
            administrator, "unblock", new Change(ledgerA, Effect.DENY, false)))).isEqualTo(Update.APPLIED);
        assertThat(policies.allows(2, 10, ledgerA)).isTrue();
        assertThat(transactions.<Update>execute(ignored -> policies.set(administrator, "block", block))).isEqualTo(Update.REPLAYED);
        assertThat(policies.allows(2, 10, ledgerA)).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM auth_db.ledger_application_policy_changes", Long.class))
            .isEqualTo(3L);
    }
}
