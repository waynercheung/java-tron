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
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.tron.common.es.ExecutorServiceManager;

/**
 * Cancels a call whose request has not been completely received in time.
 *
 * <p>The timer starts when the stream is created and stops when the client half-closes. It
 * applies only to methods where the client sends a single message. On expiry the stream is
 * cancelled through its context, the same way grpc enforces a client supplied deadline.
 */
final class RequestReceiveTimeout extends ServerStreamTracer.Factory
    implements ServerInterceptor {

  private static final Context.Key<Timer> TIMER = Context.key("request-receive-timer");

  private final long timeoutMillis;
  private final String schedulerName;
  private final ScheduledThreadPoolExecutor scheduler;

  RequestReceiveTimeout(long timeoutMillis, String schedulerName) {
    this.timeoutMillis = timeoutMillis;
    this.schedulerName = schedulerName;
    this.scheduler = new ScheduledThreadPoolExecutor(1,
        new ThreadFactoryBuilder().setNameFormat(schedulerName).setDaemon(true).build());
    this.scheduler.setRemoveOnCancelPolicy(true);
    this.scheduler.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
  }

  @Override
  public ServerStreamTracer newServerStreamTracer(String fullMethodName, Metadata headers) {
    return new Timer();
  }

  @Override
  public <ReqT, RespT> ServerCall.Listener<ReqT> interceptCall(ServerCall<ReqT, RespT> call,
      Metadata headers, ServerCallHandler<ReqT, RespT> next) {
    ServerCall.Listener<ReqT> listener = next.startCall(call, headers);
    Timer timer = TIMER.get();
    if (timer == null) {
      return listener;
    }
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

    private volatile Context.CancellableContext context;
    private volatile ScheduledFuture<?> timeout;

    @Override
    public Context filterContext(Context parent) {
      Context.CancellableContext cancellable = parent.withValue(TIMER, this).withCancellation();
      this.context = cancellable;
      try {
        this.timeout = scheduler.schedule(
            () -> cancellable.cancel(new TimeoutException(
                "request not received within " + timeoutMillis + " ms")),
            timeoutMillis, TimeUnit.MILLISECONDS);
      } catch (RejectedExecutionException e) {
        // the server is shutting down
      }
      return cancellable;
    }

    @Override
    public void serverCallStarted(ServerCallInfo<?, ?> callInfo) {
      if (!callInfo.getMethodDescriptor().getType().clientSendsOneMessage()) {
        stop();
      }
    }

    @Override
    public void streamClosed(Status status) {
      stop();
      Context.CancellableContext cancellable = this.context;
      if (cancellable != null) {
        cancellable.cancel(null);
      }
    }

    void stop() {
      ScheduledFuture<?> pending = this.timeout;
      if (pending != null) {
        pending.cancel(false);
      }
    }
  }
}
