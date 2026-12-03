package com.example.meddocsapp

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.navigation.fragment.NavHostFragment
import androidx.navigation.ui.AppBarConfiguration
import androidx.navigation.ui.setupActionBarWithNavController
import androidx.navigation.ui.setupWithNavController
import com.example.meddocsapp.ui.onboarding.OnboardingActivity
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView

class HomeActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as MedDocsApplication
        if (!app.cloudSync.onboardingDone) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_home)
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))

        val navController = (supportFragmentManager.findFragmentById(R.id.nav_host_fragment) as NavHostFragment).navController
        setupActionBarWithNavController(
            navController,
            AppBarConfiguration(setOf(R.id.navigation_dashboard, R.id.navigation_patients))
        )
        findViewById<BottomNavigationView>(R.id.nav_view).setupWithNavController(navController)
    }
}
