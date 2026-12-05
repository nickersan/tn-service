package com.tn.service.security;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

class HttpDocuments implements Documents
{
  private static final Duration TIMEOUT = Duration.ofSeconds(5);
  private static final int STATUS_OK = 200;

  private final HttpClient httpClient = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

  @Override
  public String get(URI uri) throws IOException
  {
    HttpRequest request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("Accept", "application/json").GET().build();

    try
    {
      HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() != STATUS_OK) throw new IOException("Unexpected status " + response.statusCode() + ": " + uri);

      return response.body();
    }
    catch (InterruptedException e)
    {
      Thread.currentThread().interrupt();
      throw new IOException("Interrupted: " + uri, e);
    }
  }
}
