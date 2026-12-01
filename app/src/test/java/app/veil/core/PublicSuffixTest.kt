package app.veil.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class PublicSuffixTest {
    private val rules = PublicSuffix.parse(
        File("src/main/assets/extensions/ublock/assets/thirdparties/publicsuffix.org/list/effective_tld_names.dat")
            .bufferedReader().lineSequence(),
    )
    private fun site(host: String) = PublicSuffix.registrable(host, rules)

    @Test fun multiLabelSuffixesKeepTheSiteLabel() {
        // The bug: taking the last two labels turned these into co.jp / co.uk, i.e. every site there.
        assertEquals("google.co.jp", site("www.google.co.jp"))
        assertEquals("bbc.co.uk", site("news.bbc.co.uk"))
        assertEquals("yandex.com.tr", site("yandex.com.tr"))
    }

    @Test fun privateSuffixesAreSitesOfTheirOwn() {
        assertEquals("user.github.io", site("user.github.io"))
        assertEquals("app.blogspot.com", site("www.app.blogspot.com"))
    }

    @Test fun plainDomainsAndSubdomains() {
        assertEquals("bing.com", site("www.bing.com"))
        assertEquals("example.org", site("a.b.c.example.org"))
        assertEquals("xn--fiqs8s.com", site("www.中国.com"))
    }

    @Test fun wildcardAndExceptionRules() {
        // "*.ck" makes every name under ck a suffix; "!www.ck" exempts www.ck.
        assertEquals("shop.foo.ck", site("shop.foo.ck"))
        assertEquals("www.ck", site("www.ck"))
    }

    @Test fun suffixesAndAddressesAreNeverWidened() {
        assertNull(site("co.jp"))
        assertNull(site("com"))
        assertEquals("192.168.1.10", site("192.168.1.10"))
    }
}
