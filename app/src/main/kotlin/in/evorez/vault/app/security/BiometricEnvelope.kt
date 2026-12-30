package `in`.evorez.vault.app.security

/**
 * Compatibility shim: the envelope codec itself lives in `core/session` so it
 * can be exercised by the host test suite.  App code keeps importing it from
 * this package.
 */
typealias BiometricEnvelope = `in`.evorez.vault.core.session.BiometricEnvelope
