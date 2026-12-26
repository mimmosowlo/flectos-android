package com.flectos.data.push

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log

/**
 * Perche' le notifiche non arrivano ad app chiusa, e dove si rimedia.
 *
 * Con le notifiche push (Google o UnifiedPush) il server manda una sveglia e
 * Android la consegna all'app anche se il processo e' morto. Tranne in un caso:
 * l'app e' in stato "fermato", cioe' l'utente (o il sistema per lui) l'ha chiusa
 * con un arresto forzato. Da li' Android non le consegna piu' nulla finche'
 * l'utente non la riapre.
 *
 * Su Realme, OPPO e OnePlus (ColorOS), Xiaomi, Huawei e vivo togliere l'app dalle
 * recenti fa proprio questo, se l'app non ha l'"avvio automatico". Dal codice non
 * si puo' concedere: si puo' solo riconoscere il caso e portare l'utente alla
 * schermata giusta.
 */
object BackgroundStart {

    enum class Vendor { OPPO_FAMILY, XIAOMI, HUAWEI, VIVO, OTHER }

    enum class DirectOem { XIAOMI, SAMSUNG, OPPO_FAMILY, HUAWEI, VIVO, OTHER }

    /** Il produttore, da Build.MANUFACTURER (o BRAND per i sotto-marchi). */
    fun vendorOf(manufacturer: String, brand: String = ""): Vendor {
        val m = "${manufacturer.lowercase()} ${brand.lowercase()}"
        return when {
            listOf("oppo", "realme", "oneplus").any { it in m } -> Vendor.OPPO_FAMILY
            listOf("xiaomi", "redmi", "poco").any { it in m } -> Vendor.XIAOMI
            listOf("huawei", "honor").any { it in m } -> Vendor.HUAWEI
            listOf("vivo", "iqoo").any { it in m } -> Vendor.VIVO
            else -> Vendor.OTHER
        }
    }

    fun directOemOf(manufacturer: String, brand: String = ""): DirectOem {
        val m = "${manufacturer.lowercase()} ${brand.lowercase()}"
        return when {
            listOf("xiaomi", "redmi", "poco").any { it in m } -> DirectOem.XIAOMI
            "samsung" in m -> DirectOem.SAMSUNG
            listOf("oppo", "realme", "oneplus").any { it in m } -> DirectOem.OPPO_FAMILY
            listOf("huawei", "honor").any { it in m } -> DirectOem.HUAWEI
            listOf("vivo", "iqoo").any { it in m } -> DirectOem.VIVO
            else -> DirectOem.OTHER
        }
    }

    fun currentVendor(): Vendor = vendorOf(Build.MANUFACTURER ?: "", Build.BRAND ?: "")

    fun currentDirectOem(): DirectOem = directOemOf(Build.MANUFACTURER ?: "", Build.BRAND ?: "")

    fun shouldShowDirectOemWarning(mode: PushMode, oem: DirectOem): Boolean =
        mode == PushMode.DIRECT && oem != DirectOem.OTHER

    fun openDirectOemSettings(context: Context) {
        when (currentDirectOem()) {
            DirectOem.XIAOMI, DirectOem.OPPO_FAMILY, DirectOem.HUAWEI, DirectOem.VIVO -> {
                openSettings(context)
            }
            DirectOem.SAMSUNG -> {
                val intent = Intent()
                    .setComponent(
                        ComponentName(
                            "com.samsung.android.lool",
                            "com.samsung.android.sm.battery.ui.BatteryActivity",
                        )
                    )
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                    return
                } catch (_: ActivityNotFoundException) {
                    // Fallback to app details settings.
                } catch (_: SecurityException) {
                    // Fallback to app details settings.
                }
                openAppDetailsSettings(context)
            }
            DirectOem.OTHER -> openAppDetailsSettings(context)
        }
    }

    private fun openAppDetailsSettings(context: Context) {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null),
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { Log.w(TAG, "Unable to open app details settings: ${it.message}") }
    }

    /**
     * Va mostrata la guida? Solo se la consegna dipende da una sveglia push e
     * il telefono e' di un produttore che ferma le app chiuse, oppure se Android
     * conferma che l'ultima chiusura e' stata forzata (vale su qualunque marca).
     */
    fun shouldGuide(mode: PushMode, vendor: Vendor, lastExitWasForceStop: Boolean): Boolean {
        if (mode != PushMode.GOOGLE && mode != PushMode.UNIFIED_PUSH) return false
        return lastExitWasForceStop || vendor != Vendor.OTHER
    }

    /** Guida ai permessi di chiamata (schermo intero / pop-up in background / lock screen). */
    fun shouldGuideCallPermissions(vendor: Vendor, canUseFullScreenIntent: Boolean): Boolean =
        vendor == Vendor.XIAOMI || !canUseFullScreenIntent

    /** True se i full-screen intent sono concessi (sempre true prima di Android 14). */
    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return context.getSystemService(NotificationManager::class.java)?.canUseFullScreenIntent() != false
        }
        return true
    }

    /** Intent per la pagina "Altre autorizzazioni" su MIUI/HyperOS (Xiaomi, Redmi, POCO). */
    fun xiaomiPermissionsIntent(packageName: String): Intent =
        Intent("miui.intent.action.APP_PERM_EDITOR")
            .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            .putExtra("extra_pkgname", packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Apre la schermata dei permessi per le chiamate a schermo chiuso (FSI o MIUI). */
    fun openCallPermissions(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !canUseFullScreenIntent(context)) {
            try {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                        Uri.fromParts("package", context.packageName, null),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                return
            } catch (_: ActivityNotFoundException) {
                // Ripiega sui permessi OEM o sulla scheda app.
            } catch (_: SecurityException) {
                // Idem.
            }
        }
        if (currentVendor() == Vendor.XIAOMI) {
            val intents = listOf(
                xiaomiPermissionsIntent(context.packageName),
                Intent("miui.intent.action.APP_PERM_EDITOR")
                    .putExtra("extra_pkgname", context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            for (intent in intents) {
                try {
                    context.startActivity(intent)
                    return
                } catch (_: ActivityNotFoundException) {
                    // Non presente su questa versione MIUI/HyperOS: prova il prossimo.
                } catch (_: SecurityException) {
                    // Non esportato: idem.
                }
            }
        }
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }.onFailure { Log.w(TAG, "scheda app non apribile: ${it.message}") }
    }

    /**
     * Schermate dell'avvio automatico note per produttore, in ordine di
     * probabilita'. Cambiano tra versioni del sistema e molte non sono esportate:
     * si provano una per una e, se nessuna parte, si apre la scheda dell'app,
     * dove sulle versioni recenti (es. Realme UI 4+) l'opzione si trova sotto
     * "Utilizzo batteria".
     */
    fun candidates(vendor: Vendor): List<ComponentName> = when (vendor) {
        Vendor.OPPO_FAMILY -> listOf(
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
        )
        Vendor.XIAOMI -> listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
        )
        Vendor.HUAWEI -> listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
        )
        Vendor.VIVO -> listOf(
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        )
        Vendor.OTHER -> emptyList()
    }

    /** Apre la schermata dell'avvio automatico, o in mancanza la scheda dell'app. */
    fun openSettings(context: Context) {
        for (component in candidates(currentVendor())) {
            val intent = Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                context.startActivity(intent)
                return
            } catch (e: ActivityNotFoundException) {
                // Non c'e' su questa versione: si prova la prossima.
            } catch (e: SecurityException) {
                // C'e' ma non e' esportata: idem.
            }
        }
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }.onFailure { Log.w(TAG, "scheda app non apribile: ${it.message}") }
    }

    /**
     * L'ultima uscita del processo e' stata un arresto forzato? Android lo
     * registra da solo (API 30+): e' la prova che in quel periodo le sveglie push
     * non potevano arrivare. Prima di Android 11 non si sa: false.
     */
    fun lastExitWasForceStop(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val am = context.getSystemService(ActivityManager::class.java) ?: return false
        val last = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1) }
            .getOrNull()?.firstOrNull() ?: return false
        return isForceStop(last.reason, last.description)
    }

    /**
     * REASON_USER_REQUESTED copre DUE cose diverse: l'arresto forzato (da
     * Impostazioni, o dalle ROM che lo fanno allo swipe) e il semplice swipe dalle
     * recenti su Android stock, che Android descrive come "remove task". Il
     * secondo uccide il processo ma NON mette l'app in stato fermato: le sveglie
     * push arrivano lo stesso, e dirlo all'utente di un Pixel sarebbe falso.
     */
    internal fun isForceStop(reason: Int, description: String?): Boolean =
        reason == ApplicationExitInfo.REASON_USER_REQUESTED &&
            description?.contains("remove task", ignoreCase = true) != true

    private const val TAG = "BackgroundStart"
}
