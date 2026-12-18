package com.example

import com.example.data.AppUpdateConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateConfigTest {

    @Test
    fun showsNotice_whenCommandIsUpdate_andInstalledVersionIsOlder() {
        val config = AppUpdateConfig(
            updateCommand = "Update",
            latestVersionCode = 3,
            currentVersionCode = 2
        )
        assertTrue(config.isUpdateRequired)
    }

    @Test
    fun showsNotice_caseInsensitiveAndTrimmedCommand() {
        val config = AppUpdateConfig(
            updateCommand = "  update ",
            latestVersionCode = 5,
            currentVersionCode = 2
        )
        assertTrue(config.isUpdateRequired)
    }

    @Test
    fun hidesNotice_whenUserAlreadyInstalledLatestVersion() {
        val config = AppUpdateConfig(
            updateCommand = "Update",
            latestVersionCode = 3,
            currentVersionCode = 3
        )
        assertFalse(config.isUpdateRequired)
    }

    @Test
    fun hidesNotice_whenUserVersionIsNewerThanLatestCode() {
        val config = AppUpdateConfig(
            updateCommand = "Update",
            latestVersionCode = 2,
            currentVersionCode = 3
        )
        assertFalse(config.isUpdateRequired)
    }

    @Test
    fun hidesNotice_whenCommandIsNotUpdate() {
        val config = AppUpdateConfig(
            updateCommand = "None",
            latestVersionCode = 5,
            currentVersionCode = 2
        )
        assertFalse(config.isUpdateRequired)
    }
}
