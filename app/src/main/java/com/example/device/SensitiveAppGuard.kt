package com.example.device

import com.example.data.AndeeSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Guards against conflicts with banking, e-wallet, investment, and 2FA apps:
 * - Automatically pauses Accessibility scanning/event capture and dismisses overlay borders
 * - Signals FloatingOrbService to temporarily hide its floating window over banking screens
 * - Supports manual 1-tap safe pause (and disableSelf() when user wants full isolation)
 *
 * Note: Non-root Android apps cannot invisibly hide an enabled AccessibilityService from
 * AccessibilityManager.getEnabledAccessibilityServiceList(). This guard eliminates active runtime
 * conflicts and offers 1-tap temporary disablement before opening strict banking apps.
 */
object SensitiveAppGuard {
    val builtInBankingAndWalletPackages: Set<String> = setOf(
        // Indonesian Banks & Digital Banks
        "com.bca",
        "com.bca.mybca",
        "com.bcasyariah.bsyamobile",
        "id.co.bankbca.merchant",
        "com.bcadigital.blu",
        "id.bmri.livin",
        "com.bankmandiri.mandirionline",
        "id.co.bankmandiri.kopra",
        "id.co.bri.brimo",
        "com.bri.brimomobile",
        "id.co.bri.qlola",
        "id.co.bni.wondr",
        "src.com.bni",
        "com.bni.newmobilebanking",
        "com.bsm.activity2",
        "id.co.cimbniaga.mobile.android",
        "com.cimbniaga.octoclicks",
        "id.co.bankbkemobile.digitalbank", // SeaBank
        "com.jago.digitalBanking",
        "com.btpn.dc", // Jenius
        "net.myinfosys.PermataMobileX",
        "id.co.danamon.dbank",
        "com.ocbcnisp.onemobileapp",
        "id.co.btn.mobilebanking",
        "id.co.btn.balemobile",
        "com.bankmega.msmile",
        "id.com.maybank.m2u",
        "com.panin.mobilebanking",
        "com.uob.id.tmrw",
        "com.dbs.id.digibank",
        "com.allobank.app",
        "com.bnc.finance", // NeoBank
        "id.co.krom.bank",
        "id.co.superbank.app",
        // E-Wallets, Payments & Investments
        "com.gojek.gopay",
        "ovo.id",
        "id.dana",
        "com.shopeepay.id",
        "com.telkom.mwallet", // LinkAja
        "com.astrapay.app",
        "com.finaccel.android", // Kredivo
        "io.silvrr.installment", // Akulaku
        "com.bibit.bibitid",
        "ajaib.co.id",
        "com.stockbit.android",
        "com.pluang.app",
        "id.flip",
        // Authenticators & Password Managers
        "com.google.android.apps.authenticator2",
        "com.azure.authenticator",
        "com.authy.authy",
        "com.agilebits.onepassword",
        "com.x8bit.bitwarden",
        "keepass2android.keepass2android"
    )

    private val sensitivePackageNameTokens = listOf(
        ".bca", "mybca", "brimo", "livin", "wondr", "mandiri", "bni", "cimb",
        "seabank", "jago", "jenius", "danamon", "permata", "ocbc", "maybank",
        "digibank", "mobilebanking", "mbanking", "ibanking", "wallet", "gopay",
        "authenticator", "onepassword", "bitwarden"
    )

    private val _activeProtectedPackage = MutableStateFlow<String?>(null)
    val activeProtectedPackage: StateFlow<String?> = _activeProtectedPackage.asStateFlow()

    private val _manualSafePaused = MutableStateFlow(false)
    val manualSafePaused: StateFlow<Boolean> = _manualSafePaused.asStateFlow()

    fun setManualSafePaused(paused: Boolean) {
        _manualSafePaused.value = paused
    }

    fun updateForegroundPackage(packageName: String, settings: AndeeSettings): Boolean {
        val clean = packageName.trim()
        if (!settings.bankingSafeModeEnabled) {
            _activeProtectedPackage.value = null
            return false
        }
        val sensitive = clean.isNotBlank() && isSensitivePackage(clean, settings.customSensitivePackages)
        _activeProtectedPackage.value = if (sensitive) clean else null
        return sensitive
    }

    fun isProtectionCurrentlyActive(settings: AndeeSettings): Boolean {
        if (_manualSafePaused.value) return true
        return settings.bankingSafeModeEnabled && _activeProtectedPackage.value != null
    }

    fun parseCustomPackages(raw: String): Set<String> {
        return raw.split(',', '\n', ';', ' ')
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() && it.contains('.') }
            .toSet()
    }

    fun isSensitivePackage(packageName: String, customSensitivePackages: String = ""): Boolean {
        val pkg = packageName.trim().lowercase()
        if (pkg.isBlank()) return false
        if (pkg == "com.andee.uslkje" ||
            pkg == "com.android.systemui" ||
            pkg == "com.android.settings" ||
            pkg.startsWith("com.google.android.inputmethod") ||
            pkg.startsWith("com.samsung.android.honeyboard")
        ) {
            return false
        }
        if (builtInBankingAndWalletPackages.any { it.equals(pkg, ignoreCase = true) }) {
            return true
        }
        val customSet = parseCustomPackages(customSensitivePackages)
        if (pkg in customSet) {
            return true
        }
        return sensitivePackageNameTokens.any { token -> pkg.contains(token) }
    }
}
