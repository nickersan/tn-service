package com.tn.service.sse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;

import java.io.IOException;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import jakarta.servlet.Filter;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class SseBroadcasterTest
{
  private static final Duration TIMEOUT = Duration.ofSeconds(5);
  private static final Duration SHORT = Duration.ofMillis(50);
  private static final String HEADER_CLIENT = "X-Client";
  private static final String STALLING = "stalling";
  private static final String GONE = "gone";

  private final SseBroadcaster broadcaster = new SseBroadcaster(SHORT, SHORT.multipliedBy(4));
  /** A client that stops reading: once stalled, writes to it block until it is released. */
  private final Client stalling = new Client(false);
  /** A client that has gone: once stalled, writes to it fail. */
  private final Client gone = new Client(true);
  private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new Events(broadcaster)).addFilters(clients()).build();

  @RestController
  static class Events
  {
    private final SseBroadcaster broadcaster;

    Events(SseBroadcaster broadcaster)
    {
      this.broadcaster = broadcaster;
    }

    @GetMapping("/events")
    SseEmitter events()
    {
      return broadcaster.subscribe();
    }
  }

  @AfterEach
  void cleanup()
  {
    stalling.release();
    broadcaster.stop();
  }

  @Test
  void shouldOpenAStreamWithACommentSoTheSubscriberKnowsItIsSubscribed() throws Exception
  {
    MvcResult stream = subscribe();

    assertTrue(content(stream).startsWith(":connected"));
    assertTrue(stream.getResponse().getContentType().startsWith("text/event-stream"));
    assertEquals(1, broadcaster.subscribers());
  }

  @Test
  void shouldSendAnEventToEveryOpenStreamNamedAndAsJson() throws Exception
  {
    MvcResult first = subscribe();
    MvcResult second = subscribe();

    broadcaster.publish("spot.updated", Map.of("id", 7));

    for (MvcResult stream : new MvcResult[] {first, second})
    {
      eventually(() -> content(stream).contains("event:spot.updated\ndata:{\"id\":7}\n\n"), () -> content(stream));
    }
  }

  @Test
  void shouldSendEventsToAStreamInTheOrderTheyWerePublished() throws Exception
  {
    MvcResult stream = subscribe();

    for (int id = 0; id < 20; id++) broadcaster.publish("spot.updated", Map.of("id", id));

    eventually(() -> content(stream).contains("data:{\"id\":19}"), () -> content(stream));
    String content = content(stream);
    for (int id = 1; id < 20; id++)
    {
      assertTrue(content.indexOf("data:{\"id\":" + (id - 1) + "}") < content.indexOf("data:{\"id\":" + id + "}"), content);
    }
  }

  @Test
  void shouldSendAnEventToNoOneWhenNobodyIsSubscribed()
  {
    broadcaster.publish("spot.updated", Map.of("id", 7));

    assertEquals(0, broadcaster.subscribers());
  }

  @Test
  void shouldSendAHeartbeatToEveryOpenStreamWhileStarted() throws Exception
  {
    MvcResult first = subscribe();
    MvcResult second = subscribe();

    broadcaster.start();

    for (MvcResult stream : new MvcResult[] {first, second})
    {
      eventually(() -> content(stream).contains(":heartbeat\n\n"), () -> content(stream));
    }
  }

  @Test
  void shouldNotSendAHeartbeatUntilStarted() throws Exception
  {
    MvcResult stream = subscribe();

    Thread.sleep(SHORT.multipliedBy(4));

    assertFalse(content(stream).contains(":heartbeat"), content(stream));
  }

  @Test
  void shouldDropAStreamThatCanNoLongerBeWrittenToWhenAHeartbeatFails() throws Exception
  {
    MvcResult live = subscribe();
    subscribe(gone);
    gone.stall();

    broadcaster.start();

    eventually(() -> broadcaster.subscribers() == 1, () -> "subscribers: " + broadcaster.subscribers());
    eventually(() -> content(live).contains(":heartbeat"), () -> content(live));
  }

  @Test
  void shouldNotHoldUpOtherStreamsOrThePublisherForAStreamThatStoppedReading() throws Exception
  {
    subscribe(stalling);
    MvcResult live = subscribe();
    stalling.stall();

    assertTimeoutPreemptively(TIMEOUT, () ->
    {
      broadcaster.publish("spot.updated", Map.of("id", 7));
      broadcaster.publish("spot.updated", Map.of("id", 8));
    });

    eventually(() -> content(live).contains("data:{\"id\":8}"), () -> content(live));
    eventually(stalling::blocked, () -> "the stalled client was never written to");
  }

  @Test
  void shouldDropAStreamWhoseSendHasBeenBlockedLongerThanTheSendTimeout() throws Exception
  {
    subscribe(stalling);
    MvcResult live = subscribe();
    stalling.stall();
    broadcaster.publish("spot.updated", Map.of("id", 7));
    eventually(stalling::blocked, () -> "the stalled client was never written to");

    broadcaster.start();

    eventually(() -> broadcaster.subscribers() == 1, () -> "subscribers: " + broadcaster.subscribers());
    assertTrue(content(live).contains("data:{\"id\":7}"), content(live));
  }

  @Test
  void shouldDropAStreamThatFallsTooFarBehind() throws Exception
  {
    subscribe(stalling);
    MvcResult live = subscribe();
    stalling.stall();

    // at most one is being written (and blocks), the queue takes MAX_PENDING more, and the last doesn't fit; the live stream keeps up
    for (int id = 0; id <= SseBroadcaster.MAX_PENDING + 1; id++)
    {
      broadcaster.publish("spot.updated", Map.of("id", id));
      String sent = "data:{\"id\":" + id + "}";
      eventually(() -> content(live).contains(sent), () -> content(live));
    }

    eventually(() -> broadcaster.subscribers() == 1, () -> "subscribers: " + broadcaster.subscribers());
  }

  @Test
  void shouldCloseEveryStreamAndForgetThemWhenStopped() throws Exception
  {
    MvcResult first = subscribe();
    MvcResult second = subscribe();

    broadcaster.start();
    broadcaster.stop();

    assertEquals(0, broadcaster.subscribers());
    for (MvcResult stream : new MvcResult[] {first, second})
    {
      eventually(() -> completed(stream), () -> "a stream was left open");
    }
  }

  @Test
  void shouldNotWaitOnAStreamThatStoppedReadingWhenStopped() throws Exception
  {
    subscribe(stalling);
    MvcResult live = subscribe();
    stalling.stall();
    broadcaster.publish("spot.updated", Map.of("id", 7));
    eventually(stalling::blocked, () -> "the stalled client was never written to");

    assertTimeoutPreemptively(TIMEOUT, () -> broadcaster.stop());

    assertEquals(0, broadcaster.subscribers());
    eventually(() -> completed(live), () -> "the live stream was left open");
  }

  @Test
  void shouldNotSendToAStreamThatWasClosedByStopping() throws Exception
  {
    MvcResult stream = subscribe();
    broadcaster.stop();
    eventually(() -> completed(stream), () -> "the stream was left open");
    String before = content(stream);

    broadcaster.publish("spot.updated", Map.of("id", 7));
    Thread.sleep(SHORT.toMillis());

    assertEquals(before, content(stream));
  }

  @Test
  void shouldSayWhetherItIsRunning()
  {
    assertFalse(broadcaster.isRunning());

    broadcaster.start();
    assertTrue(broadcaster.isRunning());

    broadcaster.stop();
    assertFalse(broadcaster.isRunning());
  }

  @Test
  void shouldRefuseAHeartbeatIntervalOrSendTimeoutThatIsNotPositive()
  {
    assertThrows(IllegalArgumentException.class, () -> new SseBroadcaster(Duration.ZERO, SHORT));
    assertThrows(IllegalArgumentException.class, () -> new SseBroadcaster(SHORT, Duration.ofMillis(-1)));
  }

  private MvcResult subscribe() throws Exception
  {
    return mvc.perform(get("/events")).andExpect(request().asyncStarted()).andReturn();
  }

  private MvcResult subscribe(Client client) throws Exception
  {
    return mvc.perform(get("/events").header(HEADER_CLIENT, client.fails ? GONE : STALLING)).andExpect(request().asyncStarted()).andReturn();
  }

  private boolean completed(MvcResult stream)
  {
    try
    {
      mvc.perform(asyncDispatch(stream)).andExpect(request().asyncNotStarted());
      return true;
    }
    catch (Exception | AssertionError e)
    {
      return false;
    }
  }

  private static String content(MvcResult stream)
  {
    try
    {
      return stream.getResponse().getContentAsString();
    }
    catch (IOException e)
    {
      throw new IllegalStateException(e);
    }
  }

  private static void eventually(BooleanSupplier condition, Supplier<String> message) throws InterruptedException
  {
    long deadline = System.nanoTime() + TIMEOUT.toNanos();
    while (!condition.getAsBoolean())
    {
      if (System.nanoTime() > deadline) throw new AssertionError("not within " + TIMEOUT + ": " + message.get());
      Thread.sleep(10);
    }
  }

  private Filter clients()
  {
    return (request, response, chain) ->
    {
      String client = ((HttpServletRequest)request).getHeader(HEADER_CLIENT);
      if (client == null) chain.doFilter(request, response);
      else chain.doFilter(request, new ClientResponse((HttpServletResponse)response, GONE.equals(client) ? gone : stalling));
    };
  }

  /** How a client reads: normally until stalled; then writes to it block until it is released, or fail when it has gone. */
  private static class Client
  {
    private final boolean fails;
    private final CountDownLatch released = new CountDownLatch(1);
    private volatile boolean stalled;
    private volatile boolean blocked;

    Client(boolean fails)
    {
      this.fails = fails;
    }

    void stall()
    {
      stalled = true;
    }

    void release()
    {
      released.countDown();
    }

    boolean blocked()
    {
      return blocked;
    }

    void read() throws IOException
    {
      if (!stalled) return;
      if (fails) throw new IOException("Broken pipe");

      blocked = true;
      // as a blocking servlet write to a full socket does: interrupting the writing thread doesn't free it
      boolean interrupted = false;
      while (true)
      {
        try
        {
          released.await();
          break;
        }
        catch (InterruptedException e)
        {
          interrupted = true;
        }
      }
      if (interrupted) Thread.currentThread().interrupt();
      throw new IOException("Connection reset");
    }
  }

  private static class ClientResponse extends HttpServletResponseWrapper
  {
    private final Client client;
    private ServletOutputStream out;

    ClientResponse(HttpServletResponse response, Client client)
    {
      super(response);
      this.client = client;
    }

    @Override
    public synchronized ServletOutputStream getOutputStream() throws IOException
    {
      if (out == null) out = new ClientOutputStream(super.getOutputStream(), client);
      return out;
    }
  }

  private static class ClientOutputStream extends ServletOutputStream
  {
    private final ServletOutputStream delegate;
    private final Client client;

    ClientOutputStream(ServletOutputStream delegate, Client client)
    {
      this.delegate = delegate;
      this.client = client;
    }

    @Override
    public void write(int b) throws IOException
    {
      client.read();
      delegate.write(b);
    }

    @Override
    public void write(byte[] b, int off, int len) throws IOException
    {
      client.read();
      delegate.write(b, off, len);
    }

    @Override
    public void flush() throws IOException
    {
      client.read();
      delegate.flush();
    }

    @Override
    public boolean isReady()
    {
      return true;
    }

    @Override
    public void setWriteListener(WriteListener writeListener)
    {
      throw new UnsupportedOperationException();
    }
  }
}
