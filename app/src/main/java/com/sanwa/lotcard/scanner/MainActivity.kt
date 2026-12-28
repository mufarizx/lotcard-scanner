package com.sanwa.lotcard.scanner

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/**
 * Halaman utama. Tanpa login: Dashboard & Lihat Data QR. Setelah login: ditambah Production /
 * Input Hasil Auto / Input Hasil Manual / Cetak QR sesuai izin akun.
 */
class MainActivity : BaseActivity() {
    private lateinit var welcome: TextView
    private lateinit var cardView: MaterialCardView
    private lateinit var cardInput: MaterialCardView
    private lateinit var cardManual: MaterialCardView
    private lateinit var cardPrint: MaterialCardView
    private lateinit var cardDashboard: MaterialCardView
    private lateinit var cardProduction: MaterialCardView
    private lateinit var btnLogin: View
    private lateinit var btnLogout: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setupToolbar(getString(R.string.app_name), back = false)

        welcome = findViewById(R.id.welcome)
        btnLogin = findViewById(R.id.btnLogin)
        btnLogin.setOnClickListener { startActivity(Intent(this, LoginActivity::class.java)) }
        btnLogout = findViewById(R.id.btnLogout)
        btnLogout.setOnClickListener { confirmLogout() }
        cardView = findViewById(R.id.cardView)
        cardInput = findViewById(R.id.cardInput)
        cardManual = findViewById(R.id.cardManual)
        cardPrint = findViewById(R.id.cardPrint)
        cardDashboard = findViewById(R.id.cardDashboard)
        cardDashboard.setOnClickListener { startActivity(Intent(this, DashboardActivity::class.java)) }
        cardProduction = findViewById(R.id.cardProduction)
        cardProduction.setOnClickListener { startActivity(Intent(this, ProductionActivity::class.java)) }

        cardView.setOnClickListener { openScanner(ScanActivity.MODE_VIEW) }
        cardInput.setOnClickListener { openScanner(ScanActivity.MODE_INPUT) }
        cardManual.setOnClickListener { openScanner(ScanActivity.MODE_MANUAL) }
        cardPrint.setOnClickListener { openScanner(ScanActivity.MODE_PRINT) }
        verifySession()
        // Pertama kali dipakai: isi alamat server dulu.
        if (!prefs.settingsSaved && savedInstanceState == null) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    override fun onResume() {
        super.onResume()
        refreshMenu()
    }

    private fun refreshMenu() {
        val login = prefs.isLoggedIn
        fun show(v: View, visible: Boolean) { v.visibility = if (visible) View.VISIBLE else View.GONE }
        welcome.text = if (login) "Halo, ${prefs.userName}\nNIK ${prefs.userNik}"
            else "Anda belum login.\nLogin untuk input hasil dan cetak QR."
        // Dashboard & Lihat Data QR selalu ada, dengan atau tanpa login.
        show(cardDashboard, true)
        show(cardView, true)
        show(cardInput, login && prefs.canInput)
        show(cardManual, login && prefs.canManual)
        show(cardPrint, login && prefs.canPrint)
        show(cardProduction, login && prefs.canProduction)
        show(btnLogin, !login)
        show(btnLogout, login)
    }

    private fun openScanner(mode: String) {
        startActivity(Intent(this, ScanActivity::class.java).putExtra(ScanActivity.EXTRA_MODE, mode))
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.menu_settings -> {
            startActivity(Intent(this, SettingsActivity::class.java)); true
        }
        else -> super.onOptionsItemSelected(item)
    }

    /** Cek diam-diam: login masih berlaku? fitur (izin) berubah? */
    private fun verifySession() {
        if (!prefs.isLoggedIn) return
        lifecycleScope.launch {
            val r = api.call("GET", "/api/mobile/me")
            if (r is ApiResult.Response) {
                if (r.code == 401) {
                    goToLogin(r.message)
                } else if (r.ok) {
                    prefs.saveUser(r.json.optJSONObject("user"))
                    refreshMenu()
                }
            }
        }
    }

    private fun confirmLogout() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Keluar?")
            .setMessage("Dashboard dan Lihat Data QR tetap bisa dibuka. Untuk input hasil dan cetak QR, Anda harus login lagi.")
            .setPositiveButton("Keluar") { _, _ ->
                lifecycleScope.launch {
                    api.call("POST", "/api/mobile/logout") // abaikan kalau server tidak terjangkau
                    Toast.makeText(this@MainActivity, "Sudah keluar.", Toast.LENGTH_SHORT).show()
                    prefs.clearSession()
                    refreshMenu()
                }
            }
            .setNegativeButton("Batal", null)
            .show()
    }
}
