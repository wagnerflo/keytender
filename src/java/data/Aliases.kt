package de.wagnerflo.keytender.data

const val MAX_ALIAS_LENGTH = 63
const val FALLBACK_ALIAS = "cert"

/**
 * KeyChain has one namespace for all keys, also those the user
 * installs. The prefix keeps them out of KeyTender's policy: Android
 * deletes the key of an alias, whoever installed it, once the policy no
 * longer names it.
 */
const val ALIAS_PREFIX = "keytender-"

/** For the user: the alias without [ALIAS_PREFIX]. */
fun displayAlias(alias: String): String =
    alias.removePrefix(ALIAS_PREFIX)

/**
 * The KeyChain alias is the profile's ID. The user never types it: it
 * is derived from the common name once, when the profile is created,
 * and never changes afterwards, even if the CN does. It must be a valid
 * host name label, because anchor entries put it into a host name (see
 * Policies).
 *
 * [ALIAS_PREFIX], then the CN: lowercase, runs of other characters
 * become '-', trimmed; "-2", "-3", … if taken.
 */
fun aliasFromCommonName(
    commonName: String,
    taken: Set<String>,
): String {
    val name = commonName.lowercase()
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .ifEmpty { FALLBACK_ALIAS }
    val base =
        (ALIAS_PREFIX + name).take(MAX_ALIAS_LENGTH).trimEnd('-')
    if (base !in taken)
        return base
    return generateSequence(2) { it + 1 }
        .map { n ->
            val suffix = "-$n"
            base.take(MAX_ALIAS_LENGTH - suffix.length).trimEnd('-') +
                suffix
        }
        .first { it !in taken }
}
