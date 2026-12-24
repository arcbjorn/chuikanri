package io.github.arcbjorn.chuikanri

import android.content.pm.PackageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI

/** Runs inside the installed app's process, so it has exactly the rights the app and its native libraries have. */
@RunWith(AndroidJUnit4::class)
class OfflineTest {
    @Test fun theSystemRefusesEveryNetworkSocket() {
        val permissions = target.packageManager.getPackageInfo(target.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())).requestedPermissions.orEmpty()
        assertTrue(permissions.none { "INTERNET" in it || "NETWORK" in it || "WIFI" in it })
        for (family in listOf(OsConstants.AF_INET, OsConstants.AF_INET6)) for (type in listOf(OsConstants.SOCK_STREAM, OsConstants.SOCK_DGRAM)) {
            val e = assertThrows(ErrnoException::class.java) { Os.socket(family, type, 0) }
            assertEquals(OsConstants.EPERM, e.errno)
        }
        assertThrows(Exception::class.java) { Socket().use { it.connect(InetSocketAddress("127.0.0.1", 5037), 500) } }
        assertThrows(Exception::class.java) { URI("https://example.com/").toURL().openStream().close() }
    }
}
