package com.tn.service.sse;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.SmartLifecycle;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter.DataWithMediaType;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Holds this instance's open server-sent event streams and fans each event out to all of them: a controller returns {@link #subscribe()}
 * and the service calls {@link #publish} as things happen.
 *
 * <p>While started, every stream is sent a {@code :heartbeat} comment each heartbeat interval. That is how a stream whose subscriber has
 * gone is found and dropped when no events are happening, and how a subscriber knows its stream is still alive: one that hears nothing
 * for a few intervals can reconnect.
 *
 * <p>Each stream is written on its own (virtual) thread, from a queue of what is still to be sent, so {@link #publish} never waits on a
 * subscriber: one that reads slowly, or not at all, holds up nobody else. A stream is dropped, and closed, when it falls
 * {@value #MAX_PENDING} sends behind, or when one send has been blocked for longer than the send timeout (checked each heartbeat).
 *
 * <p>A {@link SmartLifecycle} so that, on shutdown, it closes every open stream before the web server's graceful shutdown starts waiting
 * for in-flight requests: an open stream never finishes on its own, so otherwise shutdown always stalls for the full grace period. Clients
 * reconnect to another instance. A stream is closed by its own thread, after any send in progress (Spring's emitter completes under the
 * same lock it sends under), so neither stopping nor dropping a stuck stream waits on it. It is a bean for the service to start and stop,
 * not one this registers: a service has it as a bean, or extends it to say what it publishes.
 */
@Slf4j
public class SseBroadcaster implements SmartLifecycle
{
  public static final Duration DEFAULT_HEARTBEAT_INTERVAL = Duration.ofSeconds(20);
  public static final Duration DEFAULT_SEND_TIMEOUT = Duration.ofSeconds(10);
  static final int MAX_PENDING = 256;

  private static final long NO_TIMEOUT = 0L;
  private static final String CONNECTED_COMMENT = "connected";
  private static final String HEARTBEAT_COMMENT = "heartbeat";

  private final Duration heartbeatInterval;
  private final Duration sendTimeout;
  private final List<Subscriber> subscribers = new CopyOnWriteArrayList<>();

  private volatile boolean running;
  private ScheduledExecutorService heartbeats;

  /** Heartbeats every {@link #DEFAULT_HEARTBEAT_INTERVAL}, and drops a stream blocked in one send for {@link #DEFAULT_SEND_TIMEOUT}. */
  public SseBroadcaster()
  {
    this(DEFAULT_HEARTBEAT_INTERVAL, DEFAULT_SEND_TIMEOUT);
  }

  public SseBroadcaster(Duration heartbeatInterval, Duration sendTimeout)
  {
    if (!heartbeatInterval.isPositive()) throw new IllegalArgumentException("heartbeatInterval must be positive: " + heartbeatInterval);
    if (!sendTimeout.isPositive()) throw new IllegalArgumentException("sendTimeout must be positive: " + sendTimeout);

    this.heartbeatInterval = heartbeatInterval;
    this.sendTimeout = sendTimeout;
  }

  @Override
  public synchronized void start()
  {
    if (running) return;

    heartbeats = Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("sse-heartbeat").factory());
    heartbeats.scheduleAtFixedRate(this::heartbeat, heartbeatInterval.toNanos(), heartbeatInterval.toNanos(), TimeUnit.NANOSECONDS);
    running = true;
  }

  @Override
  public synchronized void stop()
  {
    running = false;
    if (heartbeats != null) heartbeats.shutdownNow();
    heartbeats = null;

    subscribers.forEach(Subscriber::close);
  }

  @Override
  public boolean isRunning()
  {
    return running;
  }

  /** @return how many streams are open on this instance */
  public int subscribers()
  {
    return subscribers.size();
  }

  /**
   * The returned stream opens with a comment, so the subscriber's response headers are sent (and it knows it's subscribed) straight away
   * rather than when the first event happens to arrive.
   */
  public SseEmitter subscribe()
  {
    SseEmitter emitter = new SseEmitter(NO_TIMEOUT);
    Subscriber subscriber = new Subscriber(emitter);
    emitter.onCompletion(subscriber::close);
    emitter.onTimeout(subscriber::close);
    emitter.onError(e -> subscriber.close());

    try
    {
      // before the handler returns, so buffered by the emitter rather than written: this never blocks
      emitter.send(SseEmitter.event().comment(CONNECTED_COMMENT));
    }
    catch (IOException e)
    {
      emitter.completeWithError(e);
      return emitter;
    }

    subscribers.add(subscriber);
    subscriber.start();

    return emitter;
  }

  /** Queues the event, named, with the data as JSON, for every open stream; one that has fallen too far behind is dropped. */
  public void publish(String eventName, Object data)
  {
    send(SseEmitter.event().name(eventName).data(data, MediaType.APPLICATION_JSON));
  }

  /** Never throws: a scheduled task that throws is never run again. */
  private void heartbeat()
  {
    try
    {
      dropStuck();
      send(SseEmitter.event().comment(HEARTBEAT_COMMENT));
    }
    catch (RuntimeException e)
    {
      log.warn("Event stream heartbeat failed", e);
    }
  }

  private void dropStuck()
  {
    long now = System.nanoTime();
    for (Subscriber subscriber : subscribers)
    {
      if (subscriber.stuck(now))
      {
        log.debug("Dropped event subscriber: a send has been blocked for longer than {}", sendTimeout);
        subscriber.close();
      }
    }
  }

  /** Builds the event once - a builder is not to be built twice, nor shared between threads - and queues it for every stream. */
  private void send(SseEmitter.SseEventBuilder builder)
  {
    Set<DataWithMediaType> event = Collections.unmodifiableSet(new LinkedHashSet<>(builder.build()));
    for (Subscriber subscriber : subscribers)
    {
      if (!subscriber.offer(event))
      {
        log.debug("Dropped event subscriber: {} sends behind", MAX_PENDING);
        subscriber.close();
      }
    }
  }

  /** One open stream: what is still to be sent to it, and the thread that sends it, in order, and then completes it. */
  private final class Subscriber
  {
    private final SseEmitter emitter;
    private final BlockingQueue<Set<DataWithMediaType>> pending = new ArrayBlockingQueue<>(MAX_PENDING);

    private volatile boolean closed;
    private volatile boolean sending;
    private volatile long sendStarted;
    private Thread sender;

    private Subscriber(SseEmitter emitter)
    {
      this.emitter = emitter;
    }

    private synchronized void start()
    {
      sender = Thread.ofVirtual().name("sse-subscriber").start(this::send);
    }

    /** @return false when the stream has fallen too far behind to queue any more */
    private boolean offer(Set<DataWithMediaType> event)
    {
      return closed || pending.offer(event);
    }

    private boolean stuck(long now)
    {
      return sending && now - sendStarted > sendTimeout.toNanos();
    }

    /** Forgets the stream at once, and has its sender stop and complete it. */
    private synchronized void close()
    {
      subscribers.remove(this);
      if (closed) return;

      closed = true;
      if (sender != null) sender.interrupt();
    }

    private void send()
    {
      try
      {
        while (!closed)
        {
          Set<DataWithMediaType> event = pending.take();
          sendStarted = System.nanoTime();
          sending = true;
          emitter.send(event);
          sending = false;
        }
      }
      catch (InterruptedException e)
      {
        // closed
      }
      catch (IOException | IllegalStateException e)
      {
        log.debug("Dropped event subscriber", e);
      }
      finally
      {
        sending = false;
        close();
        pending.clear();
        emitter.complete();
      }
    }
  }
}
