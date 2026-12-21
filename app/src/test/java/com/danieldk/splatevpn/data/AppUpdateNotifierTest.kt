package com.danieldk.splatevpn.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateNotifierTest {

    @Test
    fun notifiesWhenNoVersionWasNotifiedBefore() {
        assertTrue(AppUpdateNotifier.shouldNotifyVersion(null, "1.2.7"))
    }

    @Test
    fun deduplicatesSameVersionWithOrWithoutPrefix() {
        assertFalse(AppUpdateNotifier.shouldNotifyVersion("1.2.7", "1.2.7"))
        assertFalse(AppUpdateNotifier.shouldNotifyVersion("v1.2.7", "1.2.7"))
        assertFalse(AppUpdateNotifier.shouldNotifyVersion("1.2.7", " v1.2.7 "))
    }

    @Test
    fun notifiesWhenNewerVersionArrives() {
        assertTrue(AppUpdateNotifier.shouldNotifyVersion("1.2.6", "1.2.7"))
    }

    @Test
    fun ignoresBlankVersion() {
        assertFalse(AppUpdateNotifier.shouldNotifyVersion(null, "   "))
        assertFalse(AppUpdateNotifier.shouldNotifyVersion("1.2.6", "v"))
    }
}
