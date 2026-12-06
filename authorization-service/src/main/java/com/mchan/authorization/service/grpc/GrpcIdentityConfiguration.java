package com.mchan.authorization.service.grpc;

import com.mchan.authorization.service.authorization.components.ClientCredentialsComponent;
import com.mchan.authorization.service.authorization.components.OauthTokensComponent;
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
        @Value("${app.grpc.host:127.0.0.1}") String host, @Value("${app.grpc.port:9094}") int port,
        @Value("${app.grpc.cert}") String cert, @Value("${app.grpc.key}") String key,
        @Value("${app.grpc.ca}") String ca, @Value("${app.grpc.trust-domain}") String trustDomain) throws Exception {
        if (!trustDomain.matches("[a-z0-9.-]+")) {
            throw new IllegalArgumentException("A valid gRPC trust domain is required");
        }
        return new GrpcEndpoint(host, port, cert, key, ca, new GrpcIdentityService(tokens),
            new RecipientAuthentication(credentials, trustDomain));
    }
}
