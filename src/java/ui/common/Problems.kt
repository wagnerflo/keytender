package de.wagnerflo.keytender.ui.common

import androidx.lifecycle.AndroidViewModel
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.data.MAX_ALIAS_LENGTH
import de.wagnerflo.keytender.data.Problem
import de.wagnerflo.keytender.data.Validation
import de.wagnerflo.keytender.platform.Policies

/** A [Problem] as text from the string resources. */
fun AndroidViewModel.text(problem: Problem): String =
    when (problem) {
        Problem.AliasInvalid ->
            text(R.string.problem_alias, MAX_ALIAS_LENGTH)
        Problem.CommonNameEmpty -> text(R.string.problem_common_name)
        Problem.FingerprintInvalid -> text(R.string.problem_fingerprint)
        Problem.RenewOutOfRange ->
            text(R.string.problem_renew, Validation.MAX_THRESHOLD_DAYS)
        Problem.WarnOutOfRange ->
            text(R.string.problem_warn, Validation.MAX_THRESHOLD_DAYS)
        Problem.WarnNotBeforeRenew ->
            text(R.string.problem_warn_before_renew)
        Problem.CaUrlInvalid -> text(R.string.problem_ca_url)
        Problem.CaUrlNotHttps -> text(R.string.problem_ca_url_https)
        Problem.CaUrlNoHost -> text(R.string.problem_ca_url_host)
        is Problem.PackageInvalid ->
            text(R.string.problem_package, problem.where)
        is Problem.HostInvalid ->
            text(R.string.problem_host, problem.where)
        is Problem.HostReserved ->
            text(
                R.string.problem_host_reserved,
                problem.where, Policies.ANCHOR_DOMAIN,
            )
        is Problem.PortInvalid ->
            text(R.string.problem_port, problem.where)
        is Problem.NoSuchProfile ->
            text(
                R.string.problem_no_profile,
                problem.where, problem.alias,
            )
        is Problem.ListedTwice ->
            text(R.string.problem_listed_twice, problem.where)
        Problem.IntervalOutOfRange ->
            text(
                R.string.problem_interval,
                Validation.MAX_CHECK_INTERVAL_HOURS,
            )
        Problem.NotAToken -> text(R.string.problem_not_a_token)
        Problem.TokenWithoutSubject ->
            text(R.string.problem_token_no_subject)
        is Problem.TokenForOtherCn ->
            text(
                R.string.problem_token_cn,
                problem.subject, problem.commonName,
            )
        Problem.TokenExpired -> text(R.string.problem_token_expired)
        Problem.ProfileGone -> text(R.string.problem_profile_gone)
        Problem.ProfileExists -> text(R.string.problem_profile_exists)
    }
