package com.subhrodip.placementportal.errors

enum class RetryPolicy { NEVER, RETRY_AFTER, REAUTHENTICATE, IDEMPOTENT_RETRY, RESYNC }
