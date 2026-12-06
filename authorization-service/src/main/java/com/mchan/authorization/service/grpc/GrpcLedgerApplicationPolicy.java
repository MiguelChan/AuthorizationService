package com.mchan.authorization.service.grpc;

import com.finance.authorization.v1.AccessDecision;
import com.finance.authorization.v1.ApplicationPolicyServiceGrpc;
import com.finance.authorization.v1.ApplicationRef;
import com.finance.authorization.v1.EvaluateApplicationAccessRequest;
import com.finance.authorization.v1.EvaluateApplicationAccessResponse;
import com.finance.authorization.v1.PublishOperationRequest;
import com.finance.authorization.v1.PublishOperationResponse;
import com.finance.authorization.v1.ResourceRef;
import com.finance.authorization.v1.ResourceType;
import com.finance.authorization.v1.SetApplicationPolicyRequest;
import com.finance.authorization.v1.SetApplicationPolicyResponse;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Administrator;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Change;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Effect;
import com.mchan.authorization.service.authorization.components.LedgerApplicationPolicies.Target;
import com.mchan.authorization.service.authorization.components.OauthTokensComponent;
import com.mchan.authorization.service.authorization.dao.entities.ClientCredentialEntity;
import io.grpc.Context;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;

/** Implements the supplier pilot using authenticated operational clients and live OAuth state. */
final class GrpcLedgerApplicationPolicy extends ApplicationPolicyServiceGrpc.ApplicationPolicyServiceImplBase {
    private static final String OPERATION = "suppliers.create";
    private static final String METHOD = "/finance.suppliers.v1.SuppliersService/CreateSupplier";
    private final LedgerApplicationPolicies policies;
    private final OauthTokensComponent tokens;
    private final String issuer;
    private final String accountsClient;
    private final String suppliersClient;

    GrpcLedgerApplicationPolicy(LedgerApplicationPolicies policies, OauthTokensComponent tokens,
        String issuer, String accountsClient, String suppliersClient) {
        if (!accountsClient.matches("[A-Za-z0-9_-]{1,64}") || !suppliersClient.matches("[A-Za-z0-9_-]{1,64}")
            || accountsClient.equals(suppliersClient)) {
            throw new IllegalArgumentException("Distinct ledger policy operational clients required");
        }
        this.policies = policies;
        this.tokens = tokens;
        this.issuer = issuer;
        this.accountsClient = accountsClient;
        this.suppliersClient = suppliersClient;
    }

    @Override
    public void publishOperation(PublishOperationRequest request, StreamObserver<PublishOperationResponse> observer) {
        respond(observer, () -> {
            var service = requireRecipient(suppliersClient);
            var operation = request.getOperation();
            if (operation.getResourceType() != ResourceType.RESOURCE_TYPE_LEDGER
                || !OPERATION.equals(operation.getId()) || !METHOD.equals(operation.getFullRpcMethod())) {
                throw Status.INVALID_ARGUMENT.asRuntimeException();
            }
            var result = policies.publish(service.getApplicationId(), OPERATION, METHOD);
            if (result == LedgerApplicationPolicies.Publication.CONFLICT) {
                throw Status.ALREADY_EXISTS.asRuntimeException();
            }
            if (result == LedgerApplicationPolicies.Publication.ENDPOINT_NOT_FOUND) {
                throw Status.FAILED_PRECONDITION.asRuntimeException();
            }
            return PublishOperationResponse.getDefaultInstance();
        });
    }

    @Override
    public void setApplicationPolicy(SetApplicationPolicyRequest request, StreamObserver<SetApplicationPolicyResponse> observer) {
        respond(observer, () -> {
            var service = requireRecipient(accountsClient);
            var actor = request.getActor();
            if (!issuer.equals(request.getApplication().getIssuer()) || !issuer.equals(actor.getIssuer())
                || !validKey(actor.getSubject()) || !validKey(request.getRequestId()) || !request.hasEnabled()) {
                throw Status.INVALID_ARGUMENT.asRuntimeException();
            }
            Effect effect = switch (request.getEffect()) {
              case POLICY_EFFECT_ALLOW -> Effect.ALLOW;
              case POLICY_EFFECT_DENY -> Effect.DENY;
              default -> throw Status.INVALID_ARGUMENT.asRuntimeException();
            };
            var target = target(applicationId(request.getApplication().getSubject()), request.getOperationId(), request.getResource());
            var administrator = new Administrator(service.getApplicationId(), issuer, actor.getSubject());
            try {
                if (policies.set(administrator, request.getRequestId(), new Change(target, effect, request.getEnabled()))
                    == LedgerApplicationPolicies.Update.CONFLICT) {
                    throw Status.ALREADY_EXISTS.asRuntimeException();
                }
            } catch (DataIntegrityViolationException e) {
                throw Status.FAILED_PRECONDITION.asRuntimeException();
            }
            return SetApplicationPolicyResponse.getDefaultInstance();
        });
    }

    @Override
    public void evaluateApplicationAccess(EvaluateApplicationAccessRequest request,
        StreamObserver<EvaluateApplicationAccessResponse> observer) {
        respond(observer, () -> {
            var recipient = requireRecipient(suppliersClient);
            Map<String, Object> claims = tokens.introspect(recipient, request.getAccessToken());
            if (!Boolean.TRUE.equals(claims.get("active"))) {
                throw Status.UNAUTHENTICATED.asRuntimeException();
            }
            String subject = (String) claims.get("sub");
            Target target = target(applicationId(subject), request.getOperationId(), request.getResource());
            for (Object entry : (List<?>) claims.get("permissions")) {
                Map<?, ?> permission = (Map<?, ?>) entry;
                if (OPERATION.equals(permission.get("action")) && METHOD.equals(permission.get("path"))
                    && "POST".equals(permission.get("http_method"))
                    && policies.allows(recipient.getApplicationId(), ((Number) permission.get("endpoint_id")).intValue(), target)) {
                    return EvaluateApplicationAccessResponse.newBuilder().setDecision(AccessDecision.ACCESS_DECISION_ALLOW)
                        .setApplication(ApplicationRef.newBuilder().setIssuer(issuer).setSubject(subject))
                        .setClientId((String) claims.get("client_id")).build();
                }
            }
            return EvaluateApplicationAccessResponse.newBuilder().setDecision(AccessDecision.ACCESS_DECISION_DENY).build();
        });
    }

    private static ClientCredentialEntity requireRecipient(String expectedClient) {
        ClientCredentialEntity recipient = RecipientAuthentication.RECIPIENT.get();
        if (recipient == null || !expectedClient.equals(recipient.getClientId())) {
            throw Status.PERMISSION_DENIED.asRuntimeException();
        }
        return recipient;
    }

    private static Target target(int application, String operation, ResourceRef resource) {
        if (!OPERATION.equals(operation) || resource.getType() != ResourceType.RESOURCE_TYPE_LEDGER || !validKey(resource.getId())) {
            throw Status.INVALID_ARGUMENT.asRuntimeException();
        }
        return new Target(application, OPERATION, resource.getId());
    }

    private static int applicationId(String subject) {
        try {
            int id = Integer.parseInt(subject);
            if (id > 0 && Integer.toString(id).equals(subject)) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // Invalid application references are rejected below.
        }
        throw Status.INVALID_ARGUMENT.asRuntimeException();
    }

    private static boolean validKey(String value) {
        return !value.isBlank() && value.length() <= 255 && value.indexOf(0) == -1;
    }

    private static <T> void respond(StreamObserver<T> observer, Supplier<T> action) {
        try {
            if (Context.current().getDeadline() == null) {
                throw Status.INVALID_ARGUMENT.asRuntimeException();
            }
            if (Context.current().isCancelled()) {
                throw Status.CANCELLED.asRuntimeException();
            }
            observer.onNext(action.get());
            observer.onCompleted();
        } catch (StatusRuntimeException e) {
            observer.onError(e);
        } catch (RuntimeException e) {
            observer.onError(Status.UNAVAILABLE.asRuntimeException());
        }
    }
}
