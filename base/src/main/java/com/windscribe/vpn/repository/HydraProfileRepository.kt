/*
 * Copyright (c) 2026 Windscribe Limited.
 */

package com.windscribe.vpn.repository

import com.windscribe.vpn.apppreference.PreferencesHelper
import com.windscribe.vpn.hydra.HydraProfile
import com.windscribe.vpn.hydra.HydraProfileException
import org.slf4j.LoggerFactory
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one imported hydra profile, kept as its raw JSON. Not cached: sign-out clears preferences
 * underneath every repository.
 */
@Singleton
class HydraProfileRepository
    @Inject
    constructor(
        private val preferencesHelper: PreferencesHelper,
    ) {
        private val logger = LoggerFactory.getLogger("vpn")

        /** The saved profile. It was validated at import and is not judged again. */
        fun load(): HydraProfile? {
            val raw = preferencesHelper.hydraProfileJson ?: return null
            return try {
                HydraProfile.stored(raw)
            } catch (e: HydraProfileException) {
                logger.warn("The saved hydra profile can't be read: ${e.logMessage}")
                null
            }
        }

        /** Whether a profile is saved that can't be read, so Preferences can say it's not in use and offer Remove. */
        fun hasUnusableProfile(): Boolean {
            val raw = preferencesHelper.hydraProfileJson ?: return false
            return runCatching { HydraProfile.stored(raw) }.isFailure
        }

        /**
         * Replaces the saved profile with [raw].
         *
         * @throws HydraProfileException with the validation message; the saved profile is kept.
         */
        fun import(raw: String): HydraProfile {
            val parsed = HydraProfile.parse(raw)
            preferencesHelper.hydraProfileJson = raw
            logger.info("Imported a hydra profile with ${parsed.fronts.size} front(s) and ${parsed.staticIps.size} static IP(s).")
            return parsed
        }

        fun remove() {
            preferencesHelper.hydraProfileJson = null
            logger.info("Removed the hydra profile.")
        }
    }
