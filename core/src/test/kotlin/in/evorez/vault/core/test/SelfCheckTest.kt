package `in`.evorez.vault.core.test

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JUnit adapter for the dependency-free host suite so that `./gradlew
 * :core:test` (and CI) exercise exactly the same assertions as
 * scripts/test-core.sh.
 */
class SelfCheckTest {

    @Test
    fun coreSuitePasses() {
        CryptoTests.register()
        VaultCodecTests.register()
        OtpTests.register()
        GeneratorTests.register()
        ImportExportTests.register()
        KdbxTests.register()
        PrivilegedAllowlistTests.register()
        BackupDoctorTests.register()
        AuditTests.register()
        SessionTests.register()
        VaultOpsTests.register()
        CertificateTests.register()
        BiometricEnvelopeTests.register()
        AutofillPolicyTests.register()
        DigitalAssetLinksTests.register()
        QrCodeTests.register()
        QrDecoderTests.register()
        AuthenticatorOpsTests.register()
        CameraLifecycleTests.register()
        PasswordAutosaveTests.register()
        SaveRequestPolicyTests.register()
        PasskeyCryptoTests.register()
        PasskeyOpsTests.register()
        CredentialProviderPolicyTests.register()
        WebAuthnMessagesTests.register()
        assertTrue("one or more core checks failed", Check.runAll())
    }
}
