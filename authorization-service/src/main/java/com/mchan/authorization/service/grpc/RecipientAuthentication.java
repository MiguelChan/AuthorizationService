package com.mchan.authorization.service.grpc;

import com.mchan.authorization.service.authorization.components.ClientCredentialsComponent;
import com.mchan.authorization.service.authorization.dao.entities.ClientCredentialEntity;
import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.Status;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Authenticates the recipient with mTLS identity and its current client secret. */
public final class RecipientAuthentication implements ServerInterceptor {
    public static final Context.Key<ClientCredentialEntity> RECIPIENT = Context.key("recipient");
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);
    private final ClientCredentialsComponent credentials;
    private final String trustDomain;

    /** Creates recipient authentication with a fixed operator-configured trust domain. */
    public RecipientAuthentication(ClientCredentialsComponent credentials, String trustDomain) {
        this.credentials = credentials;
        this.trustDomain = trustDomain;
    }

    @Override
    public <Q, S> ServerCall.Listener<Q> interceptCall(ServerCall<Q, S> call, Metadata headers, ServerCallHandler<Q, S> next) {
        try {
            final String peer = PeerIdentity.clientId(call, trustDomain);
            String value = headers.get(AUTHORIZATION);
            int count = 0;
            if (headers.getAll(AUTHORIZATION) != null) {
                for (String ignored : headers.getAll(AUTHORIZATION)) {
                    count++;
                }
            }
            if (count != 1 || value == null || value.length() > 1024 || !value.regionMatches(true, 0, "Basic ", 0, 6)) {
                throw Status.UNAUTHENTICATED.asRuntimeException();
            }
            String raw = new String(Base64.getDecoder().decode(value.substring(6)), StandardCharsets.UTF_8);
            int colon = raw.indexOf(':');
            if (colon < 1) {
                throw Status.UNAUTHENTICATED.asRuntimeException();
            }
            String client = URLDecoder.decode(raw.substring(0, colon), StandardCharsets.UTF_8);
            String secret = URLDecoder.decode(raw.substring(colon + 1), StandardCharsets.UTF_8);
            if (!peer.equals(client)) {
                throw Status.UNAUTHENTICATED.asRuntimeException();
            }
            ClientCredentialEntity recipient = credentials.authenticate(client, secret);
            if (recipient == null) {
                throw Status.UNAUTHENTICATED.asRuntimeException();
            }
            return Contexts.interceptCall(Context.current().withValue(RECIPIENT, recipient), call, headers, next);
        } catch (io.grpc.StatusRuntimeException | IllegalArgumentException e) {
            call.close(Status.UNAUTHENTICATED.withDescription("Recipient authentication required"), new Metadata());
        } catch (RuntimeException e) {
            call.close(Status.UNAVAILABLE.withDescription("Recipient validation unavailable"), new Metadata());
        }
        return new ServerCall.Listener<>() { };
    }
}
