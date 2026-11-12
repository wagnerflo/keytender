package de.wagnerflo.keytender.data

import java.time.Duration

// java.time.Duration has no operators; these allow `lifetime * 2 / 3`.

operator fun Duration.times(n: Long): Duration = multipliedBy(n)

operator fun Duration.div(n: Long): Duration = dividedBy(n)
