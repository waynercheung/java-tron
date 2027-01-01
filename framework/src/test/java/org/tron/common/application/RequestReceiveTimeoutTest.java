package org.tron.common.application;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.protobuf.Empty;
import io.grpc.Context;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.ServerCall;
import io.grpc.ServerStreamTracer;
import io.grpc.Status;
import io.grpc.protobuf.ProtoUtils;
import java.util.concurrent.Delayed;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Test;
import org.springframework.test.util.ReflectionTestUtils;

public class RequestReceiveTimeoutTest {

  private static final long TIMEOUT_MILLIS = 60_000;

  private final RequestReceiveTimeout timeout =
      new RequestReceiveTimeout(TIMEOUT_MILLIS, null, "request-timeout-test");
  private final ScheduledThreadPoolExecutor scheduler =
      (ScheduledThreadPoolExecutor) ReflectionTestUtils.getField(timeout, "scheduler");
  private final ServerStreamTracer tracer =
      timeout.newServerStreamTracer("test.Service/Method", new Metadata());
  private final Context context = tracer.filterContext(Context.ROOT);

  @After
  public void tearDown() {
    timeout.close();
  }

  @Test
  public void shouldScheduleWithConfiguredDelay() throws Exception {
    startCall(MethodDescriptor.MethodType.UNARY);

    assertEquals(1, scheduler.getQueue().size());
    long delay = ((Delayed) scheduler.getQueue().peek()).getDelay(TimeUnit.MILLISECONDS);
    assertTrue("delay " + delay, delay <= TIMEOUT_MILLIS && delay > TIMEOUT_MILLIS / 2);
  }

  @Test
  public void shouldNotScheduleForClientStreamingCall() throws Exception {
    startCall(MethodDescriptor.MethodType.CLIENT_STREAMING);

    assertEquals(0, scheduler.getQueue().size());
  }

  @Test
  public void shouldRemoveTimerOnHalfClose() throws Exception {
    ServerCall.Listener<Empty> listener = startCall(MethodDescriptor.MethodType.UNARY);

    listener.onHalfClose();

    assertEquals(0, scheduler.getQueue().size());
  }

  @Test
  public void shouldRemoveTimerAndKeepContextWhenStreamCloses() throws Exception {
    startCall(MethodDescriptor.MethodType.UNARY);

    tracer.streamClosed(Status.CANCELLED);

    assertEquals(0, scheduler.getQueue().size());
    assertFalse(context.isCancelled());
  }

  @Test
  public void shouldNotLeaveTimerWhenStreamClosedBeforeCallStarts() throws Exception {
    tracer.streamClosed(Status.CANCELLED);

    startCall(MethodDescriptor.MethodType.UNARY);

    assertEquals(0, scheduler.getQueue().size());
  }

  @SuppressWarnings("unchecked")
  private ServerCall.Listener<Empty> startCall(MethodDescriptor.MethodType type)
      throws Exception {
    ServerCall<Empty, Empty> call = mock(ServerCall.class);
    when(call.getMethodDescriptor()).thenReturn(MethodDescriptor.<Empty, Empty>newBuilder()
        .setType(type)
        .setFullMethodName("test.Service/Method")
        .setRequestMarshaller(ProtoUtils.marshaller(Empty.getDefaultInstance()))
        .setResponseMarshaller(ProtoUtils.marshaller(Empty.getDefaultInstance()))
        .build());
    return context.call(() -> timeout.interceptCall(call, new Metadata(),
        (c, headers) -> new ServerCall.Listener<Empty>() {
        }));
  }
}
