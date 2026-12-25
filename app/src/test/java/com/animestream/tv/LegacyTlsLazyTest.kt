package com.animestream.tv

import com.animestream.tv.data.LegacyTls
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LegacyTlsLazyTest {

    @Test
    fun installIsCheapAndWarmUpBuildsTheSharedFactoryWithBundledRoots() {
        val app = RuntimeEnvironment.getApplication()
        LegacyTls.install(app)
        LegacyTls.warmUp()

        val factory = LegacyTls.socketFactory()
        val trustManager = LegacyTls.trustManager()
        assertNotNull(factory)
        assertNotNull(trustManager)
        assertSame(factory, LegacyTls.socketFactory())
        // The composite trust manager exposes at least the system roots.
        assert(factory.supportedCipherSuites.isNotEmpty())
        assert(trustManager.acceptedIssuers.isNotEmpty())
    }
}
