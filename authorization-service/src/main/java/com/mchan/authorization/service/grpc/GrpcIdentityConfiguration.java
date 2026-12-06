package com.mchan.authorization.service.grpc;

import com.mchan.authorization.service.authorization.components.ClientCredentialsComponent;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies;
import com.mchan.authorization.service.authorization.components.OauthTokensComponent;
import io.grpc.BindableService;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Enables a separate mTLS-only gRPC listener without changing HTTP OAuth. */
@Configuration
@ConditionalOnProperty(name = "app.grpc.enabled", havingValue = "true")
public class GrpcIdentityConfiguration {
    /** Owns the opt-in listener; missing TLS files fail startup. */
    @Bean(initMethod = "start", destroyMethod = "close")
    public GrpcEndpoint identityGrpcEndpoint(OauthTokensComponent tokens, ClientCredentialsComponent credentials,
        LedgerApplicationPolicies policies,
        @Value("${app.grpc.ledger-policy.enabled:false}") boolean policyEnabled,
        @Value("${app.grpc.ledger-policy.accounts-client:}") String accountsClient,
        @Value("${app.grpc.ledger-policy.suppliers-client:}") String suppliersClient,
        @Value("${app.oauth.issuer}") String issuer,
        @Value("${app.grpc.host:127.0.0.1}") String host, @Value("${app.grpc.port:9094}") int port,
        @Value("${app.grpc.cert}") String cert, @Value("${app.grpc.key}") String key,
        @Value("${app.grpc.ca}") String ca, @Value("${app.grpc.trust-domain}") String trustDomain) throws Exception {
        if (!trustDomain.matches("[a-z0-9.-]+")) {
            throw new IllegalArgumentException("A valid gRPC trust domain is required");
        }
        List<BindableService> services = new ArrayList<>();
        services.add(new GrpcIdentityService(tokens));
        if (policyEnabled) {
            services.add(new GrpcLedgerApplicationPolicy(policies, tokens, issuer, accountsClient, suppliersClient));
        }
        return new GrpcEndpoint(host, port, cert, key, ca, services,
            new RecipientAuthentication(credentials, trustDomain));
    }
}
