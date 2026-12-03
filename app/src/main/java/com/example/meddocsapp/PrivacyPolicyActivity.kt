package com.example.meddocsapp

import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.appbar.MaterialToolbar

/**
 * Activity displaying the app's privacy policy.
 * Explains data collection, storage, and user rights.
 */
class PrivacyPolicyActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_privacy_policy)

        setupToolbar()
        loadPrivacyPolicy()
    }

    private fun setupToolbar() {
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Privacy Policy"
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
    }

    private fun loadPrivacyPolicy() {
        val policyText = findViewById<TextView>(R.id.privacy_policy_text)
        policyText.text = getPrivacyPolicyText()
        android.text.util.Linkify.addLinks(policyText, android.text.util.Linkify.WEB_URLS)
    }

    /** The policy text; the same content as docs/PRIVACY_POLICY.md (hosted for the Play listing). */
    private fun getPrivacyPolicyText(): String =
        resources.openRawResource(R.raw.privacy_policy).bufferedReader().use { it.readText() }
}
