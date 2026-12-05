package com.tn.service.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

class MutableClock extends Clock
{
  private Instant instant = Instant.now();

  void advance(Duration duration)
  {
    instant = instant.plus(duration);
  }

  @Override
  public Instant instant()
  {
    return instant;
  }

  @Override
  public ZoneId getZone()
  {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone)
  {
    throw new UnsupportedOperationException("Fixed zone");
  }
}
