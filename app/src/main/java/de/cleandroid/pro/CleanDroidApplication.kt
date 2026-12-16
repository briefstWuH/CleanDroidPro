package de.cleandroid.pro

import android.app.Application
import de.cleandroid.pro.data.local.CleanDroidDatabase
import de.cleandroid.pro.data.local.SettingsRepository
import de.cleandroid.pro.domain.diagnostics.DiagnosticsEngine
import de.cleandroid.pro.domain.safety.QuarantineManager
import de.cleandroid.pro.domain.scanner.StorageScannerEngine
import de.cleandroid.pro.shizuku.ShizukuBridge

class CleanDroidApplication : Application() {
    lateinit var database: CleanDroidDatabase
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var shizukuBridge: ShizukuBridge
        private set
    lateinit var scannerEngine: StorageScannerEngine
        private set
    lateinit var diagnosticsEngine: DiagnosticsEngine
        private set
    lateinit var quarantineManager: QuarantineManager
        private set

    override fun onCreate() {
        super.onCreate()
        database = CleanDroidDatabase.getInstance(this)
        settingsRepository = SettingsRepository(this)
        shizukuBridge = ShizukuBridge(this).also { it.registerListeners() }
        scannerEngine = StorageScannerEngine(this)
        diagnosticsEngine = DiagnosticsEngine(this, shizukuBridge)
        quarantineManager = QuarantineManager.create(this, database.quarantineDao())
    }

    override fun onTerminate() {
        shizukuBridge.unregisterListeners()
        super.onTerminate()
    }
}
