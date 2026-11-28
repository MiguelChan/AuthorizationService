package com.mchan.authorization.service.grpc;

import io.grpc.Grpc;
import io.grpc.ServerCall;
import io.grpc.Status;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.List;
import javax.net.ssl.SSLSession;

/** Maps a CA-authenticated URI SAN to one registered client identity. */
public final class PeerIdentity {
    private PeerIdentity() {
    }

    /** Requires exactly one client URI under the configured trust domain. */
    public static String clientId(ServerCall<?, ?> call, String trustDomain) {
        try {
            SSLSession session = call.getAttributes().get(Grpc.TRANSPORT_ATTR_SSL_SESSION);
            if (session == null) {
                throw Status.UNAUTHENTICATED.asRuntimeException();
            }
            X509Certificate certificate = (X509Certificate) session.getPeerCertificates()[0];
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            String prefix = "spiffe://" + trustDomain + "/client/";
            String identity = null;
            if (names != null) {
                for (List<?> name : names) {
                    if (Integer.valueOf(6).equals(name.get(0)) && name.get(1).toString().startsWith(prefix)) {
                        String value = name.get(1).toString().substring(prefix.length());
                        if (identity != null || !value.matches("[A-Za-z0-9_-]{1,64}")) {
                            throw Status.UNAUTHENTICATED.asRuntimeException();
                        }
                        identity = value;
                    }
                }
            }
            if (identity == null) {
                throw Status.UNAUTHENTICATED.asRuntimeException();
            }
            return identity;
        } catch (Exception e) {
            throw Status.UNAUTHENTICATED.withDescription("Client certificate identity required").asRuntimeException();
        }
    }
}
