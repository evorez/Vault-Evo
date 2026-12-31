package `in`.evorez.vault.core.test

/**
 * JVM entry point for the host-side core test suite.
 *
 * Run with scripts/test-core.sh.  Exits non-zero when any check fails so the
 * result can gate CI.
 */
object AllTests {

    @JvmStatic
    fun main(args: Array<String>) {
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

        val ok = Check.runAll()
        if (!ok) kotlin.system.exitProcess(1)
    }
}
