package com.mchan.authorization.service.grpc;

import com.finance.identity.v1.EndpointPermission;
import com.finance.identity.v1.IdentityServiceGrpc;
import com.finance.identity.v1.IntrospectAccessTokenRequest;
import com.finance.identity.v1.IntrospectAccessTokenResponse;
import com.finance.identity.v1.Principal;
import com.mchan.authorization.service.authorization.components.OauthTokensComponent;
import com.mchan.authorization.service.authorization.dao.entities.ClientCredentialEntity;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.Map;

/** gRPC adapter reusing the HTTP OAuth flow's exact live validation component. */
public final class GrpcIdentityService extends IdentityServiceGrpc.IdentityServiceImplBase {
    private final OauthTokensComponent tokens;

    /** Reuses persisted issuer/audience/credential/grant version checks. */
    public GrpcIdentityService(OauthTokensComponent tokens) {
        this.tokens = tokens;
    }

    @Override
    public void introspectAccessToken(IntrospectAccessTokenRequest request, StreamObserver<IntrospectAccessTokenResponse> observer) {
        ClientCredentialEntity recipient = RecipientAuthentication.RECIPIENT.get();
        if (recipient == null) {
            observer.onError(Status.UNAUTHENTICATED.asRuntimeException());
            return;
        }
        if (Context.current().getDeadline() == null || request.getAccessToken().length() > 4096) {
            observer.onError(Status.INVALID_ARGUMENT.withDescription("Bounded deadline and token required").asRuntimeException());
            return;
        }
        if (Context.current().isCancelled()) {
            observer.onError(Status.CANCELLED.asRuntimeException());
            return;
        }
        try {
            Map<String, Object> claims = tokens.introspect(recipient, request.getAccessToken());
            IntrospectAccessTokenResponse.Builder response = IntrospectAccessTokenResponse.newBuilder();
            if (Boolean.TRUE.equals(claims.get("active"))) {
                Principal.Builder principal = Principal.newBuilder().setKind(Principal.Kind.APPLICATION)
                    .setIssuer((String) claims.get("iss")).setSubject((String) claims.get("sub"))
                    .setClientId((String) claims.get("client_id")).setAudience((String) claims.get("aud"))
                    .setIssuedAtEpochSeconds(((Number) claims.get("iat")).longValue())
                    .setExpiresAtEpochSeconds(((Number) claims.get("exp")).longValue())
                    .addAllScopes(List.of(((String) claims.get("scope")).split(" ")));
                for (Object entry : (List<?>) claims.get("permissions")) {
                    Map<?, ?> permission = (Map<?, ?>) entry;
                    principal.addPermissions(EndpointPermission.newBuilder()
                        .setEndpointId(((Number) permission.get("endpoint_id")).intValue())
                        .setAction((String) permission.get("action")).setHttpMethod((String) permission.get("http_method"))
                        .setPath((String) permission.get("path")));
                }
                response.setActive(true).setPrincipal(principal);
            }
            observer.onNext(response.build());
            observer.onCompleted();
        } catch (RuntimeException e) {
            observer.onError(Status.UNAVAILABLE.withDescription("Token validation unavailable").asRuntimeException());
        }
    }
}
