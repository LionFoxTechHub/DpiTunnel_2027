package com.example

import androidx.test.ext.junit.runners.AndroidJUnit4
import hev.htproxy.TProxyService
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Modifier

/** Loads the packaged native library and exercises its registered JNI entry points on-device. */
@RunWith(AndroidJUnit4::class)
class HevJniCompatibilityTest {
    @Test
    fun nativeLibraryLoadsAndRegistersExpectedMethods() {
        val methods = TProxyService::class.java.declaredMethods.associateBy { it.name }
        assertTrue(Modifier.isNative(methods.getValue("TProxyStartService").modifiers))
        assertTrue(Modifier.isNative(methods.getValue("TProxyStopService").modifiers))
        assertTrue(Modifier.isNative(methods.getValue("TProxyIsRunning").modifiers))
        assertTrue(Modifier.isNative(methods.getValue("TProxyGetStats").modifiers))

        assertFalse("HEV must not be running just because it loaded", TProxyService.TProxyIsRunning())
    }
}
