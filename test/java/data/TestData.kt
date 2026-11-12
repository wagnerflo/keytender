package de.wagnerflo.keytender.data

fun profile(
    alias: String = "ha-client",
    renewBeforeDays: Int = 20,
    warnBeforeDays: Int = 7,
) =
    Profile(
        alias = alias,
        commonName = "phone",
        caUrl = "https://ca.home.arpa:9000",
        rootFingerprint = "a".repeat(64),
        renewBeforeDays = renewBeforeDays,
        warnBeforeDays = warnBeforeDays,
    )

fun entry(
    packageName: String = "io.homeassistant.companion.android",
    host: String = "ha.example.org",
    port: Int = 443,
    alias: String = "ha-client",
) = PolicyEntry(packageName, host, port, alias)
