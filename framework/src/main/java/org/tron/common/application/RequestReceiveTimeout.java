package org.tron.common.application;

import com.google.common.util.concurrent.ThreadFactoryBuilder;
import io.grpc.Context;
import io.grpc.ForwardingServerCallListener.SimpleForwardingServerCallListener;
import io.grpc.Metadata;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerStreamTracer;
import io.grpc.Status;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.tron.common.es.ExecutorServiceManager;

/**
 * Cancels a call whose request has not been completely received in time.
 *
 * <p>It applies only to methods where the client sends a single message. The timer starts when
 * the call reaches this interceptor and stops when the half-close is delivered to it, so time
 * spent waiting for a call executor thread or in an outer interceptor is not counted. On expiry
 * the stream is cancelled through its context, the same way grpc enforces a client supplied
 * deadline. The expiry check runs on the call executor, behind a half-close that is already
 * queued there.
 *
 * <p>This interceptor must be the first one registered on the server, which makes it the
 * innermost.
 */
@Slf4j(topic = "rpc")
final class RequestReceiveTimeout extends ServerStreamTracer.Factory
    implements ServerInterceptor {

  private static final Context.Key<Timer> TIMER = Context.key("request-receive-timer");

  private final long timeoutMillis;
  private final Executor callExecutor;
  private final String schedulerName;
  private final ScheduledThreadPoolExecutor scheduler;

  /**
   * @param callExecutor the executor that runs the calls, or null when it has no queue to wait in
   */
  RequestReceiveTimeout(long timeoutMillis, Executor callExecutor, String schedulerName) {
    this.timeoutMillis = timeoutMillis;
    this.callExecutor = callExecutor;
    this.schedulerName = schedulerName;
    this.scheduler = new ScheduledThreadPoolExecutor(1,
        new ThreadFactoryBuilder().setNameFormat(schedulerName).setDaemon(true).build());
    this.scheduler.setRemoveOnCancelPolicy(true);
    this.scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
  }

  @Override
  public ServerStreamTracer newServerStreamTracer(String fullMethodName, Metadata headers) {
    return new Timer(fullMethodName);
  }

  @Override
  public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
      Metadata headers, ServerCallHandler<ReqT, RespT> next) {
    ServerCall.Listener<ReqT> listener = next.startCall(call, headers);
    Timer timer = TIMER.get();
    if (timer == null || !call.getMethodDescriptor().getType().clientSendsOneMessage()) {
      return listener;
    }
    timer.start();
    return new SimpleForwardingServerCallListener<ReqT>(listener) {
      @Override
      public void onHalfClose() {
        timer.stop();
        super.onHalfClose();
      }
    };
  }

  void close() {
    ExecutorServiceManager.shutdownAndAwaitTermination(scheduler, schedulerName);
  }

  private final class Timer extends ServerStreamTracer {

    private final String fullMethodName;
    private volatile Context.CancellableContext context;
    private volatile ScheduledFuture<?> timeout;
    private volatile boolean stopped;

    private Timer(String fullMethodName) {
      this.fullMethodName = fullMethodName;
    }

    @Override
    public Context filterContext(Context parent) {
      Context.CancellableContext cancellable = parent.withValue(TIMER, this).withCancellation();
      this.context = cancellable;
      return cancellable;
    }

    @Override
    public void streamClosed(Status status) {
      stop();
    }

    void start() {
      try {
        this.timeout = scheduler.schedule(this::expire, timeoutMillis, TimeUnit.MILLISECONDS);
      } catch (RejectedExecutionException e) {
        return;
      }
      if (stopped) {
        stop();
      }
    }

    void stop() {
      stopped = true;
      ScheduledFuture<?> pending = this.timeout;
      if (pending != null) {
        pending.cancel(false);
      }
    }

    private void expire() {
      if (callExecutor == null) {
        cancel();
        return;
      }
      try {
        callExecutor.execute(this::cancel);
      } catch (RejectedExecutionException e) {
        // the server is shutting down
      }
    }

    private void cancel() {
      Context.CancellableContext cancellable = this.context;
      if (stopped || cancellable == null) {
        return;
      }
      logger.debug("Cancel {}: request not received within {} ms", fullMethodName, timeoutMillis);
      cancellable.cancel(new TimeoutException(
          "request not received within " + timeoutMillis + " ms"));
    }
  }
}
