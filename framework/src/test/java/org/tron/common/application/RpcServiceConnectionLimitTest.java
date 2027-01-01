package org.tron.common.application;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.protobuf.Empty;
import io.grpc.CallOptions;
import io.grpc.ClientCall;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.netty.NettyChannelBuilder;
import io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.ProtoUtils;
import io.grpc.stub.ClientCalls;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.tron.common.parameter.CommonParameter;
import org.tron.core.config.args.Args;
import org.tron.core.config.args.NodeConfig;

public class RpcServiceConnectionLimitTest {

  private static final long TIMEOUT_MILLIS = 300;
  private static final long HANDLER_MILLIS = 3 * TIMEOUT_MILLIS;
  private static final String SERVICE_NAME = "test.LimitService";
  private static final MethodDescriptor<Empty, Empty> UNARY = method(
      MethodDescriptor.MethodType.UNARY, "Unary");
  private static final MethodDescriptor<Empty, Empty> STREAM = method(
      MethodDescriptor.MethodType.BIDI_STREAMING, "Stream");
  private static final MethodDescriptor<Empty, Empty> SERVER_STREAM = method(
      MethodDescriptor.MethodType.SERVER_STREAMING, "ServerStream");
  private static final MethodDescriptor<Empty, Empty> WATCH = method(
      MethodDescriptor.MethodType.UNARY, "Watch");

  private CommonParameter parameter;
  private long previousMaxConnectionIdle;
  private long previousMaxConnectionAge;
  private long previousMaxConnectionAgeGrace;
  private long previousRequestReceiveTimeout;
  private int previousMaxConcurrentCalls;
  private int previousMaxMessageSize;
  private int previousMaxHeaderListSize;
  private int previousFlowControlWindow;
  private int previousRpcThreadNum;
  private int previousMaxRstStream;
  private int previousSecondsPerWindow;
  private boolean previousReflectionServiceEnable;

  private final CompletableFuture<Void> watchStarted = new CompletableFuture<>();
  private final CompletableFuture<Boolean> watchCancelled = new CompletableFuture<>();
  private ServerInterceptor outerInterceptor;
  private TestRpcService rpcService;
  private Server server;
  private ManagedChannel channel;

  @Before
  public void setUp() {
    parameter = Args.getInstance();
    previousMaxConnectionIdle = parameter.getMaxConnectionIdleInMillis();
    previousMaxConnectionAge = parameter.getMaxConnectionAgeInMillis();
    previousMaxConnectionAgeGrace = parameter.getMaxConnectionAgeGraceInMillis();
    previousRequestReceiveTimeout = parameter.getRpcRequestReceiveTimeoutInMillis();
    previousMaxConcurrentCalls = parameter.getMaxConcurrentCallsPerConnection();
    previousMaxMessageSize = parameter.getMaxMessageSize();
    previousMaxHeaderListSize = parameter.getMaxHeaderListSize();
    previousFlowControlWindow = parameter.getFlowControlWindow();
    previousRpcThreadNum = parameter.getRpcThreadNum();
    previousMaxRstStream = parameter.getRpcMaxRstStream();
    previousSecondsPerWindow = parameter.getRpcSecondsPerWindow();
    previousReflectionServiceEnable = parameter.isRpcReflectionServiceEnable();

    parameter.setMaxConnectionIdleInMillis(Long.MAX_VALUE);
    parameter.setMaxConnectionAgeInMillis(Long.MAX_VALUE);
    parameter.setMaxConnectionAgeGraceInMillis(Long.MAX_VALUE);
    parameter.setRpcRequestReceiveTimeoutInMillis(Long.MAX_VALUE);
    parameter.setMaxConcurrentCallsPerConnection(100);
    parameter.setMaxMessageSize(4 * 1024 * 1024);
    parameter.setMaxHeaderListSize(8 * 1024);
    parameter.setFlowControlWindow(NettyServerBuilder.DEFAULT_FLOW_CONTROL_WINDOW);
    parameter.setRpcThreadNum(0);
    parameter.setRpcMaxRstStream(NodeConfig.RpcConfig.DEFAULT_MAX_RST_STREAM);
    parameter.setRpcSecondsPerWindow(NodeConfig.RpcConfig.DEFAULT_SECONDS_PER_WINDOW);
    parameter.setRpcReflectionServiceEnable(false);
  }

  @After
  public void tearDown() throws Exception {
    if (channel != null) {
      channel.shutdownNow();
      assertTrue(channel.awaitTermination(5, TimeUnit.SECONDS));
    }
    if (server != null) {
      server.shutdownNow();
      assertTrue(server.awaitTermination(5, TimeUnit.SECONDS));
    }
    if (rpcService != null) {
      rpcService.innerStop();
    }
    parameter.setMaxConnectionIdleInMillis(previousMaxConnectionIdle);
    parameter.setMaxConnectionAgeInMillis(previousMaxConnectionAge);
    parameter.setMaxConnectionAgeGraceInMillis(previousMaxConnectionAgeGrace);
    parameter.setRpcRequestReceiveTimeoutInMillis(previousRequestReceiveTimeout);
    parameter.setMaxConcurrentCallsPerConnection(previousMaxConcurrentCalls);
    parameter.setMaxMessageSize(previousMaxMessageSize);
    parameter.setMaxHeaderListSize(previousMaxHeaderListSize);
    parameter.setFlowControlWindow(previousFlowControlWindow);
    parameter.setRpcThreadNum(previousRpcThreadNum);
    parameter.setRpcMaxRstStream(previousMaxRstStream);
    parameter.setRpcSecondsPerWindow(previousSecondsPerWindow);
    parameter.setRpcReflectionServiceEnable(previousReflectionServiceEnable);
  }

  @Test
  public void shouldCancelUnaryCallWhoseRequestIsNeverCompleted() throws Exception {
    parameter.setRpcRequestReceiveTimeoutInMillis(TIMEOUT_MILLIS);
    startServer();

    CompletableFuture<Status> closed = startCall(UNARY);

    assertEquals(Status.Code.CANCELLED, closed.get(5, TimeUnit.SECONDS).getCode());
  }

  @Test
  public void shouldCancelServerStreamingCallWhoseRequestIsNeverCompleted() throws Exception {
    parameter.setRpcRequestReceiveTimeoutInMillis(TIMEOUT_MILLIS);
    startServer();

    CompletableFuture<Status> closed = startCall(SERVER_STREAM);

    assertEquals(Status.Code.CANCELLED, closed.get(5, TimeUnit.SECONDS).getCode());
  }

  @Test
  public void shouldNotCancelCompletedRequestsWaitingForCallExecutor() throws Exception {
    parameter.setRpcRequestReceiveTimeoutInMillis(TIMEOUT_MILLIS);
    parameter.setRpcThreadNum(1);
    startServer();

    List<Future<Empty>> responses = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      responses.add(ClientCalls.futureUnaryCall(
          channel.newCall(UNARY, CallOptions.DEFAULT), Empty.getDefaultInstance()));
    }

    for (Future<Empty> response : responses) {
      assertEquals(Empty.getDefaultInstance(), response.get(10, TimeUnit.SECONDS));
    }
  }

  @Test
  public void shouldNotCountTimeSpentInOuterInterceptor() throws Exception {
    parameter.setRpcRequestReceiveTimeoutInMillis(TIMEOUT_MILLIS);
    outerInterceptor = new ServerInterceptor() {
      @Override
      public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
          Metadata headers, ServerCallHandler<ReqT, RespT> next) {
        sleep(HANDLER_MILLIS);
        return next.startCall(call, headers);
      }
    };
    startServer();

    Empty response = ClientCalls.blockingUnaryCall(
        channel, SERVER_STREAM, CallOptions.DEFAULT, Empty.getDefaultInstance());

    assertEquals(Empty.getDefaultInstance(), response);
  }

  @Test
  public void shouldReportClientCancellationToHandler() throws Exception {
    parameter.setRpcRequestReceiveTimeoutInMillis(TIMEOUT_MILLIS);
    startServer();

    ClientCall<Empty, Empty> call = channel.newCall(WATCH, CallOptions.DEFAULT);
    ClientCalls.futureUnaryCall(call, Empty.getDefaultInstance());
    watchStarted.get(5, TimeUnit.SECONDS);
    call.cancel("test", null);

    assertTrue(watchCancelled.get(5, TimeUnit.SECONDS));
  }

  @Test
  public void shouldInstallTimeoutOnlyForFinitePositiveValue() throws Exception {
    long[] values = {0L, Long.MAX_VALUE, 60_000L};
    boolean[] expected = {false, false, true};
    for (int i = 0; i < values.length; i++) {
      parameter.setRpcRequestReceiveTimeoutInMillis(values[i]);
      TestRpcService service = new TestRpcService();
      service.newServerBuilder();
      Object installed = ReflectionTestUtils.getField(service, "requestReceiveTimeout");
      service.innerStop();
      assertEquals("value " + values[i], expected[i], installed != null);
    }
  }

  @Test
  public void shouldStopSchedulerOnInnerStop() throws Exception {
    parameter.setRpcRequestReceiveTimeoutInMillis(60_000L);
    TestRpcService service = new TestRpcService();
    service.newServerBuilder();
    Object timeout = ReflectionTestUtils.getField(service, "requestReceiveTimeout");
    ExecutorService scheduler =
        (ExecutorService) ReflectionTestUtils.getField(timeout, "scheduler");

    service.innerStop();

    assertTrue(scheduler.isTerminated());
  }

  @Test
  public void shouldNotCancelCompletedRequestWhileHandlerRuns() throws Exception {
    parameter.setRpcRequestReceiveTimeoutInMillis(TIMEOUT_MILLIS);
    startServer();

    Empty response = ClientCalls.blockingUnaryCall(
        channel, UNARY, CallOptions.DEFAULT, Empty.getDefaultInstance());

    assertEquals(Empty.getDefaultInstance(), response);
  }

  @Test
  public void shouldNotCancelStreamingCall() throws Exception {
    parameter.setRpcRequestReceiveTimeoutInMillis(TIMEOUT_MILLIS);
    startServer();

    CompletableFuture<Status> closed = startCall(STREAM);

    assertStillOpen(closed, HANDLER_MILLIS);
  }

  @Test
  public void shouldKeepIncompleteCallWhenTimeoutIsDisabled() throws Exception {
    startServer();

    CompletableFuture<Status> closed = startCall(UNARY);

    assertStillOpen(closed, HANDLER_MILLIS);
  }

  @Test
  public void shouldCloseConnectionWithUnfinishedCallAfterAgeAndGrace() throws Exception {
    // grpc does not accept a max age below one second
    parameter.setMaxConnectionAgeInMillis(1000);
    parameter.setMaxConnectionAgeGraceInMillis(TIMEOUT_MILLIS);
    startServer();

    CompletableFuture<Status> closed = startCall(STREAM);

    assertEquals(Status.Code.UNAVAILABLE, closed.get(5, TimeUnit.SECONDS).getCode());
  }

  private void startServer() throws Exception {
    rpcService = new TestRpcService();
    NettyServerBuilder builder = rpcService.newServerBuilder().addService(newService());
    if (outerInterceptor != null) {
      builder.intercept(outerInterceptor);
    }
    server = builder.build().start();
    channel = NettyChannelBuilder.forAddress("127.0.0.1", server.getPort())
        .usePlaintext()
        .build();
  }

  /** Starts a call and sends one message without half-closing. */
  private CompletableFuture<Status> startCall(MethodDescriptor<Empty, Empty> method) {
    CompletableFuture<Status> closed = new CompletableFuture<>();
    ClientCall<Empty, Empty> call = channel.newCall(method, CallOptions.DEFAULT);
    call.start(new ClientCall.Listener<Empty>() {
      @Override
      public void onClose(Status status, Metadata trailers) {
        closed.complete(status);
      }
    }, new Metadata());
    call.request(1);
    call.sendMessage(Empty.getDefaultInstance());
    return closed;
  }

  private static void assertStillOpen(CompletableFuture<Status> closed, long millis)
      throws InterruptedException, ExecutionException {
    try {
      closed.get(millis, TimeUnit.MILLISECONDS);
    } catch (TimeoutException e) {
      assertFalse(closed.isDone());
      return;
    }
    throw new AssertionError("call was closed with " + closed.getNow(null));
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  private ServerServiceDefinition newService() {
    return ServerServiceDefinition.builder(SERVICE_NAME)
        .addMethod(UNARY, ServerCalls.asyncUnaryCall((request, observer) -> {
          sleep(HANDLER_MILLIS);
          observer.onNext(Empty.getDefaultInstance());
          observer.onCompleted();
        }))
        .addMethod(SERVER_STREAM, ServerCalls.asyncServerStreamingCall((request, observer) -> {
          observer.onNext(Empty.getDefaultInstance());
          observer.onCompleted();
        }))
        .addMethod(WATCH, ServerCalls.asyncUnaryCall((request, observer) -> {
          ServerCallStreamObserver<Empty> call = (ServerCallStreamObserver<Empty>) observer;
          watchStarted.complete(null);
          long deadline = System.currentTimeMillis() + 3000;
          while (!call.isCancelled() && System.currentTimeMillis() < deadline) {
            sleep(10);
          }
          watchCancelled.complete(call.isCancelled());
        }))
        .addMethod(STREAM, ServerCalls.asyncBidiStreamingCall(
            observer -> new StreamObserver<Empty>() {
              @Override
              public void onNext(Empty value) {
              }

              @Override
              public void onError(Throwable t) {
              }

              @Override
              public void onCompleted() {
                observer.onCompleted();
              }
            }))
        .build();
  }

  private static MethodDescriptor<Empty, Empty> method(
      MethodDescriptor.MethodType type, String name) {
    return MethodDescriptor.<Empty, Empty>newBuilder()
        .setType(type)
        .setFullMethodName(MethodDescriptor.generateFullMethodName(SERVICE_NAME, name))
        .setRequestMarshaller(ProtoUtils.marshaller(Empty.getDefaultInstance()))
        .setResponseMarshaller(ProtoUtils.marshaller(Empty.getDefaultInstance()))
        .build();
  }

  private static final class TestRpcService extends RpcService {

    private TestRpcService() throws IOException {
      // Not 0: the server binds the wildcard address, which can succeed on a port that another
      // process holds on the loopback address only.
      try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
        port = socket.getLocalPort();
      }
      executorName = "rpc-limit-test";
    }

    private NettyServerBuilder newServerBuilder() {
      return initServerBuilder();
    }

    @Override
    protected List<ServerServiceDefinition> services() {
      return Collections.emptyList();
    }
  }
}
