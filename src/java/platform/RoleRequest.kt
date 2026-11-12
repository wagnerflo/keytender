package de.wagnerflo.keytender.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.security.AppUriAuthenticationPolicy
import android.security.KeyChain
import de.wagnerflo.keytender.data.PolicyEntry

/**
 * Builds the intent for the system dialog that grants the credential
 * management role with a policy. Start it with startActivityForResult;
 * RESULT_OK means the user confirmed, and only then may the policy be
 * stored (KeyTenderRepository.setPolicy). Requesting the role again
 * with a changed policy keeps the keys of all aliases it still names;
 * Android deletes those of the others.
 *
 * After RESULT_OK the caller must right away generate keys for the
 * aliases in the policy that have no key yet: an app asking for an
 * alias without a key crashes KeyChain. Key generation itself needs
 * the alias in the policy, so it cannot happen before.
 *
 * [entries]: the app entries. [managedAliases]: the aliases of all
 * profiles; those without an entry get an anchor (see
 * [Policies.forRequest]).
 *
 * @throws IllegalArgumentException if the result would be empty:
 *   Android cancels the dialog for an empty policy ("Invalid
 *   authentication policy").
 */
fun roleRequestIntent(
    context: Context,
    entries: List<PolicyEntry>,
    managedAliases: Set<String>,
): Intent {
    val sent = Policies.forRequest(
        entries, managedAliases, context.packageName)
    require(sent.isNotEmpty()) {
        "Empty policy: Android does not accept it"
    }
    val policy = AppUriAuthenticationPolicy.Builder().apply {
        sent.forEach {
            // Authority only, as KeyChain builds it; see
            // Policies.uriString.
            val authority =
                Policies.uriString(it).removePrefix("//")
            val uri = Uri.Builder().authority(authority).build()
            addAppAndUriMapping(it.packageName, uri, it.alias)
        }
    }.build()
    return KeyChain.createManageCredentialsIntent(policy)
}
