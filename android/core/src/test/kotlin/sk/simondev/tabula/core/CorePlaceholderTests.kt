package sk.simondev.tabula.core

import org.junit.jupiter.api.Test

class TimetableCorePlaceholderTests {
    @Test fun schemaVersionIsOne() = TimetableCoreInfo.schemaVersion shouldBe 1
}

class AppGroupTests {
    @Test fun canonicalBundleIDKeepsCanonicalGroup() {
        AppGroup.identifier("sk.simondev.tabula") shouldBe "group.sk.simondev.tabula"
        AppGroup.identifier("sk.simondev.tabula.TabulaWidgets") shouldBe "group.sk.simondev.tabula"
    }

    @Test fun nilBundleIDFallsBackToCanonical() = AppGroup.identifier(null) shouldBe AppGroup.canonicalIdentifier

    @Test fun xtoolPrefixedAppAndWidgetResolveToSameGroup() {
        AppGroup.identifier("XTL-ABCD1234.sk.simondev.tabula") shouldBe "group.XTL-ABCD1234.sk.simondev.tabula"
        AppGroup.identifier("XTL-ABCD1234.sk.simondev.tabula.TabulaWidgets") shouldBe "group.XTL-ABCD1234.sk.simondev.tabula"
    }

    @Test fun detectsXtoolSigning() {
        AppGroup.isXtoolSigned("XTL-ABCD1234.sk.simondev.tabula") shouldBe true
        AppGroup.isXtoolSigned("sk.simondev.tabula") shouldBe false
        AppGroup.isXtoolSigned(null) shouldBe false
    }

    @Test fun malformedPrefixWithoutDotFallsBack() = AppGroup.identifier("XTL-NODOT") shouldBe AppGroup.canonicalIdentifier

    @Test fun emptyBundleIDFallsBackToCanonical() {
        AppGroup.identifier("") shouldBe AppGroup.canonicalIdentifier
        AppGroup.isXtoolSigned("") shouldBe false
    }

    @Test fun emptyXtoolIdentitySegmentFallsBackToCanonical() =
        AppGroup.identifier("XTL-.sk.simondev.tabula") shouldBe AppGroup.canonicalIdentifier

    @Test fun anyPrefixedExtensionMapsToTheSameGroupAsItsApp() {
        for (suffix in listOf("", ".TabulaWidgets", ".ShareExtension", ".watchkitapp")) {
            AppGroup.identifier("XTL-9F3A2B1C.sk.simondev.tabula$suffix") shouldBe "group.XTL-9F3A2B1C.sk.simondev.tabula"
        }
    }
}
