package com.example.data.sync.auth

import com.example.BuildConfig

/** Undoes what a test set, so the next test starts with the values of the build. */
internal fun InterlockPolicy.resetToBuildConfig() {
    unlocked = BuildConfig.REAL_ACCOUNT_UNLOCKED
    allowlist = parseIds(BuildConfig.SCRATCH_ACCOUNT_IDS)
}
