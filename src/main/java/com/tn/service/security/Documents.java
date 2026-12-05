package com.tn.service.security;

import java.io.IOException;
import java.net.URI;

/**
 * Fetches the JSON documents an issuer publishes: its metadata and its key set.
 */
@FunctionalInterface
interface Documents
{
  String get(URI uri) throws IOException;
}
