package com.mchan.authorization.service.grpc;

import io.grpc.BindableService;
import io.grpc.Server;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.netty.shaded.io.grpc.netty.GrpcSslContexts;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.netty.shaded.io.netty.handler.ssl.ClientAuth;
import java.io.File;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Owns the bounded mTLS listener and its worker executor. */
public final class GrpcEndpoint implements AutoCloseable {
    private final Server server;
    private final ThreadPoolExecutor executor;

    /** Creates a listener requiring trusted client certificates; plaintext has no option. */
    public GrpcEndpoint(String host, int port, String cert, String key, String ca,
                        List<BindableService> services, ServerInterceptor interceptor) throws Exception {
        executor = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64));
        try {
            var builder = NettyServerBuilder.forAddress(new InetSocketAddress(host, port))
                .executor(executor).maxInboundMessageSize(8192).maxInboundMetadataSize(4096)
                .maxConcurrentCallsPerConnection(32)
                .sslContext(GrpcSslContexts.forServer(new File(cert), new File(key))
                    .trustManager(new File(ca)).clientAuth(ClientAuth.REQUIRE).build());
            services.forEach(service -> builder.addService(ServerInterceptors.intercept(service, interceptor)));
            server = builder.build();
        } catch (Exception e) {
            executor.shutdownNow();
            throw e;
        }
    }

    /** Starts the listener and fails application startup if binding fails. */
    public void start() throws Exception {
        try {
            server.start();
        } catch (Exception e) {
            close();
            throw e;
        }
    }

    /** Stops listener and workers before application shutdown completes. */
    @Override
    public void close() throws InterruptedException {
        server.shutdownNow();
        executor.shutdownNow();
        if (!server.awaitTermination(5, TimeUnit.SECONDS) || !executor.awaitTermination(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("gRPC resources failed to terminate");
        }
    }
}
