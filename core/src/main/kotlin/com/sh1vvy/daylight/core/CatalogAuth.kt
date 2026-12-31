// Copyright (C) 2026 sh1vvy. Original Daylight implementation.
package com.sh1vvy.daylight.core

/** Request-only authorization. Never put this object into logs, metadata or a UI state. */
sealed interface CatalogAuth {
  class Cookie(val value: String, val authUser: String = "0", val channel: String? = null) :
    CatalogAuth {
    override fun toString() = "Cookie([redacted])"
  }

  class OAuthBearer(val accessToken: String, val subject: String) : CatalogAuth {
    override fun toString() = "OAuthBearer([redacted])"
  }
}
