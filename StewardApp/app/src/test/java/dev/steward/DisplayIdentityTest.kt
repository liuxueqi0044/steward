package dev.steward

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DisplayIdentityTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private fun shell(uid: Int) {
        val name = "com.android.shell"
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().apply { packageName = name; this.uid = uid }
        })
    }
    @Test fun shellWorkerUsesItsOwnPackageContextInsteadOfSteward() {
        shell(2000)
        val owner = shellDisplayContext(app, 2000)
        assertEquals("com.android.shell", owner.packageName)
        assertEquals(2000, owner.applicationInfo.uid)
        assertEquals("dev.steward", app.packageName)
    }
    @Test fun localOrRootProcessCannotSelectShellContext() {
        shell(2000)
        for (uid in listOf(10072, 0)) {
            assertThrows(IllegalStateException::class.java) { shellDisplayContext(app, uid) }
        }
    }
    @Test fun wrongShellPackageUidIsRejected() {
        shell(10072)
        assertThrows(IllegalStateException::class.java) { shellDisplayContext(app, 2000) }
    }
}
